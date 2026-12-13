import CoreGraphics
import ImageIO
import UIKit
import UniformTypeIdentifiers
import XCTest

/// When snapshot tests run, where their references live and how close a new shot must come (#26).
enum SnapshotSettings {
    /// ios.yml sets `TEST_RUNNER_TELEMOTE_SNAPSHOTS=1` for a snapshot run; the runner sees it
    /// without the prefix.
    static var isEnabled: Bool { environment["TELEMOTE_SNAPSHOTS"] == "1" }
    /// Every shot becomes the new reference (`TEST_RUNNER_TELEMOTE_RECORD_SNAPSHOTS=1`).
    static var isRecording: Bool { environment["TELEMOTE_RECORD_SNAPSHOTS"] == "1" }
    /// A pixel counts as changed when one of its channels moves more than this, out of 255.
    static let channelTolerance = 24
    /// A screen fails when more than this share of its pixels changed.
    static let changedShareTolerance = 0.003

    /// The references of this simulator: "<device>-<iOS version>" with underscores for spaces, for
    /// example `iPhone_17_Pro-27.2`. Another device or iOS runtime gets a folder of its own.
    @MainActor
    static var folderName: String {
        let device = environment["SIMULATOR_DEVICE_NAME"] ?? UIDevice.current.model
        let version = environment["SIMULATOR_RUNTIME_VERSION"] ?? UIDevice.current.systemVersion
        return "\(device)-\(version)".replacingOccurrences(of: " ", with: "_")
    }

    /// `ios/AppUITests/Snapshots/<folderName>/` in the checkout the tests were built from. The
    /// simulator reads the Mac's files, so the tests read and name references by this path.
    @MainActor
    static var referenceDirectory: URL {
        URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent()
            .appending(path: "Snapshots", directoryHint: .isDirectory)
            .appending(path: folderName, directoryHint: .isDirectory)
    }

    private static var environment: [String: String] { ProcessInfo.processInfo.environment }
}

/// A shot as references store it: 8-bit RGBA in sRGB, rows from top to bottom, one pixel per point
/// (a third of an @3x screen's pixels, which keeps the references small).
struct SnapshotBitmap: Equatable {
    let width: Int
    let height: Int
    /// Premultiplied RGBA, `width * 4` bytes per row.
    var bytes: [UInt8]
}

/// A screen that never matched its reference: its last shot and how it differed.
private struct SnapshotMismatch {
    /// nil when no screenshot could be read.
    let shot: SnapshotBitmap?
    /// nil when the sizes differ, or without a shot.
    let difference: SnapshotDifference?

    var summary: String {
        if let difference {
            return String(format: "%.2f%% of its pixels changed", difference.changedShare * 100)
        }
        return shot == nil ? "no screenshot" : "its size changed"
    }
}

/// Where a shot differs from its reference.
struct SnapshotDifference {
    /// The share of pixels where a channel moved more than the tolerance, 0...1.
    let changedShare: Double
    /// The reference faded to light gray, with the changed pixels in magenta.
    let picture: SnapshotBitmap
}

extension SnapshotBitmap {
    /// The whole screen, drawn at `size` (the screen in points, so one pixel per point).
    @MainActor
    init?(screenshot: XCUIScreenshot, size: CGSize) {
        guard let cgImage = screenshot.image.cgImage else { return nil }
        self.init(cgImage, width: Int(size.width.rounded()), height: Int(size.height.rounded()))
    }

    /// A reference, read back from its PNG file; nil when there is none.
    init?(contentsOf url: URL) {
        guard
            let data = try? Data(contentsOf: url),
            let source = CGImageSourceCreateWithData(data as CFData, nil),
            let image = CGImageSourceCreateImageAtIndex(source, 0, nil)
        else { return nil }
        self.init(image, width: image.width, height: image.height)
    }

    /// `image` drawn at `width` × `height` pixels.
    init?(_ image: CGImage, width: Int, height: Int) {
        guard width > 0, height > 0, let space = CGColorSpace(name: CGColorSpace.sRGB) else { return nil }
        var bytes = [UInt8](repeating: 0, count: width * height * 4)
        let drawn = bytes.withUnsafeMutableBytes { buffer -> Bool in
            guard
                let context = CGContext(
                    data: buffer.baseAddress,
                    width: width,
                    height: height,
                    bitsPerComponent: 8,
                    bytesPerRow: width * 4,
                    space: space,
                    bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue
                )
            else { return false }
            context.interpolationQuality = .high
            context.draw(image, in: CGRect(x: 0, y: 0, width: width, height: height))
            return true
        }
        guard drawn else { return nil }
        self.init(width: width, height: height, bytes: bytes)
    }

    /// The bitmap as a PNG file, the references' format.
    var pngData: Data? {
        guard
            let space = CGColorSpace(name: CGColorSpace.sRGB),
            let provider = CGDataProvider(data: Data(bytes) as CFData),
            let image = CGImage(
                width: width,
                height: height,
                bitsPerComponent: 8,
                bitsPerPixel: 32,
                bytesPerRow: width * 4,
                space: space,
                bitmapInfo: CGBitmapInfo(rawValue: CGImageAlphaInfo.premultipliedLast.rawValue),
                provider: provider,
                decode: nil,
                shouldInterpolate: false,
                intent: .defaultIntent
            )
        else { return nil }
        let data = NSMutableData()
        let png = UTType.png.identifier as CFString
        guard let destination = CGImageDestinationCreateWithData(data as CFMutableData, png, 1, nil) else {
            return nil
        }
        CGImageDestinationAddImage(destination, image, nil)
        return CGImageDestinationFinalize(destination) ? data as Data : nil
    }

    /// Paints `rect` (points, origin top left) flat gray, so nothing that happens there counts.
    mutating func mask(_ rect: CGRect) {
        let area = rect.integral.intersection(CGRect(x: 0, y: 0, width: width, height: height))
        guard !area.isNull, !area.isEmpty else { return }
        for row in Int(area.minY)..<Int(area.maxY) {
            for column in Int(area.minX)..<Int(area.maxX) {
                let index = (row * width + column) * 4
                bytes[index] = 128
                bytes[index + 1] = 128
                bytes[index + 2] = 128
                bytes[index + 3] = 255
            }
        }
    }

    /// How this shot differs from `reference`; nil when their sizes differ.
    func difference(from reference: SnapshotBitmap, channelTolerance: Int) -> SnapshotDifference? {
        guard width == reference.width, height == reference.height else { return nil }
        var picture = reference
        let changed = bytes.withUnsafeBufferPointer { shot in
            reference.bytes.withUnsafeBufferPointer { original in
                picture.bytes.withUnsafeMutableBufferPointer { output in
                    Self.markChanges(shot: shot, reference: original, into: output, tolerance: channelTolerance)
                }
            }
        }
        return SnapshotDifference(changedShare: Double(changed) / Double(max(width * height, 1)), picture: picture)
    }

    /// Writes the faded reference with magenta changes into `output` and counts the changed pixels.
    private static func markChanges(
        shot: UnsafeBufferPointer<UInt8>,
        reference: UnsafeBufferPointer<UInt8>,
        into output: UnsafeMutableBufferPointer<UInt8>,
        tolerance: Int
    ) -> Int {
        var changed = 0
        var index = 0
        while index + 3 < shot.count {
            var delta = 0
            for channel in index...(index + 3) {
                delta = max(delta, abs(Int(shot[channel]) - Int(reference[channel])))
            }
            let red = Int(reference[index])
            let green = Int(reference[index + 1])
            let blue = Int(reference[index + 2])
            let faded = UInt8(255 - (255 - (red * 3 + green * 6 + blue) / 10) / 4)
            if delta > tolerance {
                changed += 1
            }
            output[index] = delta > tolerance ? 255 : faded
            output[index + 1] = delta > tolerance ? 0 : faded
            output[index + 2] = delta > tolerance ? 255 : faded
            output[index + 3] = 255
            index += 4
        }
        return changed
    }
}

extension XCTestCase {
    /// Compares the screen with the reference `<name>.png` under the rules in `SnapshotSettings`.
    /// `masks` are screen rectangles in points left out of the comparison (the keyboard, a
    /// countdown, an animation). A missing reference or a recording run attaches the shot as
    /// `snapshot--<folder>--<name>` and fails; a shot that differs is attached the same way, with
    /// `snapshot-diff--<folder>--<name>` beside it. A screen that differs only a little (still
    /// settling: a connection, content arriving late) gets up to three more tries, a second apart.
    @MainActor
    func verifySnapshot(
        named name: String,
        of app: XCUIApplication,
        masking masks: [CGRect] = [],
        file: StaticString = #filePath,
        line: UInt = #line
    ) {
        let folder = SnapshotSettings.folderName
        let url = SnapshotSettings.referenceDirectory.appending(path: "\(name).png")
        // The app fills the screen, so its frame is the screen in points.
        let screen = app.frame.size
        guard !SnapshotSettings.isRecording, let reference = SnapshotBitmap(contentsOf: url) else {
            if let shot = settledShot(size: screen, masking: masks) {
                attach(shot, named: "snapshot--\(folder)--\(name)")
            }
            XCTFail("Recorded \(name): add it to ios/AppUITests/Snapshots/\(folder)/", file: file, line: line)
            return
        }
        guard let failure = mismatch(with: reference, size: screen, masking: masks) else { return }
        if let shot = failure.shot {
            attach(shot, named: "snapshot--\(folder)--\(name)")
        }
        if let difference = failure.difference {
            attach(difference.picture, named: "snapshot-diff--\(folder)--\(name)")
        }
        XCTFail("\(name) differs from its reference: \(failure.summary)", file: file, line: line)
    }

    /// nil once the screen matches `reference`; otherwise the last of up to four tries, a second
    /// apart. A screen that differs in size or in more than 5% of its pixels is not settling but
    /// changed, so it is not tried again (a run where every reference is out of date stays short).
    @MainActor
    private func mismatch(
        with reference: SnapshotBitmap,
        size: CGSize,
        masking masks: [CGRect]
    ) -> SnapshotMismatch? {
        var last = SnapshotMismatch(shot: nil, difference: nil)
        for attempt in 0..<4 {
            if attempt > 0 {
                Thread.sleep(forTimeInterval: 1)
            }
            guard let shot = settledShot(size: size, masking: masks) else { return last }
            let difference = shot.difference(from: reference, channelTolerance: SnapshotSettings.channelTolerance)
            last = SnapshotMismatch(shot: shot, difference: difference)
            guard let share = difference?.changedShare, share <= 0.05 else { return last }
            if share <= SnapshotSettings.changedShareTolerance {
                return nil
            }
        }
        return last
    }

    /// Screen rectangles to leave out of a snapshot: the full-width rows of the elements with
    /// `identifiers` (a countdown, whose text changes width), and, with `keyboard`, everything from
    /// just above the keyboard down, once it has appeared (up to five seconds; none shows when the
    /// simulator uses the Mac's keyboard) and finished sliding in. The keyboard and its suggestions
    /// are the system's.
    @MainActor
    func snapshotMasks(in app: XCUIApplication, keyboard: Bool = false, identifiers: [String] = []) -> [CGRect] {
        let screen = app.frame
        var masks: [CGRect] = []
        for identifier in identifiers {
            let target = element(identifier, in: app)
            if target.exists {
                let row = target.frame
                masks.append(CGRect(x: 0, y: row.minY - 4, width: screen.width, height: row.height + 8))
            }
        }
        let keys = app.keyboards.firstMatch
        if keyboard, keys.waitForExistence(timeout: 5) {
            Thread.sleep(forTimeInterval: 1)
            let top = max(keys.frame.minY - 8, 0)
            masks.append(CGRect(x: 0, y: top, width: screen.width, height: screen.maxY - top))
        }
        return masks
    }

    /// Screenshots at `size`, with `masks` painted over, until two in a row are equal (animations
    /// and transitions have ended); after about five seconds, the last one.
    @MainActor
    private func settledShot(size: CGSize, masking masks: [CGRect]) -> SnapshotBitmap? {
        var previous: SnapshotBitmap?
        for _ in 0..<20 {
            guard var shot = SnapshotBitmap(screenshot: XCUIScreen.main.screenshot(), size: size) else {
                return previous
            }
            for mask in masks {
                shot.mask(mask)
            }
            if shot == previous {
                return shot
            }
            previous = shot
            Thread.sleep(forTimeInterval: 0.25)
        }
        return previous
    }

    @MainActor
    private func attach(_ bitmap: SnapshotBitmap, named name: String) {
        guard let png = bitmap.pngData else { return }
        let attachment = XCTAttachment(data: png, uniformTypeIdentifier: UTType.png.identifier)
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }
}
