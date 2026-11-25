package com.changruhe.grabit.data

import android.content.Context

/** 小红书登录 Cookie 存储（用于下载时携带登录态获取无水印原图） */
object LoginStore {
    private const val PREFS = "grabit_login"

    fun cookies(context: Context): String? {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(Platform.XHS.name, null)
    }

    fun save(context: Context, cookies: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(Platform.XHS.name, cookies).apply()
    }

    fun logout(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().remove(Platform.XHS.name).apply()
    }
}
