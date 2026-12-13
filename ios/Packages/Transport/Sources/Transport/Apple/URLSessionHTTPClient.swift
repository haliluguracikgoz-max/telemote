#if canImport(Network) && canImport(Security) && canImport(Darwin)
import Darwin
import Foundation
import RemoteCore
import Security

/// `HTTPClient` on an ephemeral URLSession: no cookies, cache or stored credentials, redirects are
/// returned instead of followed, `HTTPRequest.timeout` bounds the whole exchange, reading stops at
/// `maximumResponseBytes`, and TLS follows the `ServerTrust` rules (TOFU for private IP literals).
public final class URLSessionHTTPClient: HTTPClient, @unchecked Sendable {
    // @unchecked: URLSession is thread-safe, and `session` is the only stored property (immutable).
    private let session: URLSession

    public init() {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.httpCookieAcceptPolicy = .never
        configuration.httpShouldSetCookies = false
        configuration.httpCookieStorage = nil
        configuration.urlCache = nil
        configuration.urlCredentialStorage = nil
        configuration.requestCachePolicy = .reloadIgnoringLocalCacheData
        configuration.waitsForConnectivity = false
        session = URLSession(configuration: configuration)
    }

    deinit {
        session.finishTasksAndInvalidate()
    }

    public func send(_ request: HTTPRequest) async throws -> HTTPResponse {
        let endpoint = try URLEndpoint.http(request.url)
        if endpoint.usesTLS {
            try request.trust.preflight(host: endpoint.host)
        }
        let urlRequest = try Self.urlRequest(for: request)
        let observer = HTTPTaskDelegate(trust: request.trust, host: endpoint.host)
        let limit = request.maximumResponseBytes
        let timeout = request.timeout
        do {
            return try await withThrowingTaskGroup(of: HTTPResponse.self) { group in
                group.addTask {
                    try await self.perform(urlRequest, observer: observer, limit: limit)
                }
                group.addTask {
                    try await Task.sleep(for: timeout)
                    throw TransportError.timedOut
                }
                defer { group.cancelAll() }
                guard let response = try await group.next() else { throw TransportError.timedOut }
                return response
            }
        } catch {
            if Task.isCancelled {
                throw CancellationError()
            }
            throw observer.rejection.value ?? Self.transportError(error)
        }
    }

    static func urlRequest(for request: HTTPRequest) throws -> URLRequest {
        try HTTPHeaderRules.validate(request.headers)
        var urlRequest = URLRequest(
            url: request.url,
            cachePolicy: .reloadIgnoringLocalCacheData,
            timeoutInterval: max(0.1, request.timeout.secondsValue)
        )
        urlRequest.httpMethod = request.method.rawValue
        urlRequest.httpBody = request.body
        urlRequest.httpShouldHandleCookies = false
        for (name, value) in request.headers.sorted(by: { $0.key < $1.key }) {
            urlRequest.setValue(value, forHTTPHeaderField: name)
        }
        return urlRequest
    }

    static func transportError(_ error: any Error) -> TransportError {
        if let transport = error as? TransportError {
            return transport
        }
        guard let urlError = error as? URLError else { return .connectionFailed }
        switch urlError.code {
        case .timedOut:
            return .timedOut
        case .cannotConnectToHost:
            let streamError = urlError.errorUserInfo["_kCFStreamErrorCodeKey"] as? Int
            return streamError == Int(ECONNREFUSED) ? .connectionRefused : .connectionFailed
        case .badURL, .unsupportedURL:
            return .invalidURL
        case .secureConnectionFailed, .serverCertificateHasBadDate, .serverCertificateUntrusted,
            .serverCertificateHasUnknownRoot, .serverCertificateNotYetValid, .clientCertificateRejected,
            .clientCertificateRequired:
            return .tlsHandshakeFailed
        case .networkConnectionLost:
            return .closed
        default:
            return .connectionFailed
        }
    }

    private func perform(_ request: URLRequest, observer: HTTPTaskDelegate, limit: Int) async throws -> HTTPResponse {
        let (bytes, response) = try await session.bytes(for: request, delegate: observer)
        guard let http = response as? HTTPURLResponse else { throw TransportError.connectionFailed }
        var body = ResponseBodyAccumulator(limit: limit)
        try body.checkDeclaredLength(http.expectedContentLength)
        for try await byte in bytes {
            try body.append(byte: byte)
        }
        return HTTPResponse(status: http.statusCode, headers: Self.headers(of: http), body: body.body)
    }

    private static func headers(of response: HTTPURLResponse) -> [String: String] {
        var fields: [String: String] = [:]
        for (key, value) in response.allHeaderFields {
            guard let name = key as? String else { continue }
            fields[name] = value as? String ?? String(describing: value)
        }
        return HTTPHeaderRules.normalized(fields)
    }
}

/// Per-task URLSession delegate: trust on first use for the task's host, and no redirects.
final class HTTPTaskDelegate: NSObject, URLSessionTaskDelegate, Sendable {
    let trust: ServerTrust
    let host: String
    let rejection = Locked<TransportError?>(nil)

    init(trust: ServerTrust, host: String) {
        self.trust = trust
        self.host = host
    }

    func urlSession(
        _ session: URLSession,
        task: URLSessionTask,
        didReceive challenge: URLAuthenticationChallenge
    ) async -> (URLSession.AuthChallengeDisposition, URLCredential?) {
        let space = challenge.protectionSpace
        guard space.authenticationMethod == NSURLAuthenticationMethodServerTrust, let serverTrust = space.serverTrust
        else { return (.performDefaultHandling, nil) }
        switch trust.verdict(host: host, leafDER: PeerCertificates.leafDER(of: serverTrust)) {
        case .systemValidation:
            return (.performDefaultHandling, nil)
        case .accept:
            return (.useCredential, URLCredential(trust: serverTrust))
        case .reject(let error):
            rejection.set(error)
            return (.cancelAuthenticationChallenge, nil)
        }
    }

    func urlSession(
        _ session: URLSession,
        task: URLSessionTask,
        willPerformHTTPRedirection response: HTTPURLResponse,
        newRequest request: URLRequest
    ) async -> URLRequest? {
        nil  // the adapter sees the 3xx response
    }
}
#endif
