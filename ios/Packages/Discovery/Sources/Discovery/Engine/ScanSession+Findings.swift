import Foundation

/// What the strategies found, merged into the registry and turned into follow-up jobs.
extension ScanSession {
    func ingest(_ report: BrandProber.Report, host: String) {
        if report.hostResponded || !report.candidates.isEmpty {
            noteAnswer(from: host)
        }
        for candidate in report.candidates {
            registry.add(candidate, at: Date())
        }
        publish()
    }

    func ingest(_ advertisement: SSDPAdvertisement) {
        let host = advertisement.host
        noteAnswer(from: host, fromSearch: true)
        var hint = HostHint(name: RankedName(advertisement.lgDeviceName, rank: .announced))
        if let uuid = advertisement.deviceUUID {
            hint.hardwareIDs.insert(HardwareID.uuid(uuid))
        }
        registry.addHint(hint, for: host)
        switch advertisement.target.lowercased() {
        case SSDP.SearchTarget.rokuECP.rawValue:
            registry.add(CandidateFactory.roku(advertisement), at: Date())
            enqueueProbe(host, brands: [.roku])
        case SSDP.SearchTarget.lgSecondScreen.rawValue:
            registry.add(CandidateFactory.lg(advertisement), at: Date())
            enqueueDescription(advertisement.location, host: host)
            enqueueProbe(host, brands: [.lg])
        case SSDP.SearchTarget.samsungRemoteControl.rawValue.lowercased():
            enqueueProbe(host, brands: [.samsung])
        default:
            enqueueDescription(advertisement.location, host: host)
        }
        publish()
    }

    func ingest(_ description: DeviceDescription?, host: String) {
        guard let description else { return }
        noteAnswer(from: host)
        var hint = HostHint(
            name: RankedName(description.friendlyName, rank: .announced),
            manufacturer: description.manufacturer,
            model: description.modelName
        )
        if let uuid = HardwareID.uuidValue(description.udn) {
            hint.hardwareIDs.insert(HardwareID.uuid(uuid))
        }
        registry.addHint(hint, for: host)
        let brands: Set<ProbeBrand> =
            description.isRokuECP ? [.roku] : ProbeBrand.brands(forManufacturer: description.manufacturer)
        enqueueProbe(host, brands: brands)
        publish()
    }

    func ingest(_ service: BonjourService) {
        noteBonjourService()
        guard let clue = BonjourClassifier.clue(for: service) else { return }
        if case .samsung(_, let infoHost?) = clue {
            ingest(clue, addresses: [infoHost])
        } else {
            enqueueResolution(service, clue: clue)
        }
    }

    func ingest(_ clue: BonjourClue, addresses: [String]) {
        guard let host = addresses.first(where: { IPv4Host($0)?.isLocalNetwork == true }) else { return }
        switch clue {
        case .androidTV(let name, let bluetoothMAC):
            let candidate = CandidateFactory.androidTV(
                host: host,
                name: name,
                bluetoothMAC: bluetoothMAC,
                source: .bonjour
            )
            registry.add(candidate, at: Date())
        case .samsung(let uuid, _):
            var hint = HostHint()
            if let uuid {
                hint.hardwareIDs.insert(HardwareID.uuid(uuid))
            }
            registry.addHint(hint, for: host)
            enqueueProbe(host, brands: [.samsung])
        case .receiver(let brands, let hint):
            registry.addHint(hint, for: host)
            enqueueProbe(host, brands: brands)
        }
        publish()
    }
}
