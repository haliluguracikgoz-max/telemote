import Foundation
import RemoteCore

@testable import DemoTV

enum Fixtures {
    /// A fixed wall-clock time for playback positions.
    static let start = Date(timeIntervalSince1970: 1_800_000_000)

    /// Names as the app would pass them. Music has an accent to test accent-insensitive search;
    /// most genres are left out to test the fallback to the identifier.
    static let names = DemoTVNames(
        apps: [
            .liveTV: "Live TV",
            .movies: "Movies",
            .series: "Series",
            .sports: "Sports",
            .music: "Müzik",
            .kids: "Kids",
            .photos: "Photos",
            .search: "Search",
        ],
        genres: [.news: "News"],
        inputs: [.tv: "Live TV", .hdmi1: "HDMI 1", .hdmi2: "HDMI 2", .hdmi3: "HDMI 3"]
    )
}

extension DemoTVState {
    /// A Demo TV as it starts: on, at home.
    static func make() -> DemoTVState {
        DemoTVState(names: Fixtures.names)
    }

    /// Sends key taps, one after another.
    mutating func send(_ keys: RemoteKey..., at date: Date = Fixtures.start) throws {
        for key in keys {
            try perform(.key(key, .tap), at: date)
        }
    }

    /// The error a command throws on a copy of this state, or nil when it succeeds.
    func error(from command: Command) -> TVError? {
        var copy = self
        do {
            try copy.perform(command, at: Fixtures.start)
            return nil
        } catch {
            return error
        }
    }
}
