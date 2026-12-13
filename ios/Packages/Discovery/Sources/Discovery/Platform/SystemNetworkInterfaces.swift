import Foundation

#if canImport(Darwin)
import Darwin
#elseif canImport(Glibc)
import Glibc
#elseif canImport(Musl)
import Musl
#endif

/// The device's IPv4 interfaces from `getifaddrs`.
struct SystemNetworkInterfaces: NetworkInterfaceProviding {
    func currentInterfaces() -> [NetworkInterface] {
        var head: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&head) == 0 else { return [] }
        defer { freeifaddrs(head) }
        var interfaces: [NetworkInterface] = []
        var cursor = head
        while let current = cursor, interfaces.count < 64 {
            cursor = current.pointee.ifa_next
            guard let address = current.pointee.ifa_addr, let netmask = current.pointee.ifa_netmask,
                Int32(address.pointee.sa_family) == AF_INET, let name = current.pointee.ifa_name
            else { continue }
            let flags = UInt32(truncatingIfNeeded: current.pointee.ifa_flags)
            interfaces.append(
                NetworkInterface(
                    name: String(cString: name),
                    address: IPv4Host(value: ipv4Value(address)).description,
                    netmask: IPv4Host(value: ipv4Value(netmask)).description,
                    isUp: flags & UInt32(truncatingIfNeeded: IFF_UP) != 0,
                    isLoopback: flags & UInt32(truncatingIfNeeded: IFF_LOOPBACK) != 0
                )
            )
        }
        return interfaces
    }
}

/// The address bytes of an IPv4 `sockaddr`. BSD netmasks may be shorter than a `sockaddr_in`
/// (`sa_len` covers only the significant bytes), so only the bytes it covers are read.
private func ipv4Value(_ pointer: UnsafeMutablePointer<sockaddr>) -> UInt32 {
    let raw = UnsafeRawPointer(pointer)
    let addressOffset = 4
    #if canImport(Darwin)
    let available = max(0, min(Int(pointer.pointee.sa_len) - addressOffset, 4))
    #else
    let available = 4
    #endif
    var value: UInt32 = 0
    for index in 0..<4 {
        let byte = index < available ? raw.load(fromByteOffset: addressOffset + index, as: UInt8.self) : 0
        value = (value << 8) | UInt32(byte)
    }
    return value
}
