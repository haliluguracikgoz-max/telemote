// Ported from ios/App/Features/DemoTV/DemoTVCatalog+Display.swift: names, icons and colors for the
// Demo TV's apps, channels, inputs and picture modes. The colors paint the virtual TV's picture (an
// illustration), not the app's own interface.
package app.telemote.features.remote.demo

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.AcUnit
import androidx.compose.material.icons.rounded.Apartment
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Eco
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.FilterDrama
import androidx.compose.material.icons.rounded.Flight
import androidx.compose.material.icons.rounded.Landscape
import androidx.compose.material.icons.rounded.LocalFlorist
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Newspaper
import androidx.compose.material.icons.rounded.NightsStay
import androidx.compose.material.icons.rounded.Park
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Restaurant
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SportsSoccer
import androidx.compose.material.icons.rounded.TheaterComedy
import androidx.compose.material.icons.rounded.Toys
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material.icons.rounded.WaterDrop
import androidx.compose.material.icons.rounded.Waves
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material.icons.rounded.WbTwilight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import app.telemote.protocols.demotv.DemoApp
import app.telemote.protocols.demotv.DemoGenre
import app.telemote.protocols.demotv.DemoInput
import app.telemote.protocols.demotv.DemoPictureMode
import app.telemote.protocols.demotv.DemoPlayback
import app.telemote.protocols.demotv.DemoTvNames
import kotlin.time.ComparableTimeMark
import app.telemote.l10n.R as L10n

/** The Demo TV's app, channel and input names in the user's language. */
@Composable
internal fun localizedDemoNames(): DemoTvNames = DemoTvNames(
    apps = DemoApp.entries.associateWith { stringResource(it.title) },
    genres = DemoGenre.entries.associateWith { stringResource(it.title) },
    inputs = DemoInput.entries.associateWith { input ->
        val port = input.hdmiPort
        if (port == null) stringResource(L10n.string.demo_input_live_tv) else stringResource(L10n.string.demo_input_hdmi, port)
    },
)

/** Two related colors for a gradient on the virtual TV. [hue] and [saturation] go from 0 to 1. */
@Immutable
internal data class DemoPalette(val hue: Double, val saturation: Double = 0.7) {
    val light: Color get() = Color.hsv(degrees(hue), saturation.toFloat(), 0.9f)

    val dark: Color
        get() = Color.hsv(degrees((hue + 0.07) % 1), minOf(1.0, saturation + 0.2).toFloat(), 0.4f)

    /** From the top leading corner (light) to the bottom trailing one (dark). */
    val gradient: Brush get() = Brush.linearGradient(listOf(light, dark))

    private fun degrees(fraction: Double): Float = (fraction * 360).toFloat().coerceIn(0f, 359.99f)
}

@get:StringRes
internal val DemoApp.title: Int
    get() = when (this) {
        DemoApp.LiveTv -> L10n.string.demo_app_live_tv
        DemoApp.Movies -> L10n.string.demo_app_movies
        DemoApp.Series -> L10n.string.demo_app_series
        DemoApp.Sports -> L10n.string.demo_app_sports
        DemoApp.Music -> L10n.string.demo_app_music
        DemoApp.Kids -> L10n.string.demo_app_kids
        DemoApp.Photos -> L10n.string.demo_app_photos
        DemoApp.Search -> L10n.string.demo_app_search
    }

internal val DemoApp.icon: ImageVector
    get() = when (this) {
        DemoApp.LiveTv -> Icons.Rounded.Tv
        DemoApp.Movies -> Icons.Rounded.Movie
        DemoApp.Series -> Icons.Rounded.VideoLibrary
        DemoApp.Sports -> Icons.Rounded.SportsSoccer
        DemoApp.Music -> Icons.Rounded.MusicNote
        DemoApp.Kids -> Icons.Rounded.Toys
        DemoApp.Photos -> Icons.Rounded.PhotoLibrary
        DemoApp.Search -> Icons.Rounded.Search
    }

internal val DemoApp.palette: DemoPalette
    get() = when (this) {
        DemoApp.LiveTv -> DemoPalette(hue = 0.58)
        DemoApp.Movies -> DemoPalette(hue = 0.98)
        DemoApp.Series -> DemoPalette(hue = 0.76)
        DemoApp.Sports -> DemoPalette(hue = 0.36)
        DemoApp.Music -> DemoPalette(hue = 0.88)
        DemoApp.Kids -> DemoPalette(hue = 0.11)
        DemoApp.Photos -> DemoPalette(hue = 0.5)
        DemoApp.Search -> DemoPalette(hue = 0.62, saturation = 0.2)
    }

@get:StringRes
internal val DemoGenre.title: Int
    get() = when (this) {
        DemoGenre.News -> L10n.string.demo_genre_news
        DemoGenre.Nature -> L10n.string.demo_genre_nature
        DemoGenre.Movies -> L10n.string.demo_genre_movies
        DemoGenre.Sports -> L10n.string.demo_genre_sports
        DemoGenre.Kids -> L10n.string.demo_genre_kids
        DemoGenre.Music -> L10n.string.demo_genre_music
        DemoGenre.Documentary -> L10n.string.demo_genre_documentary
        DemoGenre.Cooking -> L10n.string.demo_genre_cooking
        DemoGenre.Travel -> L10n.string.demo_genre_travel
        DemoGenre.Comedy -> L10n.string.demo_genre_comedy
        DemoGenre.Weather -> L10n.string.demo_genre_weather
        DemoGenre.Science -> L10n.string.demo_genre_science
    }

internal val DemoGenre.icon: ImageVector
    get() = when (this) {
        DemoGenre.News -> Icons.Rounded.Newspaper
        DemoGenre.Nature -> Icons.Rounded.Eco
        DemoGenre.Movies -> Icons.Rounded.Movie
        DemoGenre.Sports -> Icons.Rounded.SportsSoccer
        DemoGenre.Kids -> Icons.Rounded.Toys
        DemoGenre.Music -> Icons.Rounded.Mic
        DemoGenre.Documentary -> Icons.AutoMirrored.Rounded.MenuBook
        DemoGenre.Cooking -> Icons.Rounded.Restaurant
        DemoGenre.Travel -> Icons.Rounded.Flight
        DemoGenre.Comedy -> Icons.Rounded.TheaterComedy
        DemoGenre.Weather -> Icons.Rounded.WbSunny
        DemoGenre.Science -> Icons.Rounded.Science
    }

/** Each channel's genre gets its own hue, around the color wheel. */
internal val DemoGenre.palette: DemoPalette
    get() = DemoPalette(hue = (ordinal * 0.083 + 0.55) % 1, saturation = 0.65)

@get:StringRes
internal val DemoPictureMode.title: Int
    get() = when (this) {
        DemoPictureMode.Standard -> L10n.string.demo_picture_mode_standard
        DemoPictureMode.Vivid -> L10n.string.demo_picture_mode_vivid
        DemoPictureMode.Cinema -> L10n.string.demo_picture_mode_cinema
    }

/** The landscapes of the photo slideshow, one per photo, in order. */
internal val DEMO_PHOTO_ICONS: List<ImageVector> = listOf(
    Icons.Rounded.Landscape, Icons.Rounded.WbTwilight, Icons.Rounded.Eco, Icons.Rounded.WaterDrop,
    Icons.Rounded.AcUnit, Icons.Rounded.Apartment, Icons.Rounded.Park, Icons.Rounded.Waves,
    Icons.Rounded.LocalFlorist, Icons.Rounded.NightsStay, Icons.Rounded.FilterDrama, Icons.Rounded.AutoAwesome,
)

/** The playback state in words and an icon: playing, paused, or the speed of a seek. */
internal class PlaybackStatus(val text: String, val icon: ImageVector)

@Composable
internal fun DemoPlayback.status(at: ComparableTimeMark): PlaybackStatus = when {
    isPaused || position(at) >= duration ->
        PlaybackStatus(stringResource(L10n.string.demo_playback_paused), Icons.Rounded.Pause)
    rate > 1 -> PlaybackStatus(stringResource(L10n.string.demo_playback_fast_forward, rate.toInt()), Icons.Rounded.FastForward)
    rate < 0 -> PlaybackStatus(stringResource(L10n.string.demo_playback_rewind, (-rate).toInt()), Icons.Rounded.FastRewind)
    else -> PlaybackStatus(stringResource(L10n.string.demo_playback_playing), Icons.Rounded.PlayArrow)
}

/**
 * [seconds] as elapsed or total time on the TV's playback bar: "1:05:09" for programs of an hour or
 * more, "4:02" otherwise, with the digits of [locale].
 */
internal fun DemoPlayback.formatTime(seconds: Double, locale: java.util.Locale): String {
    val total = seconds.coerceAtLeast(0.0).toLong()
    val hours = total / 3_600
    val minutes = (total % 3_600) / 60
    val rest = total % 60
    val digits = java.text.NumberFormat.getIntegerInstance(locale).apply { isGroupingUsed = false }
    val twoDigits = java.text.DecimalFormat("00", java.text.DecimalFormatSymbols.getInstance(locale))
    return if (duration >= 3_600) {
        "${digits.format(hours)}:${twoDigits.format(minutes)}:${twoDigits.format(rest)}"
    } else {
        "${digits.format(hours * 60 + minutes)}:${twoDigits.format(rest)}"
    }
}
