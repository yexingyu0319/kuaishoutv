package com.yg.kstv

import android.app.Application
import com.yg.kstv.data.Config

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        // 配置来源优先级： /sdcard/Android/data/<pkg>/files/config.json  >  assets/config.json
        Config.load(this)
    }
}