package com.ashchan.cloudsaver.sync

import android.content.Context

/**
 * 打开 App 时 TMDB 轻刷新的节流状态。
 *
 * 只记录「今天是否已经成功刷过」和「上次尝试时间」，不参与自动转存的开关：
 * 即使自动刷新关着，打开 App 仍可更新卡片上的 TMDB 最新集。
 */
class TmdbRefreshPrefs(context: Context) {

    private val sp = context.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    /** 最近一次全部/部分成功的日期（yyyy-MM-dd，设备本地时区） */
    var lastSuccessDate: String
        get() = sp.getString(KEY_SUCCESS_DATE, "").orEmpty()
        private set(value) = sp.edit().putString(KEY_SUCCESS_DATE, value).apply()

    /** 最近一次尝试时间：失败后短暂冷却，避免用户连续切前台反复打 TMDB */
    var lastAttemptAt: Long
        get() = sp.getLong(KEY_ATTEMPT_AT, 0L)
        private set(value) = sp.edit().putLong(KEY_ATTEMPT_AT, value).apply()

    /** 今天还没成功、且距上次尝试超过冷却时间，才允许再刷 */
    fun shouldRefresh(today: String, now: Long): Boolean {
        if (lastSuccessDate == today) return false
        return now - lastAttemptAt >= RETRY_COOLDOWN_MS
    }

    fun markSuccess(today: String, now: Long) {
        lastSuccessDate = today
        lastAttemptAt = now
    }

    fun markAttempt(now: Long) {
        lastAttemptAt = now
    }

    private companion object {
        const val NAME = "tmdb_refresh_prefs"
        const val KEY_SUCCESS_DATE = "last_success_date"
        const val KEY_ATTEMPT_AT = "last_attempt_at"

        /** 失败后 5 分钟内不再重试；成功则当天不再刷 */
        const val RETRY_COOLDOWN_MS = 5L * 60 * 1000
    }
}
