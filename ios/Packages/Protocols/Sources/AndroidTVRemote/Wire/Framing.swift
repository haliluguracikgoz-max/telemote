import Foundation

/// Every message on both ports is preceded by its length as a protobuf varint (§4). The limits
/// are ours: a TV message never comes close to them, and a length-delimited stream cannot
/// resynchronise, so a violation closes the connection.
enum Framing {
    static let maximumMessageSize = 65_536
    static let maximumLengthPrefixSize = 5

    /// The payload with its length prefix, ready to write to the TLS stream.
    static func frame(_ payload: [UInt8]) -> Data {
        var writer = ProtobufWriter()
        writer.writeVarint(UInt64(payload.count))
        return Data(writer.bytes + payload)
    }

    /// Several payloads in one write, in order.
    static func frames(_ payloads: [[UInt8]]) -> Data {
        var data = Data()
        for payload in payloads {
            data.append(frame(payload))
        }
        return data
    }
}

/// Collects incoming chunks (cut anywhere) and returns complete payloads. A declared length above
/// `Framing.maximumMessageSize` or a length prefix longer than 5 bytes throws as soon as it is seen,
/// before the body is buffered.
struct FrameDecoder: Sendable {
    private var buffer: [UInt8] = []

    /// Bytes waiting for the rest of their frame.
    var bufferedByteCount: Int { buffer.count }

    /// Appends `chunk` and returns the payloads it completed, in order.
    mutating func append(_ chunk: some Sequence<UInt8>) throws -> [[UInt8]] {
        buffer.append(contentsOf: chunk)
        var payloads: [[UInt8]] = []
        var start = 0
        while let prefix = try lengthPrefix(at: start) {
            let bodyStart = start + prefix.size
            guard buffer.count - bodyStart >= prefix.length else { break }
            payloads.append(Array(buffer[bodyStart..<bodyStart + prefix.length]))
            start = bodyStart + prefix.length
        }
        buffer.removeFirst(start)
        return payloads
    }

    /// The declared length and the size of its prefix at `start`, or nil when the prefix is not
    /// complete yet. Accumulates in 64 bits, so a 5-byte prefix cannot wrap on 32-bit watchOS.
    private func lengthPrefix(at start: Int) throws -> (length: Int, size: Int)? {
        var length: UInt64 = 0
        var index = start
        while index < buffer.count {
            let byte = buffer[index]
            length |= UInt64(byte & 0x7F) << (7 * (index - start))
            index += 1
            if byte & 0x80 == 0 {
                guard length <= UInt64(Framing.maximumMessageSize) else { throw WireError.frameTooLarge }
                return (Int(length), index - start)
            }
            guard index - start < Framing.maximumLengthPrefixSize else { throw WireError.lengthPrefixTooLong }
        }
        return nil
    }
}
