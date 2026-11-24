package com.changruhe.grabit.data

import org.json.JSONArray
import org.json.JSONObject

/** 宽松的 JSON 取值辅助：空串视为缺失 */
fun JSONObject.str(key: String): String? =
    (opt(key) as? String)?.takeIf { it.isNotEmpty() }

fun JSONObject.intOr(key: String, alt: String? = null): Int {
    optInt(key).let { if (it != 0) return it }
    if (alt != null) {
        optInt(alt).let { if (it != 0) return it }
    }
    str(key)?.toIntOrNull()?.let { return it }
    if (alt != null) str(alt)?.toIntOrNull()?.let { return it }
    return 0
}

fun JSONObject.objects(key: String): List<JSONObject> {
    val arr: JSONArray = optJSONArray(key) ?: return emptyList()
    return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
}

fun JSONObject.strings(key: String): List<String> {
    val arr: JSONArray = optJSONArray(key) ?: return emptyList()
    return (0 until arr.length()).mapNotNull { arr.opt(it) as? String }
}
