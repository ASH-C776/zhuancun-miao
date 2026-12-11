package com.ashchan.cloudsaver.ui.tasks

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ashchan.cloudsaver.core.model.DriveFile
import com.ashchan.cloudsaver.core.model.DriveType
import com.ashchan.cloudsaver.core.model.NaturalOrder
import com.ashchan.cloudsaver.core.model.RenameRule
import com.ashchan.cloudsaver.core.tmdb.TmdbClient
import com.ashchan.cloudsaver.core.tmdb.TmdbSearchItem
import com.ashchan.cloudsaver.data.TaskCard
import com.ashchan.cloudsaver.data.SourceDraft
import com.ashchan.cloudsaver.data.SeasonCustomMerge
import com.ashchan.cloudsaver.data.TaskDraftParser
import com.ashchan.cloudsaver.data.TaskRepository
import com.ashchan.cloudsaver.data.Weekdays
import com.ashchan.cloudsaver.drive.DriveSession
import com.ashchan.cloudsaver.data.db.RunRecordEntity
import com.ashchan.cloudsaver.data.db.TaskEntity
import com.ashchan.cloudsaver.storage.CredentialStore
import com.ashchan.cloudsaver.storage.RuleStore
import com.ashchan.cloudsaver.storage.TmdbStore
import com.ashchan.cloudsaver.transfer.TaskRunner
import com.ashchan.cloudsaver.sync.TmdbRefreshPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 任务列表页的 ViewModel：任务 CRUD + 单条/全部执行编排。
 *
 * 执行语义（对齐原项目）：
 * - 单条：手动点「检测转存」
 * - 全部：串行遍历启用中的任务，绝不同时打同一网盘
 * - 自动：App 打开时跑一轮（每个 ViewModel 生命周期只跑一次，避免来回切页重复打网盘）
 */
class TasksViewModel(
    private val appContext: android.content.Context,
    private val repo: TaskRepository,
    private val runner: TaskRunner,
    private val credentials: CredentialStore? = null,
    private val ruleStore: RuleStore? = null,
    private val tmdbStore: TmdbStore? = null,
) : ViewModel() {

    /** TMDB 海报缓存：只在「绑定」时下载一次，卡片与编辑页都读本地文件 */
    private val posterStore = com.ashchan.cloudsaver.storage.PosterStore(appContext)

    val cards: StateFlow<List<TaskCard>> = repo.observeCards()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val recentRuns: StateFlow<List<RunRecordEntity>> = repo.observeRecentRuns()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    private val _toast = MutableStateFlow<String?>(null)
    val toast: StateFlow<String?> = _toast.asStateFlow()

    /**
     * 从外部分享进来的链接（"分享到转存喵" / 点开夸克链接）。
     * 新建页消费一次后自行清空，避免来回切页重复填同一行。
     */
    private val _pendingShareLink = MutableStateFlow<String?>(null)
    val pendingShareLink: StateFlow<String?> = _pendingShareLink.asStateFlow()

    /** 外部入口收到分享文本时调用：先记下链接，再导航到新建页 */
    fun offerShareLink(link: String) {
        val trimmed = link.trim()
        if (trimmed.isNotBlank()) _pendingShareLink.value = trimmed
    }

    /** 新建页把链接放进表单后调用 */
    fun clearPendingShareLink() {
        _pendingShareLink.value = null
    }

    /**
     * 正在执行的任务：id → 当前阶段文案（「准备中 / 读取目录 / 转存 3/20 …」）。
     * 卡片左侧那个刷新按钮在跑的时候不显示图标，直接把这句文字写在原位置。
     */
    private val _running = MutableStateFlow<Map<Long, String>>(emptyMap())
    val running: StateFlow<Map<Long, String>> = _running.asStateFlow()

    /**
     * 刚刚跑完的任务：id → 是否成功。卡片在原位置闪一句「完成」（绿）/「失败」（红），
     * 1.5 秒后自动回到静止的刷新图标，不在卡片上留常驻字样。
     */
    private val _finished = MutableStateFlow<Map<Long, Boolean>>(emptyMap())
    val finished: StateFlow<Map<Long, Boolean>> = _finished.asStateFlow()

    /** 刚跑完时卡片上那句结果（如「已改名 87 项」）；没有就退回「完成 / 失败」 */
    private val _finishNote = MutableStateFlow<Map<Long, String>>(emptyMap())
    val finishNote: StateFlow<Map<Long, String>> = _finishNote.asStateFlow()

    /** 「全部/自动」执行时的整体进度文案 */
    private val _progress = MutableStateFlow<String?>(null)
    val progress: StateFlow<String?> = _progress.asStateFlow()

    /** 打开 App 的 TMDB 轻刷新是否已经在跑（防止 Activity 连续重入） */
    private val tmdbRefreshRunning = AtomicBoolean(false)

    init {
        // 必须写在这些 StateFlow 声明之后：Kotlin 按声明顺序初始化属性，
        // init 提前跑会让 _running / _finished / _progress 还是 null（上一版就是这里秒闪）。
        // 任务本体跑在前台服务里（熄屏/切后台不断），这里只订阅阶段与完成事件。
        viewModelScope.launch {
            com.ashchan.cloudsaver.sync.TaskRunBus.phases.collect { phaseMap ->
                _running.value = phaseMap
                // 服务里所有任务跑完（阶段表清空）→ 收掉「一键全部」的整体进度文案
                if (phaseMap.isEmpty()) _progress.value = null
            }
        }
        viewModelScope.launch {
            com.ashchan.cloudsaver.sync.TaskRunBus.finished.collect { (id, ok) ->
                _finished.update { it + (id to ok) }
                val note = com.ashchan.cloudsaver.sync.TaskRunBus.finishNote.value[id]
                if (note != null) {
                    _finishNote.update { it + (id to note) }
                    com.ashchan.cloudsaver.sync.TaskRunBus.clearFinishNote(id)
                }
                viewModelScope.launch {
                    delay(1500)
                    _finished.update { it - id }
                    _finishNote.update { it - id }
                }
            }
        }
        // 启动时清一次海报孤儿（只删本地缓存，不联网、不动网盘）
        viewModelScope.launch {
            runCatching {
                val keep = repo.tasks().mapNotNull { it.tmdbId }.toSet()
                posterStore.gc(keep)
            }
        }
    }

    /**
     * 打开 App 时刷一次 TMDB 最新集。
     *
     * 只走 [TaskRunner.refreshTmdb]，不登录网盘、不扫目录、不转存；每天成功一次，
     * 失败 5 分钟后下次打开再试。手动刷新/一键全部期间跳过，避免和整轮任务抢写快照。
     */
    fun refreshTmdbOnOpen() {
        if (!tmdbRefreshRunning.compareAndSet(false, true)) return
        val today = LocalDate.now().toString()
        val now = System.currentTimeMillis()
        val prefs = TmdbRefreshPrefs(appContext)
        if (!prefs.shouldRefresh(today, now)) {
            tmdbRefreshRunning.set(false)
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                // 正有一轮转存在跑：这轮结束会自己写 TMDB，打开时不再插队
                if (com.ashchan.cloudsaver.sync.TaskRunBus.phases.value.isNotEmpty()) return@launch
                val tasks = repo.enabledTasks().filter { it.tmdbId != null }
                if (tasks.isEmpty()) return@launch
                var tried = 0
                var ok = 0
                tasks.forEach { task ->
                    if (com.ashchan.cloudsaver.sync.TaskRunBus.phases.value.containsKey(task.id)) {
                        return@forEach
                    }
                    tried++
                    if (runCatching { runner.refreshTmdb(task) }.getOrDefault(false)) ok++
                }
                if (tried == 0) return@launch
                // 只要有一条刷成功就记「今天已刷」，避免整点反复打 TMDB；
                // 个别失败的任务旧值留着，下次打开/手动刷新还能补。
                if (ok > 0) prefs.markSuccess(today, System.currentTimeMillis())
                else prefs.markAttempt(System.currentTimeMillis())
            } finally {
                tmdbRefreshRunning.set(false)
            }
        }
    }

    /**
     * 「运行一次」（试跑，不保存任务）的三段反馈：
     * 是否在跑 → 两个按钮置灰；跑的过程中按钮上方显示阶段文字；跑完在原地留一行结果。
     */
    private val _draftRunning = MutableStateFlow(false)
    val draftRunning: StateFlow<Boolean> = _draftRunning.asStateFlow()

    private val _draftPhase = MutableStateFlow<String?>(null)
    val draftPhase: StateFlow<String?> = _draftPhase.asStateFlow()

    private val _draftResult = MutableStateFlow<DraftRunResult?>(null)
    val draftResult: StateFlow<DraftRunResult?> = _draftResult.asStateFlow()

    /**
     * 试跑前的「季号冲突」预检结果（只在多季任务且文件名季号与目录季号对不上时出现）。
     * UI 弹出确认框让人选「按文件名」或取消；正式跑卡片不走这条路。
     */
    private val _draftConflict = MutableStateFlow<com.ashchan.cloudsaver.transfer.SeasonConflictInfo?>(null)
    val draftConflict: StateFlow<com.ashchan.cloudsaver.transfer.SeasonConflictInfo?> = _draftConflict.asStateFlow()

    /** 等待用户确认的那次试跑参数（确认按文件名后原样再跑一次） */
    private var pendingDraft: DraftRequest? = null

    private data class DraftRequest(
        val name: String,
        val links: List<String>,
        val weekdays: String,
        val tmdbIdText: String,
        val posterPath: String = "",
        val saveFid: String,
        val savePathLabel: String,
        val ruleKey: String,
        val seasonNo: Int,
        val seasonStartEp: Int = 0,
        val seasonEpCount: Int = 0,
        val saveStartSeason: Int = 1,
        val saveStartEpisode: Int = 1,
        val folderWithTmdbId: Boolean,
        val driveOverride: DriveType?,
        /** 来源季目录（空 = 跟随整个分享） */
        val seasonFid: String = "",
        val seasonName: String = "",
        /** 任务级排除词（逗号串）与小文件阈值（字节，0 = 关） */
        val excludeWords: String = TaskEntity.DEFAULT_EXCLUDE_WORDS,
        val minBytes: Long = 0,
    )

    /** 试跑结果一行字：`text` 给主句，`ok` 决定配色（绿 / 红） */
    data class DraftRunResult(val text: String, val ok: Boolean)

    /**
     * 新建任务页的表单快照。页面切到别的栏目再回来时用它回填，
     * 不然用户在「添加」里填了一半的链接会因为离开组合被整页丢掉。
     */
    data class DraftForm(
        val name: String = "",
        val links: List<String> = emptyList(),
        val drive: String? = null,
        val saveFid: String = "0",
        val savePathLabel: String = "网盘根目录",
        val seasonNo: Int = TaskEntity.SEASON_FLAT,
        val seasonStartEp: Int = 0,
        val seasonEpCount: Int = 0,
        val saveStartSeason: Int = 1,
        val saveStartEpisode: Int = 1,
        val folderWithTmdbId: Boolean = false,
        val ruleKey: String = "",
        val tmdbId: String = "",
        val tmdbTitle: String = "",
        val weekdays: String = "",
        val weekdaysManual: Boolean = false,
        val updateModeAuto: Boolean = true,
        val seasonFid: String = "",
        val seasonName: String = "",
        val excludeWords: String = TaskEntity.DEFAULT_EXCLUDE_WORDS,
        val minBytes: Long = 0,
    )

    /** 表单快照只在内存里留着，退出 App 不持久化（用户口径：不保存就不算数） */
    private var draftForm: DraftForm? = null

    fun stashDraftForm(form: DraftForm) {
        draftForm = form
    }

    fun takeDraftForm(): DraftForm? = draftForm

    fun clearDraftForm() {
        draftForm = null
    }


    fun clearError() {
        _error.value = null
    }

    fun clearToast() {
        _toast.value = null
    }

    /** 清空运行日志（日志页右上角按钮用，只删记录，不动任务与快照） */
    fun clearRuns() {
        viewModelScope.launch {
            runCatching { repo.clearRuns() }
                .onSuccess { _toast.value = "已清空运行日志" }
                .onFailure { _toast.value = "清空失败：${it.message ?: "未知错误"}" }
        }
    }

    /** 新建任务。
     *
     * 链接解析全部本地完成，不联网；网盘类型允许被用户手选覆盖（分享链接本身有时看不出平台）。
     * 保存后立刻跑一次，把「盘里已有多少集」先填上。
     */
    fun createTask(
        name: String,
        links: List<String>,
        weekdays: String,
        tmdbIdText: String,
        posterPath: String = "",
        saveFid: String = "0",
        savePathLabel: String = "网盘根目录",
        ruleKey: String = "",
        seasonNo: Int = TaskEntity.SEASON_FLAT,
        /** 自定义分季：本季起点（全剧连续集号）+ 本季集数；都填了才生效 */
        seasonStartEp: Int = 0,
        seasonEpCount: Int = 0,
        saveStartSeason: Int = 1,
        saveStartEpisode: Int = 1,
        folderWithTmdbId: Boolean = false,
        driveOverride: DriveType? = null,
        /** true = 更新日交给 TMDB 自动推断（用户没手动点过星期） */
        updateModeAuto: Boolean = false,
        /** 来源季目录：空 = 跟随整个分享 */
        seasonFid: String = "",
        seasonName: String = "",
        /** 排除词（逗号串）与小于阈值跳过（字节，0 = 关） */
        excludeWords: String = TaskEntity.DEFAULT_EXCLUDE_WORDS,
        minBytes: Long = 0,
    ) {
        val title = name.trim()
        if (title.isBlank()) {
            _error.value = "请填写任务名称"
            return
        }
        val parsed = parseLinks(links, driveOverride) ?: return
        val (inspected, drive) = parsed
        viewModelScope.launch {
            val task = TaskEntity(
                name = title,
                driveType = drive.name,
                shareUrl = inspected.first().shareUrl,
                shareId = inspected.first().shareId,
                passcode = inspected.first().passcode,
                saveFid = saveFid,
                savePathLabel = savePathLabel,
                weekdays = Weekdays.format(Weekdays.parse(weekdays)),
                tmdbId = tmdbIdText.trim().toLongOrNull(),
                posterPath = posterPath.trim(),
                ruleKey = ruleKey,
                seasonNo = seasonNo,
                seasonStartEp = seasonStartEp,
                seasonEpCount = seasonEpCount,
                saveStartSeason = saveStartSeason.coerceAtLeast(1),
                saveStartEpisode = saveStartEpisode.coerceAtLeast(1),
                folderWithTmdbId = folderWithTmdbId,
                updateMode = if (updateModeAuto || weekdays.isBlank()) {
                    TaskEntity.UPDATE_MODE_TMDB
                } else {
                    TaskEntity.UPDATE_MODE_MANUAL
                },
                seasonFid = seasonFid,
                seasonName = seasonName,
                excludeWords = excludeWords,
                minBytes = minBytes,
            )
            val id = repo.create(task)
            if (id <= 0) {
                _error.value = "保存失败"
                return@launch
            }
            if (inspected.size > 1) repo.saveSources(id, inspected, task.copy(id = id))
            _toast.value = "已添加「$title」，正在扫描…"
            // 首次同步也交给前台服务：建完任务立刻退出 App / 切后台也不会断在半路。
            // 界面只负责把「准备中」写进运行态，后续阶段由 TaskRunBus 推回来。
            _running.update { it + (id to "准备中") }
            com.ashchan.cloudsaver.sync.TaskRunService.startTask(appContext, id)
        }
    }

    /**
     * 解析表单里的多行链接：去空、去重、逐行识别。
     * 失败时把错误写进 [_error] 并返回 null（调用方直接 return）。
     *
     * 口径（用户明确）：一个任务只有一个网盘，所有行必须是同一个盘，
     * 第一行决定网盘；后面的行光鸭粘到光鸭任务里才算，掺别的盘直接拦。
     */
    private fun parseLinks(
        links: List<String>,
        driveOverride: DriveType?,
    ): Pair<List<SourceDraft>, DriveType>? {
        val urls = links.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (urls.isEmpty()) {
            _error.value = "请粘贴分享链接"
            return null
        }
        val drafts = mutableListOf<SourceDraft>()
        val detected = mutableListOf<DriveType>()
        urls.forEachIndexed { index, url ->
            TaskDraftParser.inspect(url)
                .onFailure {
                    _error.value = if (index == 0) {
                        "链接无法识别，仅支持夸克 / 光鸭分享链接"
                    } else {
                        "源${index + 1} 无法识别，仅支持夸克 / 光鸭分享链接"
                    }
                    return null
                }
                .onSuccess { inspect ->
                    drafts += SourceDraft(url, inspect.shareId, inspect.passcode)
                    detected += inspect.driveType
                }
        }
        if (drafts.size != urls.size) return null

        // 一个任务只能用一个网盘：网盘由用户在选择器里选的那次决定，没选过就按第一行识别
        val drive = driveOverride ?: detected.first()
        val mismatched = detected.indexOfFirst { it != drive }
        if (mismatched >= 0) {
            _error.value = if (mismatched == 0) {
                "第一行不是${drive.displayName}链接，与所选网盘不一致"
            } else {
                "源${mismatched + 1} 不是${drive.displayName}链接，一个任务只能用一个网盘"
            }
            return null
        }
        return drafts to drive
    }

    /** 新建页下拉用的命名规则（已禁用的也列出来，UI 上置灰说明） */
    fun renameRules(): List<RenameRule> = ruleStore?.loadRules() ?: emptyList()

    /** 当前正在编辑的任务（null = 新建模式） */
    val editing = MutableStateFlow<TaskEntity?>(null)

    fun startEdit(task: TaskEntity) {
        editing.value = task
    }

    fun clearEdit() {
        editing.value = null
    }

    /** 调试用：按任务名直接进编辑页（绕开无法注入点击的限制），找到才回调 */
    fun editByName(name: String, onFound: (TaskEntity) -> Unit) {
        viewModelScope.launch {
            val task = runCatching { repo.tasks() }.getOrNull()
                ?.firstOrNull { it.name == name } ?: return@launch
            startEdit(task)
            onFound(task)
        }
    }

    /**
     * 保存编辑：只落库，不自动同步（用户自己点刷新才会跑）。
     * 链接被改过时重新解析 shareId/passcode；链接没改则保留原值。
     */
    fun saveEdit(
        name: String,
        links: List<String>,
        weekdays: String,
        tmdbIdText: String,
        posterPath: String = "",
        saveFid: String,
        savePathLabel: String,
        ruleKey: String,
        seasonNo: Int,
        /** null / 0 = 这次没改「自定义分季」，沿用旧任务的设置（新建页已无此输入框） */
        seasonStartEp: Int? = null,
        seasonEpCount: Int? = null,
        saveStartSeason: Int = 1,
        saveStartEpisode: Int = 1,
        folderWithTmdbId: Boolean,
        driveOverride: DriveType?,
        /** true = 更新日交给 TMDB 自动推断（用户没手动点过星期） */
        updateModeAuto: Boolean = false,
        /** 来源季目录：空 = 跟随整个分享 */
        seasonFid: String = "",
        seasonName: String = "",
        excludeWords: String = TaskEntity.DEFAULT_EXCLUDE_WORDS,
        minBytes: Long = 0,
    ) {
        val base = editing.value ?: return
        val title = name.trim()
        if (title.isBlank()) {
            _error.value = "请填写任务名称"
            return
        }
        val parsed = parseLinks(links, driveOverride) ?: return
        val (inspected, drive) = parsed
        // 新建页已经没有「自定义分季」输入框：这次没传值就保留老任务的原设置，不能写成 0
        val (mergedStartEp, mergedEpCount) = SeasonCustomMerge.merge(
            baseStartEp = base.seasonStartEp,
            baseEpCount = base.seasonEpCount,
            inputStartEp = seasonStartEp,
            inputEpCount = seasonEpCount,
        )
        viewModelScope.launch {
            val updated = base.copy(
                name = title,
                driveType = drive.name,
                shareUrl = inspected.first().shareUrl,
                shareId = inspected.first().shareId,
                passcode = inspected.first().passcode,
                saveFid = saveFid,
                savePathLabel = savePathLabel,
                weekdays = Weekdays.format(Weekdays.parse(weekdays)),
                tmdbId = tmdbIdText.trim().toLongOrNull(),
                // 换绑到别的剧就换成新海报；没重选（空串）则保留原来的
                posterPath = if (posterPath.isBlank()) base.posterPath else posterPath.trim(),
                ruleKey = ruleKey,
                seasonNo = seasonNo,
                seasonStartEp = mergedStartEp,
                seasonEpCount = mergedEpCount,
                saveStartSeason = saveStartSeason.coerceAtLeast(1),
                saveStartEpisode = saveStartEpisode.coerceAtLeast(1),
                folderWithTmdbId = folderWithTmdbId,
                updateMode = if (updateModeAuto || weekdays.isBlank()) {
                    TaskEntity.UPDATE_MODE_TMDB
                } else {
                    TaskEntity.UPDATE_MODE_MANUAL
                },
                seasonFid = seasonFid,
                seasonName = seasonName,
                excludeWords = excludeWords,
                minBytes = minBytes,
            )
            repo.update(updated)
            // 源列表整体重写：删掉的行就真的没了，顺序即行序
            repo.saveSources(base.id, inspected, updated)
            _toast.value = "已保存"
            clearEdit()
        }
    }

    /**
     * 「运行一次」：拿当前表单内容直接转存一轮，**不保存任务**。
     * 仍写一条运行日志，方便回看这次试跑结果；任务卡片上的快照不动。
     *
     * 反馈走三个地方：按钮置灰（[draftRunning]）、按钮上方那行阶段文字（[draftPhase]）、
     * 跑完在同一个位置留一行结果（[draftResult]，不自动消失，方便复查）。
     */
    fun runDraft(
        name: String,
        links: List<String>,
        weekdays: String,
        tmdbIdText: String,
        posterPath: String = "",
        saveFid: String,
        savePathLabel: String,
        ruleKey: String,
        seasonNo: Int,
        seasonStartEp: Int = 0,
        seasonEpCount: Int = 0,
        saveStartSeason: Int = 1,
        saveStartEpisode: Int = 1,
        folderWithTmdbId: Boolean,
        driveOverride: DriveType?,
        seasonFid: String = "",
        seasonName: String = "",
        excludeWords: String = TaskEntity.DEFAULT_EXCLUDE_WORDS,
        minBytes: Long = 0,
    ) {
        runDraftInternal(
            DraftRequest(
                name = name, links = links, weekdays = weekdays, tmdbIdText = tmdbIdText,
                posterPath = posterPath,
    saveFid = saveFid, savePathLabel = savePathLabel,
                ruleKey = ruleKey, seasonNo = seasonNo,
                seasonStartEp = seasonStartEp, seasonEpCount = seasonEpCount,
                saveStartSeason = saveStartSeason, saveStartEpisode = saveStartEpisode,
                folderWithTmdbId = folderWithTmdbId, driveOverride = driveOverride,
                seasonFid = seasonFid, seasonName = seasonName,
                excludeWords = excludeWords, minBytes = minBytes,
            ),
            confirmedSeasons = false,
        )
    }

    /** 弹窗里选「按文件名」：按原参数再跑一次，跳过预检 */
    fun confirmDraftSeasonsByFile() {
        val pending = pendingDraft ?: return
        pendingDraft = null
        _draftConflict.value = null
        runDraftInternal(pending, confirmedSeasons = true)
    }

    fun dismissDraftSeasons() {
        pendingDraft = null
        _draftConflict.value = null
    }

    private fun runDraftInternal(req: DraftRequest, confirmedSeasons: Boolean) {
        val title = req.name.trim()
        if (title.isBlank()) {
            _error.value = "请填写任务名称"
            return
        }
        if (_draftRunning.value) return
        val parsed = parseLinks(req.links, req.driveOverride) ?: return
        val (inspected, drive) = parsed
        _draftRunning.value = true
        _draftPhase.value = "准备中"
        _draftResult.value = null
        viewModelScope.launch {
            try {
            val draft = TaskEntity(
                id = editing.value?.id ?: 0,
                name = title,
                driveType = drive.name,
                shareUrl = inspected.first().shareUrl,
                shareId = inspected.first().shareId,
                passcode = inspected.first().passcode,
                saveFid = req.saveFid,
                savePathLabel = req.savePathLabel,
                weekdays = Weekdays.format(Weekdays.parse(req.weekdays)),
                tmdbId = req.tmdbIdText.trim().toLongOrNull(),
                posterPath = req.posterPath,
                seasonNo = req.seasonNo,
                saveStartSeason = req.saveStartSeason.coerceAtLeast(1),
                saveStartEpisode = req.saveStartEpisode.coerceAtLeast(1),
                folderWithTmdbId = req.folderWithTmdbId,
                seasonFid = req.seasonFid,
                seasonName = req.seasonName,
                excludeWords = req.excludeWords,
                minBytes = req.minBytes,
            )
            // 多季任务先只读预检一遍：文件名季号与目录季号冲突时，先让人确认，别转到一半才发现放错季。
            // 预检失败（网络/接口异常）不影响正常跑，直接按文件名继续。
            if (!confirmedSeasons && req.seasonNo == TaskEntity.SEASON_MULTI) {
                _draftPhase.value = "检查季号"
                val conflict = runner.precheckSeasons(draft, inspected.map { it.shareUrl })
                if (conflict != null) {
                    pendingDraft = req
                    _draftConflict.value = conflict
                    return@launch
                }
            }
            _toast.value = "正在跑一次「$title」…"
            val result = runner.run(
                task = draft,
                trigger = RunRecordEntity.TRIGGER_MANUAL,
                saveSnapshot = false,
                draftLinks = inspected.map { it.shareUrl },
                onPhase = { phase ->
                    _draftPhase.value = phase
                    // 编辑已有任务时试跑，任务页那张卡也能看到阶段文字；新建草稿没有卡片
                    if (draft.id > 0) _running.update { it + (draft.id to phase) }
                },
            )
            _toast.value = if (result.getOrNull()?.ok == true) {
                "「$title」运行完成"
            } else {
                "「$title」运行失败"
            }
            // 结果行：成功给「新增 / 改名」实数，失败把第一条原因写出来
            val report = result.getOrNull()
            _draftResult.value = when {
                report == null -> DraftRunResult(
                    text = "失败：" + (result.exceptionOrNull()?.message ?: "未知错误"),
                    ok = false,
                )
                !report.ok -> DraftRunResult(
                    text = "失败：" + (report.failures.firstOrNull() ?: "本轮没有成功转存的内容"),
                    ok = false,
                )
                else -> DraftRunResult(
                    text = buildString {
                        append("完成 · 新增 ").append(report.restoredFiles)
                        append(" · 改名 ").append(report.renamedItems)
                        if (report.failures.isNotEmpty()) append(" · ").append(report.failures.size).append(" 项失败")
                    },
                    ok = true,
                )
            }
        } finally {
            _draftRunning.value = false
            _draftPhase.value = null
        }
        }
    }

    /** 「运行一次」跑完留在页面上的那行结果（不自动消失，用户可复查） */
    fun clearDraftResult() {
        _draftResult.value = null
    }

    /** 某个网盘是否已登录（新建页用来提示「先去设置里登录」） */
    fun isLoggedIn(drive: DriveType): Boolean =
        credentials?.loadCredential(drive)?.isNotBlank() == true

    /** 编辑任务时把已保存的多行链接与各自状态带回表单（老任务只有 1 行、状态 UNKNOWN） */
    suspend fun sourceRows(taskId: Long): List<com.ashchan.cloudsaver.data.db.TaskSourceEntity> =
        runCatching { repo.sourcesOf(taskId) }.getOrDefault(emptyList())

    /**
     * 列出某个网盘下的一级目录（新建页选保存路径用）。
     * 结果按名称自然序，过滤掉非目录项。
     */
    suspend fun listDirs(drive: DriveType, parentFid: String): Result<List<DriveFile>> = runCatching {
        val store = credentials ?: throw IllegalStateException("凭证存储不可用")
        // 先走一次「等价于点登录」的确保动作：掉线时自动恢复，不用用户回设置页
        val adapter = DriveSession.ensure(drive, store).getOrElse { throw it }

        suspend fun load(): List<DriveFile> =
            adapter.listFolders(parentFid.ifBlank { "0" }).getOrElse { throw it }
                .sortedWith(compareBy(NaturalOrder) { it.name })

        try {
            load()
        } catch (e: Throwable) {
            // 列目录撞到登录类错误：强制重新登录一次再试，仍失败才抛
            if (!DriveSession.isAuthError(e)) throw e
            DriveSession.invalidate(drive)
            DriveSession.ensure(drive, store, force = true).getOrElse { throw it }
            load()
        }
    }

    /** 取某部剧的播出日（可能多个），用于选完剧后自动点亮更新日；口径与原项目一致 */
    suspend fun tmdbWeekdays(tvId: Long): List<Int> = runCatching {
        val store = tmdbStore ?: return emptyList()
        val credential = store.loadCredential()?.takeIf { it.isNotBlank() } ?: return emptyList()
        TmdbClient(credential, store.loadBaseUrl()).inferWeekdays(tvId)
    }.getOrDefault(emptyList())

    /** 绑定/编辑时展示这部剧的分季集数，避免「总数」和「本季」搞混 */
    suspend fun tmdbSeasonSummary(tvId: Long): String = runCatching {
        val store = tmdbStore ?: return@runCatching ""
        val credential = store.loadCredential()?.takeIf { it.isNotBlank() } ?: return@runCatching ""
        val info = TmdbClient(credential, store.loadBaseUrl()).fetchTv(tvId).getOrNull()
            ?: return@runCatching ""
        val parts = info.seasons
            .filter { it.seasonNumber >= 1 }
            .sortedBy { it.seasonNumber }
            .map { "S${it.seasonNumber} ${it.episodeCount}集" }
        if (parts.isEmpty()) "" else parts.joinToString(" · ")
    }.getOrDefault("")

    /** 这部剧在 TMDB 上有哪些正季（用来校验用户填的季号是否存在） */
    suspend fun tmdbSeasonNumbers(tvId: Long): List<Int> = runCatching {
        val store = tmdbStore ?: return@runCatching emptyList()
        val credential = store.loadCredential()?.takeIf { it.isNotBlank() } ?: return@runCatching emptyList()
        TmdbClient(credential, store.loadBaseUrl()).fetchTv(tvId).getOrNull()
            ?.seasons?.filter { it.seasonNumber >= 1 }?.map { it.seasonNumber }
            ?: emptyList()
    }.getOrDefault(emptyList())

    /** TMDB 搜索（新建页选剧用）。未配置凭证时直接给出可读原因 */    suspend fun searchTv(query: String): Result<List<TmdbSearchItem>> {
        val store = tmdbStore ?: return Result.failure(IllegalStateException("TMDB 不可用"))
        val credential = store.loadCredential()?.takeIf { it.isNotBlank() }
            ?: return Result.failure(IllegalStateException("还没配置 TMDB，请先到设置页填写凭证"))
        return TmdbClient(credential, store.loadBaseUrl()).searchTv(query)
    }

    /** 是否已配 TMDB 凭证（UI 决定搜索按钮是否可点） */
    fun hasTmdb(): Boolean = tmdbStore?.loadCredential()?.isNotBlank() == true

    fun deleteTask(id: Long) {
        viewModelScope.launch {
            val deleted = repo.tasks().firstOrNull { it.id == id }
            repo.delete(id)
            // 引用计数：还有别的任务用同一个 tmdbId（同剧多任务/多季）就保留海报
            val tmdbId = deleted?.tmdbId
            if (tmdbId != null && repo.tasks().none { it.tmdbId == tmdbId }) {
                posterStore.delete(tmdbId)
            }
            _toast.value = "已删除"
        }
    }

    /** 绑定 TMDB 后立刻把海报拉到本地；失败不提示，卡片退回占位块，下次再试 */
    fun ensurePoster(tmdbIdText: String, posterPath: String) {
        viewModelScope.launch { downloadPoster(tmdbIdText, posterPath) }
    }

    /** 可等待版本（编辑页用来刷新预览）；成功/失败都会返回 */
    suspend fun downloadPoster(tmdbIdText: String, posterPath: String): Boolean {
        val id = tmdbIdText.trim().toLongOrNull() ?: return false
        if (posterPath.isBlank()) return false
        return runCatching { posterStore.ensure(id, posterPath) }.getOrDefault(false)
    }

    fun toggleEnabled(task: TaskEntity) {
        viewModelScope.launch { repo.setEnabled(task.id, !task.enabled) }
    }

    /** 置顶 / 取消置顶：只改显示顺序 */
    fun setPinned(task: TaskEntity, pinned: Boolean) {
        viewModelScope.launch {
            repo.setPinned(task.id, pinned)
            _toast.value = if (pinned) "已置顶「${task.name}」" else "已取消置顶"
        }
    }

    /** 统一重命名：只改任务已转存目录里的文件名，不移动、不新建目录 */
    fun renameTask(task: TaskEntity) {
        if (task.id in _running.value) return
        _running.update { it + (task.id to "扫描目录") }
        com.ashchan.cloudsaver.sync.TaskRunService.startRename(appContext, task.id)
    }

    /** 单条检测转存：交给前台服务跑，切后台/熄屏都不中断 */
    fun runTask(task: TaskEntity) {
        if (task.id in _running.value) return
        _running.update { it + (task.id to "准备中") }
        com.ashchan.cloudsaver.sync.TaskRunService.startTask(appContext, task.id)
    }

    /** 一键全部：服务内串行遍历启用中的任务 */
    fun runAll(trigger: String = RunRecordEntity.TRIGGER_ALL) {
        if (_running.value.isNotEmpty()) return
        _progress.value = "正在启动同步…"
        com.ashchan.cloudsaver.sync.TaskRunService.startAll(appContext, trigger)
    }

    // ---------------- 内部 ----------------

}










