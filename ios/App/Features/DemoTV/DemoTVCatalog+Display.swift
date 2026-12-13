import DemoTV
import SwiftUI

// Names, symbols and colors for the Demo TV's apps, channels, inputs and picture modes. The
// colors paint the virtual TV's picture (illustration), not the app's own interface.

extension DemoTVNames {
    /// The Demo TV's app, channel and input names in the user's language.
    static var localized: DemoTVNames {
        DemoTVNames(
            apps: Dictionary(uniqueKeysWithValues: DemoApp.allCases.map { ($0, String(localized: $0.title)) }),
            genres: Dictionary(uniqueKeysWithValues: DemoGenre.allCases.map { ($0, String(localized: $0.title)) }),
            inputs: Dictionary(uniqueKeysWithValues: DemoInput.allCases.map { ($0, String(localized: $0.title)) })
        )
    }
}

/// Two related colors for a gradient on the virtual TV.
struct DemoPalette: Hashable {
    let hue: Double
    var saturation = 0.7

    var light: Color {
        Color(hue: hue, saturation: saturation, brightness: 0.9)
    }

    var dark: Color {
        let shifted = (hue + 0.07).truncatingRemainder(dividingBy: 1)
        return Color(hue: shifted, saturation: min(1, saturation + 0.2), brightness: 0.4)
    }

    var gradient: LinearGradient {
        LinearGradient(colors: [light, dark], startPoint: .topLeading, endPoint: .bottomTrailing)
    }
}

extension DemoApp {
    var title: LocalizedStringResource {
        switch self {
        case .liveTV: L10n.Demo.App.liveTv
        case .movies: L10n.Demo.App.movies
        case .series: L10n.Demo.App.series
        case .sports: L10n.Demo.App.sports
        case .music: L10n.Demo.App.music
        case .kids: L10n.Demo.App.kids
        case .photos: L10n.Demo.App.photos
        case .search: L10n.Demo.App.search
        }
    }

    var systemImage: String {
        switch self {
        case .liveTV: "tv"
        case .movies: "film"
        case .series: "play.rectangle.on.rectangle"
        case .sports: "sportscourt"
        case .music: "music.note"
        case .kids: "teddybear"
        case .photos: "photo.on.rectangle"
        case .search: "magnifyingglass"
        }
    }

    var palette: DemoPalette {
        switch self {
        case .liveTV: DemoPalette(hue: 0.58)
        case .movies: DemoPalette(hue: 0.98)
        case .series: DemoPalette(hue: 0.76)
        case .sports: DemoPalette(hue: 0.36)
        case .music: DemoPalette(hue: 0.88)
        case .kids: DemoPalette(hue: 0.11)
        case .photos: DemoPalette(hue: 0.5)
        case .search: DemoPalette(hue: 0.62, saturation: 0.2)
        }
    }
}

extension DemoGenre {
    var title: LocalizedStringResource {
        switch self {
        case .news: L10n.Demo.Genre.news
        case .nature: L10n.Demo.Genre.nature
        case .movies: L10n.Demo.Genre.movies
        case .sports: L10n.Demo.Genre.sports
        case .kids: L10n.Demo.Genre.kids
        case .music: L10n.Demo.Genre.music
        case .documentary: L10n.Demo.Genre.documentary
        case .cooking: L10n.Demo.Genre.cooking
        case .travel: L10n.Demo.Genre.travel
        case .comedy: L10n.Demo.Genre.comedy
        case .weather: L10n.Demo.Genre.weather
        case .science: L10n.Demo.Genre.science
        }
    }

    var systemImage: String {
        switch self {
        case .news: "newspaper"
        case .nature: "leaf"
        case .movies: "film"
        case .sports: "sportscourt"
        case .kids: "teddybear"
        case .music: "music.mic"
        case .documentary: "books.vertical"
        case .cooking: "fork.knife"
        case .travel: "airplane"
        case .comedy: "theatermasks"
        case .weather: "cloud.sun"
        case .science: "atom"
        }
    }

    var palette: DemoPalette {
        let index = Double(DemoGenre.allCases.firstIndex(of: self) ?? 0)
        return DemoPalette(hue: (index * 0.083 + 0.55).truncatingRemainder(dividingBy: 1), saturation: 0.65)
    }
}

extension DemoInput {
    var title: LocalizedStringResource {
        switch self {
        case .tv: L10n.Demo.Input.liveTv
        case .hdmi1, .hdmi2, .hdmi3: L10n.Demo.Input.hdmi(hdmiPort ?? 1)
        }
    }
}

extension DemoPictureMode {
    var title: LocalizedStringResource {
        switch self {
        case .standard: L10n.Demo.PictureMode.standard
        case .vivid: L10n.Demo.PictureMode.vivid
        case .cinema: L10n.Demo.PictureMode.cinema
        }
    }
}

extension DemoPlayback {
    /// The playback state as words and a symbol: playing, paused, or the speed of a seek.
    func status(at date: Date) -> (title: LocalizedStringResource, systemImage: String) {
        if isPaused || position(at: date) >= duration {
            return (L10n.Demo.Playback.paused, "pause.fill")
        }
        if rate > 1 {
            return (L10n.Demo.Playback.fastForward(Int(rate)), "forward.fill")
        }
        if rate < 0 {
            return (L10n.Demo.Playback.rewind(Int(-rate)), "backward.fill")
        }
        return (L10n.Demo.Playback.playing, "play.fill")
    }

    /// Elapsed or total time, with hours only for programs of an hour or more.
    func timeStyle() -> Duration.TimeFormatStyle {
        .time(pattern: duration >= 3_600 ? .hourMinuteSecond : .minuteSecond)
    }
}
