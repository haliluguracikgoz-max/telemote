import Foundation

/// The apps on the Demo TV home screen, in grid order: two rows of four.
public enum DemoApp: String, CaseIterable, Hashable, Sendable {
    case liveTV = "livetv"
    case movies
    case series
    case sports
    case music
    case kids
    case photos
    case search

    /// What an app shows once it is open.
    public enum Content: Hashable, Sendable {
        /// The tuner, on the current channel.
        case liveTV
        /// A video playing.
        case video
        /// A song playing.
        case music
        /// A photo slideshow, one photo every `DemoPlayback.slideLength` seconds.
        case slideshow
        /// A search field with results, typed from the phone.
        case search
    }

    public var content: Content {
        switch self {
        case .liveTV: .liveTV
        case .movies, .series, .sports, .kids: .video
        case .music: .music
        case .photos: .slideshow
        case .search: .search
        }
    }

    /// The program that plays when the app opens: its length and where it starts, in seconds.
    var program: DemoProgram? {
        switch self {
        case .movies: DemoProgram(duration: 6_720, start: 1_450)
        case .series: DemoProgram(duration: 2_640, start: 330)
        case .sports: DemoProgram(duration: 6_300, start: 2_712)
        case .kids: DemoProgram(duration: 1_320, start: 95)
        case .music: DemoProgram(duration: 228, start: 42)
        case .photos: DemoProgram(duration: DemoPlayback.slideLength * 12, start: 0)
        case .liveTV, .search: nil
        }
    }
}

/// A program's length and start position, in seconds.
struct DemoProgram: Hashable, Sendable {
    var duration: Double
    var start: Double
}

/// The Demo TV's inputs. HDMI ports have nothing connected, so they show "no signal".
public enum DemoInput: String, CaseIterable, Hashable, Sendable {
    case tv
    case hdmi1
    case hdmi2
    case hdmi3

    /// The HDMI port number, or nil for the tuner.
    public var hdmiPort: Int? {
        switch self {
        case .tv: nil
        case .hdmi1: 1
        case .hdmi2: 2
        case .hdmi3: 3
        }
    }

    /// The input the Input key switches to next.
    var next: DemoInput {
        switch self {
        case .tv: .hdmi1
        case .hdmi1: .hdmi2
        case .hdmi2: .hdmi3
        case .hdmi3: .tv
        }
    }
}

/// What a channel broadcasts. Each demo channel is named after its genre.
public enum DemoGenre: String, CaseIterable, Hashable, Sendable {
    case news
    case nature
    case movies
    case sports
    case kids
    case music
    case documentary
    case cooking
    case travel
    case comedy
    case weather
    case science
}

/// A channel of the demo tuner.
public struct DemoChannel: Identifiable, Hashable, Sendable {
    public let id: String
    /// 1 to 12.
    public let number: Int
    public let genre: DemoGenre

    /// The twelve channels, numbered 1 to 12, one per genre.
    public static let lineup: [DemoChannel] = DemoGenre.allCases.enumerated().map { index, genre in
        DemoChannel(id: "channel-\(index + 1)", number: index + 1, genre: genre)
    }
}

/// Names in the user's language, provided by the app: this package holds no user-facing text.
/// A missing name falls back to the identifier.
public struct DemoTVNames: Hashable, Sendable {
    public var apps: [DemoApp: String]
    /// Channel names, by genre.
    public var genres: [DemoGenre: String]
    /// Input names: "Live TV" for the tuner, "HDMI 1" and so on.
    public var inputs: [DemoInput: String]

    public init(apps: [DemoApp: String] = [:], genres: [DemoGenre: String] = [:], inputs: [DemoInput: String] = [:]) {
        self.apps = apps
        self.genres = genres
        self.inputs = inputs
    }

    public func name(of app: DemoApp) -> String {
        apps[app] ?? app.rawValue
    }

    public func name(of genre: DemoGenre) -> String {
        genres[genre] ?? genre.rawValue
    }

    public func name(of input: DemoInput) -> String {
        inputs[input] ?? input.rawValue
    }
}
