package com.changruhe.grabit.data

import android.content.Context
import android.webkit.CookieManager

/** 小红书登录 Cookie 存储 + 登录状态 */
object LoginStore {
    private const val PREFS = "grabit_login"

    fun cookies(context: Context): String? {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(Platform.XHS.name, null)
    }

    fun save(context: Context, cookies: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(Platform.XHS.name, cookies).apply()
        CookieManager.getInstance().flush()
    }

    fun logout(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().remove(Platform.XHS.name).apply()
        CookieManager.getInstance().removeAllCookies(null)
        CookieManager.getInstance().flush()
    }
}
