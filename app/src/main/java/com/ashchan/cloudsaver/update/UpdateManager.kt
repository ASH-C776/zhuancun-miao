package com.ashchan.cloudsaver.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 自更新的状态机：启动后延迟检测 → 发现新版本 → 弹窗 → 下载 → 交给系统安装器。
 *
 * 全部失败静默（不弹报错、不影响正常功能），只有「下载失败」会切到重试态。
 */
class UpdateManager(private val context: Context) {

    private val prefs = UpdatePrefs(context)
    private val source: UpdateSource = DefaultUpdateSource(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private val _available = MutableStateFlow<UpdateInfo?>(null)
    /** 可更新的版本（null = 没有 / 已取消过） */
    val available: StateFlow<UpdateInfo?> = _available.asStateFlow()

    private val _prompt = MutableStateFlow(false)
    /** 是否该弹「发现新版本」弹窗（等主页面 + 未取消过） */
    val prompt: StateFlow<Boolean> = _prompt.asStateFlow()

    private val _progress = MutableStateFlow<Int?>(null)
    /** 下载进度 0..100；null = 不在下载 */
    val progress: StateFlow<Int?> = _progress.asStateFlow()

    private val _failed = MutableStateFlow(false)
    val failed: StateFlow<Boolean> = _failed.asStateFlow()

    private val _checking = MutableStateFlow(false)
    /** 是否正在请求 Release 列表 */
    val checking: StateFlow<Boolean> = _checking.asStateFlow()

    private val _manualPrompt = MutableStateFlow(false)
    /** 手动点「检查更新」触发的弹窗：允许在关于页直接弹，不等回到主页面 */
    val manualPrompt: StateFlow<Boolean> = _manualPrompt.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    /** 手动检查后的内联提示（已是最新版本 / 检查失败） */
    val message: StateFlow<String?> = _message.asStateFlow()

    /** 当前已装版本号（与 build.gradle 同一算法；debug 的 `-debug` 后缀由 PackageManager 给出，不影响比较） */
    fun currentVersionCode(): Int = runCatching {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode.toInt()
        else @Suppress("DEPRECATION") info.versionCode
    }.getOrDefault(0)

    fun currentVersionName(): String = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
    }.getOrDefault("")

    /**
     * 启动检测：延迟 5 秒避开首屏高峰；24 小时最多查一次。
     * 只在主页面弹（由 UI 判断当前 screen），别在看图/设置时打断。
     */
    fun autoCheck() {
        scope.launch {
            delay(UpdatePrefs.START_DELAY_MS)
            val now = System.currentTimeMillis()
            if (prefs.isThrottled(now)) return@launch
            val info = runCatching {
                source.check(currentVersionCode(), prefs.dismissedCode)
            }.getOrNull()
            prefs.lastCheckMs = now
            if (info == null) return@launch
            _available.value = info
            _prompt.value = true
            _manualPrompt.value = false
        }
    }

    /**
     * 手动检查（关于页「检查更新」用）：不受 24 小时节流，也不受 dismissedCode 过滤，
     * 有新版立即弹窗；无新版 / 网络异常给内联提示，失败静默不打断使用。
     */
    fun checkNow() {
        if (_checking.value) return
        scope.launch {
            _checking.value = true
            _message.value = null
            _manualPrompt.value = false
            val info = runCatching { source.check(currentVersionCode(), 0) }.getOrNull()
            _checking.value = false
            prefs.lastCheckMs = System.currentTimeMillis()
            if (info == null) {
                _available.value = null
                _prompt.value = false
                _message.value = "已是最新版本"
                return@launch
            }
            _available.value = info
            _prompt.value = true
            _manualPrompt.value = true
        }
    }

    fun dismiss() {
        _available.value?.let { prefs.dismissedCode = it.versionCode }
        _prompt.value = false
        _manualPrompt.value = false
        _failed.value = false
        _message.value = null
    }

    /** 下载并在完成后拉起系统安装器 */
    fun downloadAndInstall() {
        val info = _available.value ?: return
        if (_progress.value != null) return
        _failed.value = false
        _progress.value = 0
        scope.launch {
            val file = source.download(info) { percent -> _progress.value = percent }
            _progress.value = null
            if (file == null) {
                _failed.value = true
            } else {
                _prompt.value = false
                _manualPrompt.value = false
                install(file)
            }
        }
    }

    /** 下载失败后重试 */
    fun retry() {
        _failed.value = false
        downloadAndInstall()
    }

    /**
     * 拉起系统安装器。
     * targetSdk ≥ 30 必须走 FileProvider 的 `content://`，传 file:// 会 FileUriExposedException，
     * 用户看到的是「解析包错误」，很容易误判成 APK 损坏。
     */
    fun install(apk: File) {
        val uri: Uri = FileProvider.getUriForFile(
            context, "${context.packageName}.fileprovider", apk,
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    /** 系统是否允许本应用「安装未知来源应用」（Android 8+ 需要用户手动打开一次） */
    fun canInstallPackages(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }

    /** 打开「允许安装未知应用」的系统设置页 */
    fun openInstallPermissionSettings() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        runCatching {
            val intent = Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                data = Uri.parse("package:${context.packageName}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }
}
