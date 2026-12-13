import Foundation

/// The root device of a UPnP device description (the XML at an SSDP LOCATION).
struct DeviceDescription: Hashable, Sendable {
    /// Descriptions longer than this are not fetched in full.
    static let maximumBytes = 131_072
    static let rokuECPService = "urn:roku-com:service:ecp:1"

    var deviceType: String?
    var friendlyName: String?
    var manufacturer: String?
    var modelName: String?
    var modelNumber: String?
    var serialNumber: String?
    /// `uuid:<uuid>` as written.
    var udn: String?
    /// Service types of the root device and its embedded devices (first 64).
    var serviceTypes: [String]

    init?(xml data: Data) {
        guard let root = try? XMLTree.parse(data), root.localName == "root", let device = root.child("device")
        else { return nil }
        deviceType = device.value("deviceType")
        friendlyName = DisplayText.clean(device.value("friendlyName"))
        manufacturer = DisplayText.clean(device.value("manufacturer"))
        modelName = DisplayText.clean(device.value("modelName"))
        modelNumber = DisplayText.clean(device.value("modelNumber"), maximumLength: 64)
        serialNumber = DisplayText.clean(device.value("serialNumber"), maximumLength: 64)
        udn = device.value("UDN")
        serviceTypes = Self.collectServiceTypes(of: device)
    }

    /// True for a Roku device (it serves the ECP service).
    var isRokuECP: Bool {
        serviceTypes.contains(Self.rokuECPService) || deviceType?.hasPrefix("urn:roku-com:device:") == true
    }

    private static func collectServiceTypes(of device: XMLNode) -> [String] {
        var devices = [device]
        if let embedded = device.child("deviceList") {
            devices += embedded.children(named: "device").prefix(16)
        }
        var types: [String] = []
        for node in devices {
            for service in node.child("serviceList")?.children(named: "service") ?? [] {
                guard let type = service.value("serviceType"), types.count < 64 else { continue }
                types.append(type)
            }
        }
        return types
    }
}
