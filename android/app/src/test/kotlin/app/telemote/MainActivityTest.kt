package app.telemote

import android.util.TypedValue
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MainActivityTest {
    @Test
    fun replacesTheSplashThemeWithTheAppTheme() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            assertEquals(Lifecycle.State.RESUMED, scenario.state)
            scenario.onActivity { activity ->
                val background = TypedValue()
                activity.theme.resolveAttribute(android.R.attr.windowBackground, background, true)
                // Theme.Telemote's plain color, not Theme.Telemote.Starting's splash drawable.
                assertEquals(activity.getColor(R.color.telemote_background), background.data)
            }
        }
    }
}
