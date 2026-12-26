package com.ghostlocation

import android.app.Application
import androidx.appcompat.app.AppCompatDelegate

/**
 * 全局 Application 类
 * 初始化 NativeInjector 和全局状态
 */
class GhostApp : Application() {

    override fun onCreate() {
        super.onCreate()
        // 应用外观设置（深色 / 浅色 / 跟随系统），默认跟随系统
        val mode = getSharedPreferences("appearance", MODE_PRIVATE)
            .getString("appearance", "system")
        AppCompatDelegate.setDefaultNightMode(
            when (mode) {
                "light" -> AppCompatDelegate.MODE_NIGHT_NO
                "system" -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
                else -> AppCompatDelegate.MODE_NIGHT_YES
            }
        )
        instance = this
        NativeInjector.init(this)
        // 闹钟已委托系统时钟 App（由系统自行持久化与响铃），本应用不再自建排程
    }

    companion object {
        lateinit var instance: GhostApp
            private set
    }
}
