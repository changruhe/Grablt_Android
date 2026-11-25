package com.changruhe.grabit.data

import android.content.Context
import android.webkit.CookieManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

data class LoginPlatformConfig(
    val platform: Platform,
    val loginURL: String,
    val siteURL: String,
    val domain: String,
    val markers: List<String>,
    val brandColorHex: Long,
) {
    companion object {
        val all = listOf(
            LoginPlatformConfig(
                platform = Platform.XHS,
                loginURL = "https://www.xiaohongshu.com/login",
                siteURL = "https://www.xiaohongshu.com/",
                domain = "xiaohongshu.com",
                markers = listOf("web_session"),
                brandColorHex = 0xFFFF2442,
            ),
        )
    }
}

object LoginStore {
    private const val PREFS = "grabit_login"
    private var appContext: Context? = null
    var loggedIn by mutableStateOf<Set<Platform>>(emptySet())
        private set

    fun init(context: Context) {
        appContext = context.applicationContext
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        loggedIn = LoginPlatformConfig.all
            .filter { prefs.getString(it.platform.name, null) != null }
            .map { it.platform }
            .toSet()
    }

    fun cookies(platform: Platform): String? {
        val ctx = appContext ?: return null
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(platform.name, null)
    }

    fun save(platform: Platform, cookies: String) {
        val ctx = appContext ?: return
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(platform.name, cookies).apply()
        loggedIn = loggedIn + platform
        CookieManager.getInstance().flush()
    }

    fun logout(platform: Platform) {
        val ctx = appContext ?: return
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().remove(platform.name).apply()
        loggedIn = loggedIn - platform
        CookieManager.getInstance().removeAllCookies(null)
        CookieManager.getInstance().flush()
    }
}
