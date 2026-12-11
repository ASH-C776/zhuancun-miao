package com.ashchan.cloudsaver.storage

import android.content.Context
import android.content.SharedPreferences

/**
 * 文件页的偏好：排序方式、排序方向。存在普通 SharedPreferences，不属于机密数据。
 *
 * 只记「用户上次怎么排的」，不记目录路径——每次进来还是从网盘根目录开始，
 * 避免用户以为自己还在某个目录里，实际路径早就变了。
 */
class RenameToolPrefs(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("cloudsaver_file_tool", Context.MODE_PRIVATE)

    /** 排序方式（见 [SortMode]） */
    var sortMode: SortMode
        get() = runCatching { SortMode.valueOf(prefs.getString(KEY_MODE, null) ?: "") }
            .getOrDefault(SortMode.NAME)
        set(value) = prefs.edit().putString(KEY_MODE, value.name).apply()

    /** true = 正序（小→大 / 旧→新），false = 倒序 */
    var ascending: Boolean
        get() = prefs.getBoolean(KEY_ASC, true)
        set(value) = prefs.edit().putBoolean(KEY_ASC, value).apply()

    enum class SortMode {
        /** 名称：数字 → 字母 → 中文 */
        NAME,

        /** 最近修改时间 */
        TIME,
    }

    companion object {
        private const val KEY_MODE = "sort_mode"
        private const val KEY_ASC = "sort_asc"
    }
}