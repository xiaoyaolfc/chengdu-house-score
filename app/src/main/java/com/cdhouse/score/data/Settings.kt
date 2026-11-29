package com.cdhouse.score.data

import android.content.Context

/**
 * App 设置（SharedPreferences）
 */
object Settings {
    private const val PREF = "cdhouse_prefs"
    private const val K_AMAP = "amap_key"

    private fun sp(ctx: Context) =
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    /** 高德 Web服务 Key（用户自己填） */
    fun amapKey(ctx: Context): String =
        sp(ctx).getString(K_AMAP, "").orEmpty().trim()

    fun setAmapKey(ctx: Context, key: String) {
        sp(ctx).edit().putString(K_AMAP, key.trim()).apply()
    }

    fun hasAmapKey(ctx: Context): Boolean = amapKey(ctx).isNotEmpty()
}
