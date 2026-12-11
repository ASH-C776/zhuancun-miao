package com.ashchan.cloudsaver.sync

import android.content.Context

/**
 * 打开 App 时 TMDB 轻刷新的节流状态。
 *
 * 只记录「上次成功刷新时间」和「上次尝试时间」，不参与自动转存的开关：
 * 即使自动刷新关着，打开 App 仍可更新卡片上的 TMDB 最新集。
 */
class TmdbRefreshPrefs(context: Context) {

    private val sp = context.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    /** 最近一次全部/部分成功的时间（毫秒，0 = 从没成功过） */
    var lastSuccessAt: Long
        get() = sp.getLong(KEY_SUCCESS_AT, 0L)
        private set(value) = sp.edit().putLong(KEY_SUCCESS_AT, value).apply()

    /** 最近一次尝试时间：失败后短暂冷却，避免用户连续切前台反复打 TMDB */
    var lastAttemptAt: Long
        get() = sp.getLong(KEY_ATTEMPT_AT, 0L)
        private set(value) = sp.edit().putLong(KEY_ATTEMPT_AT, value).apply()

    /** 距上次成功已超过 30 分钟，且距上次尝试超过 5 分钟，才允许再刷 */
    fun shouldRefresh(now: Long): Boolean {
        if (lastSuccessAt > 0 && now - lastSuccessAt < REFRESH_INTERVAL_MS) return false
        return now - lastAttemptAt >= RETRY_COOLDOWN_MS
    }

    fun markSuccess(now: Long) {
        lastSuccessAt = now
        lastAttemptAt = now
    }

    fun markAttempt(now: Long) {
        lastAttemptAt = now
    }

    private companion object {
        const val NAME = "tmdb_refresh_prefs"
        const val KEY_SUCCESS_AT = "last_success_at"
        const val KEY_ATTEMPT_AT = "last_attempt_at"

        /** 成功刷新后 30 分钟内不再刷；失败后 5 分钟冷却后再试 */
        const val REFRESH_INTERVAL_MS = 30L * 60 * 1000
        const val RETRY_COOLDOWN_MS = 5L * 60 * 1000
    }
}
