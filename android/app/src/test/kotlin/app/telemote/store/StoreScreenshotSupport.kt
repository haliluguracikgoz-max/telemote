package app.telemote.store

import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/**
 * A device size Google Play shows screenshots of: portrait, exactly 9:16, at least 1080 pixels wide
 * (the phone size makes the app eligible for promotion), at most 2.3 times as long as wide.
 */
enum class StoreDevice(val folder: String, private val widthDp: Int, private val heightDp: Int, private val density: String) {
    /** 1080 x 1920. */
    Phone("phone", 432, 768, "400dpi"),

    /** 1206 x 2144. */
    Tablet7("tablet-7", 603, 1072, "xhdpi"),

    /** 1602 x 2848. */
    Tablet10("tablet-10", 801, 1424, "xhdpi"),
    ;

    /** Robolectric qualifiers for [locale] on this device, in the dark look (the store look, as on iOS). */
    fun qualifiers(locale: StoreLocale): String =
        "${locale.qualifier}-w${widthDp}dp-h${heightDp}dp-port-night-$density"
}

/**
 * An app language in the store screenshots, with the names owners give the TVs of three rooms in it
 * (test data, as a TV reports the name it was given; the iOS screenshots' `StubTV.lineup`).
 */
enum class StoreLanguage(val livingRoomTv: String, val bedroomTv: String, val kitchenTv: String) {
    English("Living Room TV", "Bedroom TV", "Kitchen TV"),
    French("TV du salon", "TV de la chambre", "TV de la cuisine"),
    Spanish("TV de la sala", "TV del dormitorio", "TV de la cocina"),
    Turkish("Salon TV", "Yatak Odası TV", "Mutfak TV"),
    Arabic("تلفاز غرفة المعيشة", "تلفاز غرفة النوم", "تلفاز المطبخ"),
}

/**
 * A Google Play listing (`store/play/listings/<folder>`) and the app resources it is shown with. The
 * regional listings show the app in their language (the app has no regional texts), with the
 * region's locale for anything the system formats.
 */
enum class StoreLocale(val folder: String, val qualifier: String, val language: StoreLanguage) {
    EnglishUnitedStates("en-US", "en-rUS", StoreLanguage.English),
    EnglishAustralia("en-AU", "en-rAU", StoreLanguage.English),
    EnglishCanada("en-CA", "en-rCA", StoreLanguage.English),
    EnglishUnitedKingdom("en-GB", "en-rGB", StoreLanguage.English),
    French("fr-FR", "fr-rFR", StoreLanguage.French),
    FrenchCanada("fr-CA", "fr-rCA", StoreLanguage.French),
    Spanish("es-ES", "es-rES", StoreLanguage.Spanish),
    SpanishLatinAmerica("es-419", "b+es+419", StoreLanguage.Spanish),
    Turkish("tr-TR", "tr-rTR", StoreLanguage.Turkish),
    Arabic("ar", "ar", StoreLanguage.Arabic),
}

/** The store screens, named by their place in the listing (the iOS order, `StoreScreenshotUITests`). */
enum class StoreScreen(val fileName: String) {
    Remote("01_remote"),
    TvList("02_tv-list"),
    Pairing("03_pairing"),
    NumberPad("04_numberpad"),
    Source("05_source"),
    Welcome("06_welcome"),
    Troubleshooting("07_troubleshooting"),
}

/** Where the screenshots go and how they are written. */
object StoreScreenshotFiles {
    /** `store/play/screenshots`, from the app module (the tests' working directory). */
    val root: File = File(System.getProperty("user.dir"), "../../store/play/screenshots").canonicalFile

    /** `store/play/screenshots/<locale>/<device>/<NN>_<name>.png`. */
    fun file(locale: StoreLocale, device: StoreDevice, screen: StoreScreen): File =
        File(root, "${locale.folder}/${device.folder}/${screen.fileName}.png")

    /**
     * Rewrites [file] as a 24-bit PNG without alpha, which Google Play requires; the screens are
     * opaque, so nothing visible changes.
     */
    fun makeOpaque(file: File) {
        val captured = checkNotNull(ImageIO.read(file)) { "Not an image: ${file.name}" }
        val opaque = BufferedImage(captured.width, captured.height, BufferedImage.TYPE_INT_RGB)
        val graphics = opaque.createGraphics()
        try {
            graphics.drawImage(captured, 0, 0, null)
        } finally {
            graphics.dispose()
        }
        check(ImageIO.write(opaque, "png", file)) { "No PNG writer" }
    }
}
