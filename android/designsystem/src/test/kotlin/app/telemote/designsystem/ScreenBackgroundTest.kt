package app.telemote.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import app.telemote.designsystem.generated.Tokens
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScreenBackgroundTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun theScreenGetsTheBackgroundColorBehindItsContent() {
        compose.setContent {
            TelemoteTheme(darkTheme = false, haptics = NoHaptics) {
                Box(Modifier.testTag("screen").size(40.dp).screenBackground()) {
                    Box(Modifier.size(10.dp).background(Color.Red))
                }
            }
        }
        assertEquals(background(isDark = false), pixel(30, 30))
        assertEquals(Color.Red.toArgb(), pixel(2, 2))
    }

    @Test
    fun itFollowsTheTheme() {
        var isDark by mutableStateOf(false)
        compose.setContent {
            TelemoteTheme(darkTheme = isDark, haptics = NoHaptics) {
                Box(Modifier.testTag("screen").size(40.dp).screenBackground())
            }
        }
        assertEquals(background(isDark = false), pixel(20, 20))

        isDark = true
        compose.waitForIdle()
        assertEquals(background(isDark = true), pixel(20, 20))
    }

    private fun background(isDark: Boolean): Int = Tokens.Color.background.color(isDark).toArgb()

    private fun pixel(x: Int, y: Int): Int =
        compose.onNodeWithTag("screen").captureToImage().toPixelMap()[x, y].toArgb()
}
