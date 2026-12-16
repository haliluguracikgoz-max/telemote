package app.telemote.features.auth

import android.content.Context
import android.text.TextUtils
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.viewModelFactory
import app.telemote.designsystem.RecordingHaptics
import app.telemote.designsystem.TelemoteTheme
import kotlin.reflect.KClass
import org.robolectric.RuntimeEnvironment

/** The application under Robolectric, with the test's locale. */
val testContext: Context get() = RuntimeEnvironment.getApplication()

/** A string resource in the test's locale. */
fun string(id: Int, vararg args: Any): String = testContext.getString(id, *args)

/**
 * Shows [content] in the app's theme with recorded haptics. Library modules do not mirror the
 * window by themselves under Robolectric, so the layout direction comes from the test's locale.
 */
fun ComposeContentTestRule.showScreen(haptics: RecordingHaptics, content: @Composable () -> Unit) {
    val locale = testContext.resources.configuration.locales[0]
    val direction = if (TextUtils.getLayoutDirectionFromLocale(locale) == View.LAYOUT_DIRECTION_RTL) {
        LayoutDirection.Rtl
    } else {
        LayoutDirection.Ltr
    }
    setContent {
        CompositionLocalProvider(LocalLayoutDirection provides direction) {
            TelemoteTheme(darkTheme = false, haptics = haptics) { content() }
        }
    }
    waitForIdle()
}

/** A view model kept in [this] store, as a screen's owner keeps it, so `store.clear()` ends its work. */
fun <T : ViewModel> ViewModelStore.make(type: KClass<T>, create: () -> T): T =
    ViewModelProvider.create(this, viewModelFactory { addInitializer(type) { create() } })[type]

/** The text in a text field. */
val SemanticsNodeInteraction.editableText: String
    get() = fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()
