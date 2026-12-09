package com.amine.app

import android.app.Application
import com.amine.app.di.AppContainer

class AmineApp : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
