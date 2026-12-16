// Composes the App Store screenshots (#30) on macOS. Each store shot that StoreScreenshotUITests keeps
// at the device's resolution goes, at that same size, onto the brand background under its caption
// from store/screenshots/captions.json, framed like the device. App Store Connect refuses images with
// an alpha channel, so every output is opaque RGB, and each file is read back to check that.
//
//   swiftc -O -swift-version 5 tools/appstore/compose.swift -o compose
//   ./compose <shots dir> <captions.json> <metadata dir> <out dir> <dark|light>
//
// Input: <shots dir>/<device>/store-<lang>-<nn>-<screen>-<look>.png, device iphone or ipad.
// Output, for every store locale folder in <metadata dir> (a folder with a name.txt; its language
// picks the shots and the captions):
//   <out dir>/composed/<locale>/<display type>/<nn>-<screen>.png   what app-store.yml uploads
//   <out dir>/sheets/<lang>-<device>.png                           one contact sheet each, for review

import CoreGraphics
import CoreText
import Foundation
import ImageIO
import UniformTypeIdentifiers

func fail(_ message: String) -> Never {
    FileHandle.standardError.write(Data("compose: \(message)\n".utf8))
    exit(1)
}

func color(_ hex: UInt32, alpha: CGFloat = 1) -> CGColor {
    CGColor(
        srgbRed: CGFloat((hex >> 16) & 0xFF) / 255,
        green: CGFloat((hex >> 8) & 0xFF) / 255,
        blue: CGFloat(hex & 0xFF) / 255,
        alpha: alpha
    )
}

/// App Store Connect's screenshot display type for a portrait shot of this many pixels.
func displayType(width: Int, height: Int) -> String? {
    switch (width, height) {
    case (1206, 2622), (1179, 2556): return "APP_IPHONE_61"
    case (1320, 2868), (1290, 2796), (1260, 2736): return "APP_IPHONE_67"
    case (2064, 2752), (2048, 2732): return "APP_IPAD_PRO_3GEN_129"
    default: return nil
    }
}

/// Where things sit, as fractions of the canvas (or of the screen, for the device's own parts).
struct Layout {
    /// Space above the caption, of the height.
    let captionTop: CGFloat
    /// The caption's widest line, of the width.
    let captionWidth: CGFloat
    /// The caption's starting font size, of the width (it shrinks until it fits in two lines).
    let fontSize: CGFloat
    /// Space above the device, of the height.
    let deviceTop: CGFloat
    /// Space below the device, of the height.
    let bottom: CGFloat
    /// The screen's corner radius, of the screen's width.
    let corner: CGFloat
    /// The bezel around the screen, of the screen's width.
    let bezel: CGFloat
    /// Whether the device has a Dynamic Island to draw over the status bar.
    let island: Bool

    static let phone = Layout(
        captionTop: 0.05, captionWidth: 0.86, fontSize: 0.074, deviceTop: 0.195, bottom: 0.04,
        corner: 0.14, bezel: 0.026, island: true
    )
    static let pad = Layout(
        captionTop: 0.045, captionWidth: 0.8, fontSize: 0.052, deviceTop: 0.17, bottom: 0.04,
        corner: 0.03, bezel: 0.018, island: false
    )
}

struct Palette {
    let top: CGColor
    let bottom: CGColor
    let glow: CGColor
    let glowEnd: CGColor
    let caption: CGColor
    let bezel: CGColor
    let rim: CGColor
    let shadow: CGColor

    /// The brand tokens (shared/design-tokens/tokens.json): indigo and teal.
    static func of(dark: Bool) -> Palette {
        if dark {
            return Palette(
                top: color(0x182253), bottom: color(0x060A1E), glow: color(0x23CEE1, alpha: 0.2),
                glowEnd: color(0x23CEE1, alpha: 0), caption: color(0xFFFFFF), bezel: color(0x05070D),
                rim: color(0xFFFFFF, alpha: 0.16), shadow: color(0x000000, alpha: 0.55)
            )
        }
        return Palette(
            top: color(0xF4F6FB), bottom: color(0xDCE2EF), glow: color(0x23CEE1, alpha: 0.16),
            glowEnd: color(0x23CEE1, alpha: 0), caption: color(0x0A102E), bezel: color(0x0A102E),
            rim: color(0x000000, alpha: 0.1), shadow: color(0x0A102E, alpha: 0.28)
        )
    }
}

/// One raw store shot.
struct Shot {
    let device: String
    let language: String
    /// "01-remote": its place in the listing and its name.
    let screen: String
    let url: URL

    /// The caption's key: "remote", "tv-list".
    var key: String {
        let parts = screen.split(separator: "-", maxSplits: 1)
        return parts.count == 2 ? String(parts[1]) : screen
    }
}

struct Composed {
    let screen: String
    let image: CGImage
}

struct Composer {
    let shotsDirectory: URL
    let captions: [String: [String: String]]
    let locales: [String]
    let outputDirectory: URL
    let look: String
    let palette: Palette

    func run() {
        var written = 0
        for device in ["iphone", "ipad"] {
            let all = shots(device: device)
            guard !all.isEmpty else { fail("no \(device) shots in the \(look) look") }
            let english = Set(all.filter { $0.language == "en" }.map { $0.screen })
            guard !english.isEmpty else { fail("no English \(device) shots") }
            guard english.count <= 10 else { fail("\(english.count) \(device) screens: the store takes 10") }

            var composed: [String: [Composed]] = [:]
            for language in Set(all.map { $0.language }).sorted() {
                let mine = all.filter { $0.language == language }
                let missing = english.subtracting(mine.map { $0.screen })
                guard missing.isEmpty else {
                    fail("\(device) \(language): no \(missing.sorted().joined(separator: ", "))")
                }
                guard let texts = captions[language] else { fail("no captions for \(language)") }
                for shot in mine where english.contains(shot.screen) {
                    guard let caption = texts[shot.key], !caption.isEmpty else {
                        fail("no \(language) caption for \(shot.key)")
                    }
                    let image = compose(shot, caption: caption)
                    composed[language, default: []].append(Composed(screen: shot.screen, image: image))
                }
            }

            for locale in locales {
                let language = String(locale.prefix { $0 != "-" }).lowercased()
                guard let images = composed[language] else { fail("no \(device) shots for \(locale)") }
                for item in images {
                    guard let display = displayType(width: item.image.width, height: item.image.height) else {
                        fail("no App Store display type for \(item.image.width)x\(item.image.height)")
                    }
                    let url = outputDirectory
                        .appendingPathComponent("composed", isDirectory: true)
                        .appendingPathComponent(locale, isDirectory: true)
                        .appendingPathComponent(display, isDirectory: true)
                        .appendingPathComponent("\(item.screen).png")
                    writePNG(item.image, to: url)
                    written += 1
                }
            }
            for (language, images) in composed {
                let url = outputDirectory
                    .appendingPathComponent("sheets", isDirectory: true)
                    .appendingPathComponent("\(language)-\(device).png")
                writeSheet(images.map { $0.image }, to: url)
            }
        }
        print("compose: wrote \(written) screenshots for \(locales.count) store locales")
    }

    // MARK: - Shots

    func shots(device: String) -> [Shot] {
        let folder = shotsDirectory.appendingPathComponent(device, isDirectory: true)
        let files = (try? FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: nil)) ?? []
        let suffix = "-\(look)"
        return files.compactMap { url -> Shot? in
            let name = url.deletingPathExtension().lastPathComponent
            guard url.pathExtension.lowercased() == "png", name.hasPrefix("store-"), name.hasSuffix(suffix) else {
                return nil
            }
            let core = String(name.dropFirst("store-".count).dropLast(suffix.count))
            let parts = core.split(separator: "-", maxSplits: 1)
            guard parts.count == 2 else { return nil }
            return Shot(device: device, language: String(parts[0]), screen: String(parts[1]), url: url)
        }
        .sorted { $0.screen < $1.screen }
    }

    // MARK: - Drawing

    func compose(_ shot: Shot, caption: String) -> CGImage {
        guard let source = CGImageSourceCreateWithURL(shot.url as CFURL, nil),
              let image = CGImageSourceCreateImageAtIndex(source, 0, nil)
        else { fail("cannot read \(shot.url.path)") }
        guard image.height > image.width else { fail("\(shot.url.lastPathComponent) is not portrait") }
        let layout = shot.device == "ipad" ? Layout.pad : Layout.phone
        let width = CGFloat(image.width)
        let height = CGFloat(image.height)
        let context = makeContext(width: image.width, height: image.height)

        // The device fits between deviceTop and bottom, bezel included.
        let available = (1 - layout.deviceTop - layout.bottom) * height
        let scale = available / (height + 2 * layout.bezel * width)
        let screenSize = CGSize(width: width * scale, height: height * scale)
        let bezel = layout.bezel * screenSize.width
        let screenTop = height - layout.deviceTop * height - bezel
        let screen = CGRect(
            x: (width - screenSize.width) / 2, y: screenTop - screenSize.height,
            width: screenSize.width, height: screenSize.height
        )

        drawBackground(in: context, width: width, height: height, glowAt: CGPoint(x: screen.midX, y: screen.midY))
        let lines = layoutCaption(caption, language: shot.language, maxWidth: width * layout.captionWidth,
                                  startSize: width * layout.fontSize)
        drawCaption(lines, in: context, width: width,
                    top: height - layout.captionTop * height,
                    bottom: height - (layout.deviceTop - 0.015) * height)
        drawDevice(image, in: context, screen: screen, layout: layout)

        guard let result = context.makeImage() else { fail("cannot draw \(shot.url.lastPathComponent)") }
        return result
    }

    func makeContext(width: Int, height: Int) -> CGContext {
        // No alpha: App Store Connect refuses screenshots with an alpha channel.
        guard let space = CGColorSpace(name: CGColorSpace.sRGB),
              let context = CGContext(
                  data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: 0, space: space,
                  bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue
              )
        else { fail("cannot make a \(width)x\(height) bitmap") }
        context.interpolationQuality = .high
        context.setShouldAntialias(true)
        context.setShouldSmoothFonts(true)
        return context
    }

    func gradient(_ colors: [CGColor]) -> CGGradient {
        let locations: [CGFloat] = [0, 1]
        guard let space = CGColorSpace(name: CGColorSpace.sRGB),
              let gradient = CGGradient(colorsSpace: space, colors: colors as CFArray, locations: locations)
        else { fail("cannot make a gradient") }
        return gradient
    }

    func drawBackground(in context: CGContext, width: CGFloat, height: CGFloat, glowAt center: CGPoint) {
        context.drawLinearGradient(
            gradient([palette.top, palette.bottom]),
            start: CGPoint(x: 0, y: height), end: CGPoint(x: 0, y: 0), options: []
        )
        context.drawRadialGradient(
            gradient([palette.glow, palette.glowEnd]),
            startCenter: center, startRadius: 0, endCenter: center, endRadius: max(width, height) * 0.55,
            options: []
        )
    }

    func font(size: CGFloat, language: String) -> CTFont {
        if let font = CTFontCreateUIFontForLanguage(.emphasizedSystem, size, language as CFString) {
            return font
        }
        return CTFontCreateWithName("Helvetica-Bold" as CFString, size, nil)
    }

    func line(_ text: String, font: CTFont) -> CTLine {
        let attributes: [NSAttributedString.Key: Any] = [
            NSAttributedString.Key(kCTFontAttributeName as String): font,
            NSAttributedString.Key(kCTForegroundColorAttributeName as String): palette.caption,
        ]
        return CTLineCreateWithAttributedString(NSAttributedString(string: text, attributes: attributes) as CFAttributedString)
    }

    func lineWidth(_ line: CTLine) -> CGFloat {
        CGFloat(CTLineGetTypographicBounds(line, nil, nil, nil)) - CGFloat(CTLineGetTrailingWhitespaceWidth(line))
    }

    /// The caption on one line, or on two balanced lines (a break after punctuation preferred),
    /// shrinking the font until it fits.
    func layoutCaption(_ text: String, language: String, maxWidth: CGFloat, startSize: CGFloat) -> (lines: [CTLine], font: CTFont) {
        var size = startSize
        while size >= startSize * 0.55 {
            let captionFont = font(size: size, language: language)
            let single = line(text, font: captionFont)
            if lineWidth(single) <= maxWidth {
                return ([single], captionFont)
            }
            // Only plain spaces break: French keeps its no-break spaces (U+00A0, U+202F) whole.
            let words = text.components(separatedBy: " ")
            var best: (score: CGFloat, lines: [CTLine])?
            if words.count > 1 {
                for cut in 1..<words.count {
                    let firstText = words[..<cut].joined(separator: " ")
                    let first = line(firstText, font: captionFont)
                    let second = line(words[cut...].joined(separator: " "), font: captionFont)
                    let widest = max(lineWidth(first), lineWidth(second))
                    guard widest <= maxWidth else { continue }
                    let afterPunctuation = [",", ":", ";", ".", "?", "!", "\u{061F}", "\u{2014}", "\u{2013}", "\u{060C}"]
                        .contains { firstText.hasSuffix($0) }
                    let score = afterPunctuation ? widest * 0.9 : widest
                    if score < (best?.score ?? .infinity) {
                        best = (score, [first, second])
                    }
                }
            }
            if let best {
                return (best.lines, captionFont)
            }
            size *= 0.94
        }
        fail("the caption \"\(text)\" does not fit on two lines")
    }

    func drawCaption(_ caption: (lines: [CTLine], font: CTFont), in context: CGContext, width: CGFloat,
                     top: CGFloat, bottom: CGFloat) {
        let ascent = CTFontGetAscent(caption.font)
        let descent = CTFontGetDescent(caption.font)
        let lineHeight = (ascent + descent) * 1.1
        let blockHeight = lineHeight * CGFloat(caption.lines.count - 1) + ascent + descent
        var baseline = (top + bottom) / 2 + blockHeight / 2 - ascent
        context.textMatrix = .identity
        for line in caption.lines {
            context.textPosition = CGPoint(x: (width - lineWidth(line)) / 2, y: baseline)
            CTLineDraw(line, context)
            baseline -= lineHeight
        }
    }

    func drawDevice(_ image: CGImage, in context: CGContext, screen: CGRect, layout: Layout) {
        let bezel = layout.bezel * screen.width
        let radius = layout.corner * screen.width
        let outer = screen.insetBy(dx: -bezel, dy: -bezel)
        let outerPath = CGPath(roundedRect: outer, cornerWidth: radius + bezel, cornerHeight: radius + bezel, transform: nil)

        context.saveGState()
        context.setShadow(offset: CGSize(width: 0, height: -outer.width * 0.02), blur: outer.width * 0.06,
                          color: palette.shadow)
        context.setFillColor(palette.bezel)
        context.addPath(outerPath)
        context.fillPath()
        context.restoreGState()

        context.saveGState()
        context.setStrokeColor(palette.rim)
        context.setLineWidth(max(2, outer.width * 0.003))
        context.addPath(outerPath)
        context.strokePath()
        context.restoreGState()

        context.saveGState()
        context.addPath(CGPath(roundedRect: screen, cornerWidth: radius, cornerHeight: radius, transform: nil))
        context.clip()
        context.draw(image, in: screen)
        context.restoreGState()

        if layout.island {
            let islandWidth = screen.width * 0.313
            let islandHeight = screen.height * 0.0427
            let island = CGRect(
                x: screen.midX - islandWidth / 2, y: screen.maxY - screen.height * 0.0126 - islandHeight,
                width: islandWidth, height: islandHeight
            )
            context.setFillColor(color(0x000000))
            context.addPath(CGPath(roundedRect: island, cornerWidth: islandHeight / 2, cornerHeight: islandHeight / 2,
                                   transform: nil))
            context.fillPath()
        }
    }

    // MARK: - Files

    func writePNG(_ image: CGImage, to url: URL) {
        do {
            try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        } catch {
            fail("cannot make \(url.deletingLastPathComponent().path): \(error)")
        }
        guard let destination = CGImageDestinationCreateWithURL(url as CFURL, UTType.png.identifier as CFString, 1, nil)
        else { fail("cannot write \(url.path)") }
        CGImageDestinationAddImage(destination, image, nil)
        guard CGImageDestinationFinalize(destination) else { fail("cannot write \(url.path)") }

        guard let source = CGImageSourceCreateWithURL(url as CFURL, nil),
              let properties = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [String: Any]
        else { fail("cannot read back \(url.path)") }
        if (properties[kCGImagePropertyHasAlpha as String] as? Bool) == true {
            fail("\(url.path) has an alpha channel")
        }
    }

    func writeSheet(_ images: [CGImage], to url: URL) {
        guard let first = images.first else { return }
        let scale = 400 / CGFloat(first.width)
        let thumb = CGSize(width: CGFloat(first.width) * scale, height: CGFloat(first.height) * scale)
        let gap: CGFloat = 24
        let width = Int(CGFloat(images.count) * (thumb.width + gap) + gap)
        let height = Int(thumb.height + 2 * gap)
        let context = makeContext(width: width, height: height)
        context.setFillColor(color(0x2A2A2A))
        context.fill(CGRect(x: 0, y: 0, width: width, height: height))
        for (index, image) in images.enumerated() {
            let frame = CGRect(x: gap + CGFloat(index) * (thumb.width + gap), y: gap, width: thumb.width, height: thumb.height)
            context.draw(image, in: frame)
        }
        guard let sheet = context.makeImage() else { fail("cannot draw \(url.lastPathComponent)") }
        writePNG(sheet, to: url)
    }
}

// MARK: - Main

let arguments = CommandLine.arguments
guard arguments.count == 6, ["dark", "light"].contains(arguments[5]) else {
    fail("usage: compose <shots dir> <captions.json> <metadata dir> <out dir> <dark|light>")
}

let captionsURL = URL(fileURLWithPath: arguments[2])
guard let captionsData = try? Data(contentsOf: captionsURL),
      let captionsObject = (try? JSONSerialization.jsonObject(with: captionsData)) as? [String: Any]
else { fail("cannot read the captions in \(captionsURL.path)") }
var captionTable: [String: [String: String]] = [:]
for (language, value) in captionsObject where !language.hasPrefix("_") {
    guard let texts = value as? [String: String] else { fail("captions for \(language) are not text") }
    captionTable[language] = texts
}

let metadataURL = URL(fileURLWithPath: arguments[3], isDirectory: true)
let localeFolders = ((try? FileManager.default.contentsOfDirectory(at: metadataURL, includingPropertiesForKeys: nil)) ?? [])
    .filter { FileManager.default.fileExists(atPath: $0.appendingPathComponent("name.txt").path) }
    .map { $0.lastPathComponent }
    .sorted()
guard !localeFolders.isEmpty else { fail("no store locales in \(metadataURL.path)") }

Composer(
    shotsDirectory: URL(fileURLWithPath: arguments[1], isDirectory: true),
    captions: captionTable,
    locales: localeFolders,
    outputDirectory: URL(fileURLWithPath: arguments[4], isDirectory: true),
    look: arguments[5],
    palette: Palette.of(dark: arguments[5] == "dark")
).run()
