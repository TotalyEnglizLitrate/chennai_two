package app.chennaitwo.android

import android.app.Application
import android.os.Build
import app.chennaitwo.api.ChennaiOneClient
import app.chennaitwo.data.AuthRepository

/** Hand-wired dependencies; small enough not to need a DI framework. */
class ChennaiTwoApp : Application() {
    lateinit var client: ChennaiOneClient
        private set
    lateinit var auth: AuthRepository
        private set

    override fun onCreate() {
        super.onCreate()
        client = ChennaiOneClient(
            defaultHeaders = mapOf(
                "x-package" to "chennai-two-android",
                "x-client-version" to BuildConfigVersion,
                "x-device" to "android/${Build.MODEL}",
            ),
        )
        auth = AuthRepository(client, AndroidSessionStore(this))
    }

    private companion object {
        const val BuildConfigVersion = "0.1.0"
    }
}
