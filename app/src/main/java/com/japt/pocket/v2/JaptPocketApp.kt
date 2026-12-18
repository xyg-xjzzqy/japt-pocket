package com.japt.pocket.v2

import android.app.Application
import com.japt.pocket.v2.data.auth.TokenStore
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

@HiltAndroidApp
class JaptPocketApp : Application() {

    @Inject
    lateinit var tokenStore: TokenStore

    override fun onCreate() {
        super.onCreate()
        tokenStore.prewarmAsync()
    }
}
