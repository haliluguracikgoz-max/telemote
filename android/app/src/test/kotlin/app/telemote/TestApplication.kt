package app.telemote

import app.telemote.approot.AppEnvironment
import app.telemote.approot.testEnvironment

/**
 * The application of the app's Robolectric tests (`robolectric.properties`): the composition root
 * of [testEnvironment], whose backend fails every call before any network, so that no test (an
 * activity started through the launcher, say) ever reaches the production server.
 */
class TestApplication : TelemoteApplication() {
    override fun makeEnvironment(): AppEnvironment = testEnvironment(this)
}
