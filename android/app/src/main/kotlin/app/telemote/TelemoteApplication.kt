package app.telemote

import android.app.Application
import android.content.Context
import app.telemote.approot.AppEnvironment

/**
 * The process: it holds the composition root, [environment], built on first use so that
 * `onCreate` stays short (cold start to the remote in under a second, spec §1).
 */
open class TelemoteApplication : Application() {
    val environment: AppEnvironment by lazy { makeEnvironment() }

    /** The services of this process: the live ones. The app's Robolectric tests use their own. */
    protected open fun makeEnvironment(): AppEnvironment = AppEnvironment.live(this)
}

/** The process's composition root, from any context of the app. */
val Context.appEnvironment: AppEnvironment
    get() = (applicationContext as TelemoteApplication).environment
