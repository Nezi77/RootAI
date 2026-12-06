package com.rootai

import android.app.Application

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Store.init(this)   // единственная работа при старте; никаких фоновых сервисов
    }
}
