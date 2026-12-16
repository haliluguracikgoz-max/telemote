package app.telemote.protocols.demotv

/** The apps on the Demo TV home screen, in grid order: two rows of four. [id] is what a TV reports. */
enum class DemoApp(val id: String) {
    LiveTv("livetv"),
    Movies("movies"),
    Series("series"),
    Sports("sports"),
    Music("music"),
    Kids("kids"),
    Photos("photos"),
    Search("search"),
    ;

    /** What an app shows once it is open. */
    enum class Content {
        /** The tuner, on the current channel. */
        LiveTv,

        /** A video playing. */
        Video,

        /** A song playing. */
        Music,

        /** A photo slideshow, one photo every [DemoPlayback.SLIDE_LENGTH] seconds. */
        Slideshow,

        /** A search field with results, typed from the phone. */
        Search,
    }

    val content: Content
        get() = when (this) {
            LiveTv -> Content.LiveTv
            Movies, Series, Sports, Kids -> Content.Video
            Music -> Content.Music
            Photos -> Content.Slideshow
            Search -> Content.Search
        }

    /** The program that plays when the app opens: its length and where it starts, in seconds. */
    internal val program: DemoProgram?
        get() = when (this) {
            Movies -> DemoProgram(duration = 6_720.0, start = 1_450.0)
            Series -> DemoProgram(duration = 2_640.0, start = 330.0)
            Sports -> DemoProgram(duration = 6_300.0, start = 2_712.0)
            Kids -> DemoProgram(duration = 1_320.0, start = 95.0)
            Music -> DemoProgram(duration = 228.0, start = 42.0)
            Photos -> DemoProgram(duration = DemoPlayback.SLIDE_LENGTH * 12, start = 0.0)
            LiveTv, Search -> null
        }

    companion object {
        /** The app with this identifier, or null. */
        fun of(id: String): DemoApp? = entries.firstOrNull { it.id == id }
    }
}

/** A program's length and start position, in seconds. */
internal data class DemoProgram(val duration: Double, val start: Double)

/** The Demo TV's inputs. HDMI ports have nothing connected, so they show "no signal". */
enum class DemoInput(val id: String) {
    Tv("tv"),
    Hdmi1("hdmi1"),
    Hdmi2("hdmi2"),
    Hdmi3("hdmi3"),
    ;

    /** The HDMI port number, or null for the tuner. */
    val hdmiPort: Int?
        get() = when (this) {
            Tv -> null
            Hdmi1 -> 1
            Hdmi2 -> 2
            Hdmi3 -> 3
        }

    /** The input the Input key switches to next. */
    internal val next: DemoInput
        get() = when (this) {
            Tv -> Hdmi1
            Hdmi1 -> Hdmi2
            Hdmi2 -> Hdmi3
            Hdmi3 -> Tv
        }

    companion object {
        /** The input with this identifier, or null. */
        fun of(id: String): DemoInput? = entries.firstOrNull { it.id == id }
    }
}

/** What a channel broadcasts. Each demo channel is named after its genre. */
enum class DemoGenre(val id: String) {
    News("news"),
    Nature("nature"),
    Movies("movies"),
    Sports("sports"),
    Kids("kids"),
    Music("music"),
    Documentary("documentary"),
    Cooking("cooking"),
    Travel("travel"),
    Comedy("comedy"),
    Weather("weather"),
    Science("science"),
}

/** A channel of the demo tuner. [number] is 1 to 12. */
data class DemoChannel(val id: String, val number: Int, val genre: DemoGenre) {
    companion object {
        /** The twelve channels, numbered 1 to 12, one per genre. */
        val lineup: List<DemoChannel> =
            DemoGenre.entries.mapIndexed { index, genre -> DemoChannel("channel-${index + 1}", index + 1, genre) }
    }
}

/**
 * Names in the user's language, provided by the app: this module holds no user-facing text. A
 * missing name falls back to the identifier.
 */
data class DemoTvNames(
    val apps: Map<DemoApp, String> = emptyMap(),
    /** Channel names, by genre. */
    val genres: Map<DemoGenre, String> = emptyMap(),
    /** Input names: "Live TV" for the tuner, "HDMI 1" and so on. */
    val inputs: Map<DemoInput, String> = emptyMap(),
) {
    fun name(app: DemoApp): String = apps[app] ?: app.id

    fun name(genre: DemoGenre): String = genres[genre] ?: genre.id

    fun name(input: DemoInput): String = inputs[input] ?: input.id
}
