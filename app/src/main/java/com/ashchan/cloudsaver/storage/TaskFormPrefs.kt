package com.ashchan.cloudsaver.storage

import android.content.Context
import com.ashchan.cloudsaver.data.db.TaskEntity
import com.ashchan.cloudsaver.core.model.DriveType

/**
 * 新建任务页的「上次选择」记忆（跨启动生效）。
 *
 * 存的只有三块不随剧变化的偏好，剧名 / 链接 / TMDB 绑定这些每次都不同，不记：
 * 1. 保存位置：网盘类型 + 目标目录 fid + 展示名
 * 2. 季度：平铺 / 输入季数（N）/ 多季
 * 3. 命名规则：默认 / 通用命名 + 是否给文件夹名带 tmdb id
 *
 * 为什么要独立一份 SharedPreferences：不往 Room 加表加字段，避免一次数据库迁移；
 * 和 [RenameToolPrefs] 同一套思路，将来不要这个功能直接删文件即可。
 */
class TaskFormPrefs(context: Context) {

    private val sp = context.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    /** 上次选的网盘；没记过返回 null（走「选择网盘 / 目录」占位） */
    var driveName: String?
        get() = sp.getString(KEY_DRIVE, null)?.takeIf { it.isNotBlank() }
        set(value) = sp.edit().putString(KEY_DRIVE, value).apply()

    /** 上次选的目标目录 fid，"0" = 网盘根目录 */
    var saveFid: String
        get() = sp.getString(KEY_FID, "0") ?: "0"
        set(value) = sp.edit().putString(KEY_FID, value).apply()

    /** 目标目录展示名（如「追剧/2026」） */
    var savePathLabel: String
        get() = sp.getString(KEY_LABEL, DEFAULT_LABEL) ?: DEFAULT_LABEL
        set(value) = sp.edit().putString(KEY_LABEL, value).apply()

    /** 上次的季度口径，取值同 [TaskEntity.SEASON_FLAT] / SEASON_MULTI / 1..99 */
    var seasonNo: Int
        get() = sp.getInt(KEY_SEASON, TaskEntity.SEASON_FLAT)
        set(value) = sp.edit().putInt(KEY_SEASON, value).apply()

    /** 上次的命名规则 key；空串 = 默认（原名原目录） */
    var ruleKey: String
        get() = sp.getString(KEY_RULE, "") ?: ""
        set(value) = sp.edit().putString(KEY_RULE, value).apply()

    /**
     * 上次是否勾了「tmdb id」。
     * 这里只是「想不想带」，能不能带由界面判断（必须已绑定 TMDB）——
     * 新任务刚进来还没绑，按钮是灰的，绑上之后才按这个值自动点亮。
     */
    var folderWithTmdbId: Boolean
        get() = sp.getBoolean(KEY_TMDB_FOLDER, false)
        set(value) = sp.edit().putBoolean(KEY_TMDB_FOLDER, value).apply()

    /** 有没有记过保存位置：决定进页面时是显示目录名还是「选择网盘 / 目录」占位 */
    val hasSaveLocation: Boolean get() = driveName != null

    /** 保存一次新建任务时的三块选择（编辑已有任务不走这里，避免改旧任务把默认带歪） */
    fun remember(
        drive: DriveType?,
        saveFid: String,
        savePathLabel: String,
        seasonNo: Int,
        ruleKey: String,
        folderWithTmdbId: Boolean,
    ) {
        sp.edit()
            .putString(KEY_DRIVE, drive?.name ?: this.driveName)
            .putString(KEY_FID, saveFid)
            .putString(KEY_LABEL, savePathLabel)
            .putInt(KEY_SEASON, seasonNo)
            .putString(KEY_RULE, ruleKey)
            .putBoolean(KEY_TMDB_FOLDER, folderWithTmdbId)
            .apply()
    }

    fun clear() = sp.edit().clear().apply()

    private companion object {
        const val NAME = "task_form_prefs"
        const val KEY_DRIVE = "drive"
        const val KEY_FID = "save_fid"
        const val KEY_LABEL = "save_path_label"
        const val KEY_SEASON = "season_no"
        const val KEY_RULE = "rule_key"
        const val KEY_TMDB_FOLDER = "folder_with_tmdb_id"
        const val DEFAULT_LABEL = "网盘根目录"
    }
}