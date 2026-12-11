package io.github.flongo82.ogion

import android.app.Application

/** The app process: before any screen, service or receiver starts, the old names are moved. */
class OgionApp : Application() {
    override fun onCreate() {
        super.onCreate()
        OldNames.migrate(this)
    }
}
