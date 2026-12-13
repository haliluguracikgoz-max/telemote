import Foundation
import RemoteCore

// The top bar: the TV menu (switch to another saved TV, add a TV) and settings.
extension RemoteScreenModel {
    /// The TVs the TV menu lists, in the saved order, with this remote's TV as it is now. This TV
    /// comes first when it is not saved (yet).
    public var tvChoices: [TVDevice] {
        guard savedTVs.contains(where: { $0.id == device.id }) else { return [device] + savedTVs }
        return savedTVs.map { $0.id == device.id ? device : $0 }
    }

    /// The TV menu's selection, for a picker: it is always this remote's TV. Setting another saved
    /// TV's id asks the app to switch to it (`selectTV(_:)`).
    public var selectedTVID: DeviceID {
        get { device.id }
        set { selectTV(newValue) }
    }

    /// The user picked a TV in the TV menu: another saved TV opens its remote. Picking this
    /// remote's TV, or one that is no longer saved, does nothing.
    public func selectTV(_ id: DeviceID) {
        guard id != device.id, let picked = savedTVs.first(where: { $0.id == id }) else { return }
        onRoute?(.switchTV(picked))
    }

    /// "Add a TV" in the TV menu.
    public func addTV() {
        onRoute?(.addTV)
    }

    /// The settings button.
    public func openSettings() {
        onRoute?(.settings)
    }
}
