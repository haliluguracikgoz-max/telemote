package app.telemote

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.telemote.designsystem.generated.Tokens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** App resources that must follow a source elsewhere: the design tokens and the legal notices. */
@RunWith(AndroidJUnit4::class)
class ResourcesTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    // The splash and window background (res/values*/colors.xml) is the token background, so the
    // first Compose frame does not flash a different color.
    @Test
    fun theWindowBackgroundIsTheTokenBackground() {
        assertEquals(Tokens.Color.background.light.toInt(), context.getColor(R.color.telemote_background))
    }

    @Test
    @Config(qualifiers = "night")
    fun theDarkWindowBackgroundIsTheDarkTokenBackground() {
        assertEquals(Tokens.Color.background.dark.toInt(), context.getColor(R.color.telemote_background))
    }

    // android/legal is an asset folder: the licenses screen in Settings opens this file.
    @Test
    fun theOpenSourceNoticesShipAsAnAsset() {
        val notices = context.assets.open("THIRD_PARTY_NOTICES.md").bufferedReader().use { it.readText() }
        assertTrue(notices.isNotBlank())
        assertTrue(notices.lineSequence().any { it.startsWith("## ") })
    }
}
