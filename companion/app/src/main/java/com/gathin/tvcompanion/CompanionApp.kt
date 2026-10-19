package com.gathin.tvcompanion

import android.app.Application
import com.gathin.tvcompanion.tv.TvLink

/** Holds the one [TvLink] the screens and the service share. */
class CompanionApp : Application() {

    override fun onCreate() {
        super.onCreate()
        link = TvLink(this)
    }

    companion object {
        lateinit var link: TvLink
            private set
    }
}
