import Foundation
import ProtocolSupport
import RemoteCore
import Transport

extension LGWebOSController {
    /// After registering: the service list, the model, the subscriptions, the pointer socket and the
    /// MAC addresses, all at once; then the keep-alive. Each part is optional: what fails stays off.
    func startServices(ticket: Int) async {
        await withTaskGroup(of: Void.self) { group in
            group.addTask { await self.loadServiceList() }
            group.addTask { await self.loadSystemInfo() }
            for subscription in LGSubscription.atConnect {
                group.addTask { await self.subscribe(subscription) }
            }
            group.addTask { await self.openPointer() }
            group.addTask { await self.learnMACAddresses() }
        }
        guard ticket == epoch else { return }
        startKeepAlive()
    }

    /// Subscribes; every reply, the first one included, updates the link in `dispatch`.
    func subscribe(_ subscription: LGSubscription) async {
        guard link != nil else { return }
        let id = nextRequestID()
        link?.subscriptions[id] = subscription
        guard let frame = try? SSAPCodec.subscribe(id: id, uri: subscription.uri),
            let reply = try? await exchange(id, frame: frame, timeout: timing.commandTimeout),
            case .success = reply.outcome
        else {
            link?.subscriptions[id] = nil
            return
        }
    }

    /// A subscription reply: the link takes the new value and, once connected, the state follows.
    func apply(_ subscription: LGSubscription, payload: [String: JSONValue]) {
        guard link != nil else { return }
        switch subscription {
        case .power:
            guard let power = LGPowerState(payload: payload) else { return }
            link?.powerState = power
            link?.screenTurnedOff = power.isScreenOff
        case .foregroundApp:
            guard payload["appId"] != nil else { return }
            link?.foregroundAppID = LGForegroundApp.appID(from: payload)
        case .volume:
            guard let volume = LGVolumeStatus(payload: payload) else { return }
            link?.volume = volume
        case .inputs:
            guard let inputs = LGInputs.devices(from: payload) else { return }
            link?.inputs = inputs
        case .launchPoints:
            applyLaunchPoints(payload)
        case .keyboard:
            guard let focused = LGKeyboard.isFocused(payload) else { return }
            link?.isTextInputFocused = focused
        }
        refresh()
    }

    /// Asks for the pointer socket and opens it. Over TLS it must present the main socket's
    /// certificate (docs/protocols/lg.md section 9.1).
    func openPointer() async {
        guard let current = link, current.pointer == nil, !current.pointerRefused else { return }
        let reply: [String: JSONValue]
        do {
            reply = try await query(LGURI.getPointerInputSocket, timeout: timing.commandTimeout)
        } catch {
            if TVError(mapping: error) == .unsupported {
                link?.pointerRefused = true
            }
            return
        }
        guard let path = reply["socketPath"]?.stringValue,
            let url = LGPointerSocket.url(socketPath: path, tvHost: device.host, main: current.endpoint)
        else { return }
        let pin = current.connection.peerCertificate?.sha256 ?? current.credentials.pinnedCertificateSHA256
        let trust: ServerTrust = url.scheme == "wss" ? .trustOnFirstUse(pinnedSHA256: pin) : .system
        let request = WebSocketRequest(url: url, trust: trust, connectTimeout: timing.connectTimeout)
        guard let pointer = try? await dependencies.webSockets.connect(request) else { return }
        guard link?.id == current.id, link?.pointer == nil else {
            await pointer.close()
            return
        }
        link?.pointerGeneration += 1
        let generation = link?.pointerGeneration ?? 0
        link?.pointer = pointer
        link?.pointerAvailable = true
        link?.pointerTask = drain(pointer, link: current.id, generation: generation)
    }

    /// The pointer socket closed: the next button or pointer command opens a new one.
    func pointerEnded(link id: Int, generation: Int) async {
        guard let current = link, current.id == id, current.pointerGeneration == generation else { return }
        link?.pointer = nil
        link?.pointerTask = nil
    }

    /// A request every `keepAliveInterval`; `keepAliveTimeout` of silence ends the link.
    func startKeepAlive() {
        guard let id = link?.id else { return }
        let supervisor = KeepAliveSupervisor(
            interval: timing.keepAliveInterval,
            timeout: timing.keepAliveTimeout,
            clock: dependencies.clock,
            ping: { [weak self] in
                guard let self else { return }
                try await self.ping(link: id)
            },
            onTimeout: { [weak self] in
                guard let self else { return }
                await self.linkEnded(id)
            }
        )
        link?.keepAlive = supervisor
        supervisor.start()
    }

    /// Sends a request without waiting: its reply, like every frame, counts as activity.
    func ping(link id: Int) async throws {
        guard let current = link, current.id == id else {
            throw TVError.unreachable
        }
        let frame = try SSAPCodec.request(id: nextRequestID(), uri: LGURI.getPowerState)
        try await current.connection.send(.text(frame))
    }

    private func loadServiceList() async {
        guard let payload = try? await query(LGURI.getServiceList, timeout: timing.commandTimeout) else { return }
        link?.services = LGServices.names(from: payload)
    }

    /// The model name (`getSystemInfo`, section 5.2); it needs no permission.
    private func loadSystemInfo() async {
        guard let payload = try? await query(LGURI.getSystemInfo, timeout: timing.commandTimeout) else { return }
        link?.model = LGText.displayName(payload["modelName"]?.stringValue)
    }

    /// Learns the Wake-on-LAN addresses and keeps them with the credentials.
    private func learnMACAddresses() async {
        guard let payload = try? await query(LGURI.getNetworkInfo, timeout: timing.commandTimeout) else { return }
        let learned = LGNetworkInfo.macAddresses(from: payload)
        guard !learned.isEmpty, var credentials = link?.credentials else { return }
        link?.macAddresses = learned
        let text = LGCredentialKey.text(learned)
        guard credentials.extras[LGCredentialKey.macAddresses] != text else { return }
        credentials.extras[LGCredentialKey.macAddresses] = text
        link?.credentials = credentials
        try? await dependencies.credentials.setCredentials(credentials, for: device.id)
    }

    /// The first reply holds every app; later ones add, replace or remove one.
    private func applyLaunchPoints(_ payload: [String: JSONValue]) {
        if let apps = LGLaunchPoints.apps(from: payload, tvHost: device.host) {
            link?.apps = apps
            return
        }
        guard var apps = link?.apps, let change = LGLaunchPoints.change(from: payload, tvHost: device.host) else {
            return
        }
        switch change {
        case .upsert(let app):
            if let index = apps.firstIndex(where: { $0.id == app.id }) {
                apps[index] = app
            } else if apps.count < LGLaunchPoints.maximumCount {
                apps.append(app)
            }
        case .remove(let id):
            apps.removeAll { $0.id == id }
        }
        link?.apps = apps
    }

    /// Reads the pointer socket (the TV sends nothing there) to notice when it closes.
    private func drain(_ pointer: any WebSocketConnection, link id: Int, generation: Int) -> Task<Void, Never> {
        Task { [weak self] in
            do {
                for try await _ in pointer.messages {}
            } catch {
                // A failed pointer socket ends like a closed one.
            }
            await self?.pointerEnded(link: id, generation: generation)
        }
    }
}
