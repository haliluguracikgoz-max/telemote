package app.telemote.approot

import android.content.Context
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import app.telemote.backend.BackendClient
import app.telemote.backend.RemoteConfig
import app.telemote.backend.RemoteConfigSnapshot
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The app model's launch work, foreground hook and minimum-version gate. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class AppModelTest {
    @get:Rule
    val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val directory: File = Files.createTempDirectory("AppModelTest").toFile()
    private val cache = File(directory, "remote-config.json")
    private val models = mutableListOf<AppModel>()
    private val environments = mutableListOf<AppEnvironment>()
    private val servers = mutableListOf<StubBackend>()

    @After
    fun tearDown() {
        models.forEach { it.viewModelScope.cancel() }
        environments.forEach { it.scope.cancel() }
        servers.forEach(StubBackend::close)
        Dispatchers.resetMain()
        directory.deleteRecursively()
    }

    @Test
    fun startsWithTheConfigurationThisDeviceKept() = runTest(main(StandardTestDispatcher())) {
        keepConfiguration(minimumAppVersion = "9.0.0")
        val model = model(RemoteConfigStore(cache, io = StandardTestDispatcher(testScheduler)))

        val state = model.state.first { it.isReady }

        assertTrue(state.requiresUpdate)
    }

    @Test
    fun aDeviceWithoutAConfigurationStartsUngated() = runTest(main(StandardTestDispatcher())) {
        val model = model(RemoteConfigStore(cache, io = StandardTestDispatcher(testScheduler)))

        val state = model.state.first { it.isReady }

        assertFalse(state.requiresUpdate)
    }

    @Test
    fun checksTheMinimumVersionEachTimeTheAppComesToTheForeground() = runTest(main(StandardTestDispatcher())) {
        val server = server(StubBackend.config(minimumAppVersion = "0.1.0"))
        val store = RemoteConfigStore(file = null)
        val foreground = Channel<Boolean>(Channel.UNLIMITED)
        val model = model(store, server.client(), foreground.receiveAsFlow())

        foreground.send(true)
        store.current.first { it != null }
        assertFalse(model.state.value.requiresUpdate)

        server.config = StubBackend.config(minimumAppVersion = "9.0.0")
        foreground.send(false)
        foreground.send(true)
        model.state.first { it.requiresUpdate }

        assertEquals(2, server.requests.count { it.url.encodedPath == "/v1/config" })
    }

    @Test
    fun keepsTheLastAnswerWhenTheServerCannotBeReached() = runTest(main(StandardTestDispatcher())) {
        keepConfiguration(minimumAppVersion = "9.0.0")
        val model = model(RemoteConfigStore(cache, io = StandardTestDispatcher(testScheduler)))
        model.state.first { it.isReady }

        assertFalse(model.refreshRemoteConfig())

        assertTrue(model.state.value.requiresUpdate)
    }

    @Test
    fun theUpdateScreenCoversTheAppWhileThisBuildIsTooOld() {
        val main = main(UnconfinedTestDispatcher())
        keepConfiguration(minimumAppVersion = "9.0.0")
        val environment = testEnvironment(context, remoteConfig = RemoteConfigStore(cache, io = main))
            .also(environments::add)
        val model = AppModel(environment).also(models::add)
        assertTrue(model.state.value.requiresUpdate)

        compose.setContent { AppRoot(model, environment) }

        compose.onNodeWithTag("update.title").assertExists()
        compose.onNodeWithTag("update.open").assertExists()
    }

    private fun main(dispatcher: TestDispatcher): TestDispatcher = dispatcher.also(Dispatchers::setMain)

    private fun keepConfiguration(minimumAppVersion: String) {
        cache.writeText(RemoteConfigSnapshot(RemoteConfig(minimumAppVersion = minimumAppVersion), etag = null).toJson())
    }

    private fun server(config: String): StubBackend = StubBackend(config).also(servers::add)

    private fun model(
        remoteConfig: RemoteConfigStore,
        backend: BackendClient = offlineBackend(),
        foreground: Flow<Boolean> = emptyFlow(),
    ): AppModel {
        val platform = PlatformServices(demoName = { "Demo TV" }, foreground = { foreground })
        val environment = testEnvironment(context, backend, remoteConfig, platform = platform).also(environments::add)
        return AppModel(environment).also(models::add)
    }
}
