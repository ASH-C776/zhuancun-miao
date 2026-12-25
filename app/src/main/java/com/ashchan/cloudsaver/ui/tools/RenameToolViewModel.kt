package com.ashchan.cloudsaver.ui.tools

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ashchan.cloudsaver.core.adapter.CloudDriveAdapter
import com.ashchan.cloudsaver.core.model.DriveFile
import com.ashchan.cloudsaver.core.model.DriveType
import com.ashchan.cloudsaver.core.model.NameSort
import com.ashchan.cloudsaver.core.model.RenameRule
import com.ashchan.cloudsaver.core.model.RuleMode
import com.ashchan.cloudsaver.core.tmdb.TmdbClient
import com.ashchan.cloudsaver.core.tmdb.TmdbSearchItem
import com.ashchan.cloudsaver.drive.DriveSession
import com.ashchan.cloudsaver.rename.RenameCore
import com.ashchan.cloudsaver.storage.CredentialStore
import com.ashchan.cloudsaver.storage.RenameToolPrefs
import com.ashchan.cloudsaver.storage.RuleStore
import com.ashchan.cloudsaver.storage.TmdbStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 文件页的四步 */
enum class RenameStep { SELECT, SETUP, PREVIEW, DONE }

/** 季度：平铺 = 固定第一季；输入季数 = 指定某一季；多季 = 按 Season N 子文件夹分别识别 */
enum class SeasonMode { FLAT, SINGLE, MULTI }

/** 目录路径上的一节（root = 网盘根目录，不可参与改名） */
data class DirCrumb(val fid: String, val name: String, val isRoot: Boolean = false)

/** 文件页固定用内置的「通用视频命名」这一条：{TASKNAME}.{SXX}E{E}.{EXT} */
const val MAGIC_RULE_KEY = "\$TV_MAGIC"

/**
 * 默认带入片名清洗：只保留第一个空格或英文点 `.` 之前的片名核心字段。
 * 例如「一眉道人.1989.1080P」→「一眉道人」；纯中文原名原样保留。
 * 仅用于默认带入与 TMDB 初始化，不处理用户手动输入。
 */
internal fun cleanDefaultTitle(raw: String): String {
    val s = raw.trim()
    val idx = s.indexOfFirst { it == ' ' || it == '.' }
    val core = if (idx < 0) s else s.substring(0, idx).trim()
    return core.ifBlank { s }
}

/**
 * 「文件」页的状态机：选目录 → 规则与参数 → 预览 → 执行。
 *
 * 全部状态放这里，页面只负责画；返回键按步骤回退，不会退回上一个 App 页面。
 * 只改文件名：不新建目录、不移动、不写运行日志、不动任何任务数据。
 */
class RenameToolViewModel(
    private val context: Context,
    private val credentialStore: CredentialStore,
    private val ruleStore: RuleStore,
    private val tmdbStore: TmdbStore? = null,
) : ViewModel() {

    data class State(
        val step: RenameStep = RenameStep.SELECT,
        val drive: DriveType? = null,
        val drives: List<DriveType> = emptyList(),
        val path: List<DirCrumb> = emptyList(),
        val folders: List<DriveFile> = emptyList(),
        val browsing: Boolean = false,

        val rules: List<RenameRule> = emptyList(),
        val ruleKey: String = "",
        val showName: String = "",
        /** 季度三选一：平铺（=第一季）/ 输入季数 / 多季（按子文件夹识别） */
        val seasonMode: SeasonMode = SeasonMode.FLAT,
        val seasonNumber: Int = 1,
        val showSeasonInput: Boolean = false,
        val seasonInput: String = "",

        // TMDB 匹配：只用来把剧名对齐官方中文名、并拿出这部剧实际有哪些季
        val tmdbId: String = "",
        val tmdbTitle: String = "",
        val tmdbSeasons: List<Int> = emptyList(),
        val tmdbEpisodeHint: String = "",
        val showTmdb: Boolean = false,
        val tmdbSearching: Boolean = false,
        val tmdbResults: List<TmdbSearchItem>? = null,
        val tmdbError: String? = null,

        /** 「tmdb id」开关：打开后文件名里带「剧名 tmdb-12345」 */
        val useTmdbId: Boolean = false,

        val plan: RenameCore.Plan? = null,
        val selected: Set<String> = emptySet(),
        val planning: Boolean = false,
        val executing: Boolean = false,
        val phase: String = "",
        val done: Int = 0,
        val total: Int = 0,

        val result: RenameCore.ExecResult? = null,
        val undo: List<Pair<String, String>> = emptyList(),   // fid -> 原文件名
        val message: String? = null,
        val error: String? = null,

        // 列表控制：排序方式 / 方向 / 搜索词（两个步骤共用一个搜索词，切步骤时清空）
        val sortMode: RenameToolPrefs.SortMode = RenameToolPrefs.SortMode.NAME,
        val ascending: Boolean = true,
        val query: String = "",

        /** 是否正停在「选择目录」二级页；false = 停在文件页首页的目录摘要 */
        val picking: Boolean = false,

        /** 上次确认进入步骤2的目录 fid，用于判断重新选目录是否换成了新对象 */
        val confirmedDirFid: String? = null,
    ) {
        val currentDir: DirCrumb? get() = path.lastOrNull()

        /** 目录选好了没：必须真的进到一个子目录，根目录不给选（避免在网盘根上批量改名） */
        val hasTarget: Boolean get() = currentDir != null && !currentDir!!.isRoot

        /** 路径的可读形式：光鸭云盘 / 剧集 / 某剧 */
        val pathText: String
            get() = path.joinToString(" / ") { it.name }.ifBlank { "还没有选择目录" }

        val rule: RenameRule? get() = rules.firstOrNull { it.key == ruleKey }

        /** 传给 RenameCore 的季号：平铺=1、输入季数=指定值、多季=null（按目录名识别） */
        val seasonOverride: Int?
            get() = when (seasonMode) {
                SeasonMode.FLAT -> 1
                SeasonMode.SINGLE -> seasonNumber
                SeasonMode.MULTI -> null
            }

        /** 文件夹目标名：剧名 (年份)，开了 tmdb id 就再接「 tmdb-12345」 */
        val folderTargetName: String
            get() = buildString {
                append(showName.trim())
                if (useTmdbId && tmdbId.isNotBlank()) {
                    if (isNotEmpty()) append(" ")
                    append("tmdb-").append(tmdbId)
                }
            }

        /** 文件名里的剧名段（不含 tmdb id） */
        val fileShowName: String get() = showName.trim()
        /** 内置的「通用视频命名」是否可用（文件页只用这一条） */
        val magicRule: RenameRule? get() = rules.firstOrNull { it.key == MAGIC_RULE_KEY }
        /** 「tmdb id」只有在通用命名 + 已匹配 TMDB 时可选 */
        val canUseTmdbId: Boolean get() = magicRule != null && ruleKey == MAGIC_RULE_KEY && tmdbId.isNotBlank()
        val canNext: Boolean get() = hasTarget && !browsing && !picking
        val selectableCount: Int get() = plan?.willRename?.size ?: 0

        /** 当前目录里搜出来并排好序的文件夹 */
        val visibleFolders: List<DriveFile> get() = sortFolders(folders.filter { it.name.matches(query) })

        /** 预览里搜出来并排好序的条目 */
        val visibleEntries: List<RenameCore.PlannedFile>
            get() = plan?.entries.orEmpty()
                .filter { it.file.name.matches(query) }
                .sortedWith(entryOrder)

        /** 名称升/降序 */
        private val nameOrder: Comparator<String>
            get() = if (ascending) NameSort else NameSort.reversed()

        /** 时间：正序 = 旧→新，倒序 = 新→旧；取不到时间的永远排最后 */
        private val timeOrder: Comparator<Long?>
            get() = if (ascending) nullsLast(naturalOrder()) else nullsLast(reverseOrder())

        private val entryOrder: Comparator<RenameCore.PlannedFile>
            get() = when (sortMode) {
                RenameToolPrefs.SortMode.NAME ->
                    if (ascending) compareBy(nameOrder) { it.file.name }
                    else compareByDescending(nameOrder) { it.file.name }
                RenameToolPrefs.SortMode.TIME -> compareBy(timeOrder) { it.file.mtime }
            }

        private fun sortFolders(list: List<DriveFile>): List<DriveFile> {
            val byMode: Comparator<DriveFile> = when (sortMode) {
                RenameToolPrefs.SortMode.NAME ->
                    if (ascending) compareBy(nameOrder) { it.name }
                    else compareByDescending(nameOrder) { it.name }
                RenameToolPrefs.SortMode.TIME -> compareBy(timeOrder) { it.mtime }
            }
            // 文件夹永远优先，排序只在文件之间比
            return list.sortedWith(compareBy<DriveFile> { !it.isDir }.then(byMode))
        }

        private fun String.matches(q: String): Boolean =
            q.isBlank() || contains(q.trim(), ignoreCase = true)
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private var adapter: CloudDriveAdapter? = null
    private val prefs = RenameToolPrefs(context)

    init {
        val rules = ruleStore.loadRules().filter { it.enabled && it.mode == RuleMode.RENAME }
        val drives = DriveType.entries.filter {
            credentialStore.loadCredential(it)?.isNotBlank() == true
        }
        // 排序偏好跟着用户走，但只在家里没有数据时用，避免覆盖状态
        _state.update {
            it.copy(
                rules = rules,
                ruleKey = rules.firstOrNull { it.key == MAGIC_RULE_KEY }?.key
                    ?: rules.firstOrNull()?.key ?: "",
                drives = drives,
                drive = drives.firstOrNull(),
                sortMode = prefs.sortMode,
                ascending = prefs.ascending,
            )
        }
        drives.firstOrNull()?.let { loadRoot(it) }
    }

    // ---------------- 排序 / 搜索 ----------------

    fun setSortMode(mode: RenameToolPrefs.SortMode) {
        // 切到时间排序时默认「新→旧」，这是大家最想先看到的顺序
        val asc = if (mode == RenameToolPrefs.SortMode.TIME) false else _state.value.ascending
        prefs.sortMode = mode
        prefs.ascending = asc
        _state.update { it.copy(sortMode = mode, ascending = asc) }
    }

    fun toggleAscending() {
        val asc = !_state.value.ascending
        prefs.ascending = asc
        _state.update { it.copy(ascending = asc) }
    }

    fun setQuery(text: String) = _state.update { it.copy(query = text) }

    fun clearQuery() = _state.update { it.copy(query = "") }

    // ---------------- 目录浏览 ----------------

    /** 打开「选择目录」二级页：强制从当前网盘根目录开始，不带入上次浏览路径 */
    fun openPicker() {
        val cur = _state.value
        _state.update { it.copy(picking = true, error = null, query = "") }
        cur.drive?.let { loadRoot(it) }
    }

    /** 退出二级页，保留已选路径（点「取消」不该把上次选的目录清掉） */
    fun cancelPick() = _state.update { it.copy(picking = false, query = "") }

    /** 确认用当前目录：换了新目录就重新按当前目录名初始化标题并清掉旧 TMDB 匹配 */
    fun confirmPick() {
        val cur = _state.value
        if (!cur.hasTarget) {
            _state.update { it.copy(error = "请再进一层，选一个具体的剧集文件夹") }
            return
        }
        val dir = cur.currentDir!!
        val dirChanged = dir.fid != cur.confirmedDirFid
        _state.update {
            it.copy(
                picking = false,
                query = "",
                showName = if (dirChanged) cleanDefaultTitle(dir.name)
                else it.showName.ifBlank { cleanDefaultTitle(dir.name) },
                confirmedDirFid = dir.fid,
                tmdbResults = if (dirChanged) null else it.tmdbResults,
            )
        }
        if (dirChanged) clearTmdb()
    }

    fun selectDrive(type: DriveType) {
        if (_state.value.drive == type && _state.value.path.isNotEmpty()) return
        adapter = null
        _state.update {
            it.copy(
                drive = type,
                step = RenameStep.SELECT,
                path = emptyList(),
                folders = emptyList(),
                plan = null,
                result = null,
                undo = emptyList(),
                error = null,
                confirmedDirFid = null,
            )
        }
        loadRoot(type)
    }

    private fun loadRoot(type: DriveType) {
        viewModelScope.launch {
            _state.update { it.copy(browsing = true, error = null) }
            val a = ensureAdapter(type)
            if (a == null) {
                _state.update { it.copy(browsing = false) }
                return@launch
            }
            val result = a.listFolders(null)
            result.onSuccess { list ->
                _state.update {
                    it.copy(
                        browsing = false,
                        path = listOf(DirCrumb(fid = "0", name = type.displayName, isRoot = true)),
                        folders = list.sortedWith(compareBy({ !it.isDir }, { it.name })),
                    )
                }
            }.onFailure { e ->
                _state.update { it.copy(browsing = false, error = e.message ?: "读取目录失败") }
            }
        }
    }

    fun open(folder: DriveFile) {
        val cur = _state.value
        val a = adapter ?: run {
            _state.update { it.copy(error = "网盘未就绪，请先到设置里登录") }
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(browsing = true, error = null) }
            a.listFolders(folder.fid).onSuccess { list ->
                _state.update {
                    it.copy(
                        browsing = false,
                        path = cur.path + DirCrumb(folder.fid, folder.name),
                        folders = list.sortedWith(compareBy({ !it.isDir }, { it.name })),
                        query = "",
                    )
                }
            }.onFailure { e ->
                _state.update { it.copy(browsing = false, error = e.message ?: "进入目录失败") }
            }
        }
    }

    fun backTo(index: Int) {
        val cur = _state.value
        if (index < 0 || index >= cur.path.size) return
        val a = adapter ?: return
        val target = cur.path[index]
        viewModelScope.launch {
            _state.update { it.copy(browsing = true) }
            a.listFolders(target.fid).onSuccess { list ->
                _state.update {
                    it.copy(
                        browsing = false,
                        path = cur.path.take(index + 1),
                        query = "",
                        folders = list.sortedWith(compareBy({ !it.isDir }, { it.name })),
                    )
                }
            }.onFailure { e ->
                _state.update { it.copy(browsing = false, error = e.message ?: "读取目录失败") }
            }
        }
    }

    fun refresh() {
        val cur = _state.value
        val idx = (cur.path.size - 1).coerceAtLeast(0)
        backTo(idx)
    }

    // ---------------- 规则与参数 ----------------

    /** 步骤跳转（只允许下一步/上一步，不能跳到还没准备数据的预览） */
    fun setStep(step: RenameStep) {
        val cur = _state.value
        val ok = when (step) {
            RenameStep.SELECT -> true
            RenameStep.SETUP -> cur.currentDir != null
            RenameStep.PREVIEW -> cur.plan != null
            RenameStep.DONE -> cur.result != null
        }
        if (ok) _state.update { it.copy(step = step, query = "") }
    }

    fun chooseRule(key: String) = _state.update { it.copy(ruleKey = key) }

    /** 「tmdb id」是个开关：只影响文件名里要不要带「剧名 tmdb-12345」 */
    fun toggleTmdbId() {
        val cur = _state.value
        if (!cur.canUseTmdbId) {
            _state.update { it.copy(error = "先匹配 TMDB，再打开 tmdb id") }
            return
        }
        _state.update { it.copy(useTmdbId = !it.useTmdbId) }
    }

    fun setShowName(text: String) = _state.update { it.copy(showName = text) }

    fun setSeasonMode(mode: SeasonMode) {
        _state.update {
            when (mode) {
                SeasonMode.SINGLE -> it.copy(seasonMode = mode, showSeasonInput = true, seasonInput = it.seasonNumber.toString())
                else -> it.copy(seasonMode = mode, showSeasonInput = false)
            }
        }
    }

    fun dismissSeasonInput() = _state.update { it.copy(showSeasonInput = false) }

    fun setSeasonInput(text: String) = _state.update { it.copy(seasonInput = text.filter { c -> c.isDigit() }.take(3)) }

    /** 确认季数：0 明确不让过（特别版不在这条工具里做） */
    fun confirmSeasonInput() {
        val n = _state.value.seasonInput.toIntOrNull()
        if (n == null || n < 1) {
            _state.update { it.copy(error = "季数要填 1 以上的数字") }
            return
        }
        _state.update {
            it.copy(seasonMode = SeasonMode.SINGLE, seasonNumber = n, showSeasonInput = false, error = null)
        }
    }

    // ---------------- TMDB 匹配 ----------------

    /** 搜索框点了就开弹窗；带着当前剧名直接搜一次，省得再手打 */
    fun openTmdb() {
        val title = cleanDefaultTitle(_state.value.showName)
        _state.update { it.copy(showTmdb = true, tmdbError = null) }
        searchTmdb(title)
    }

    fun closeTmdb() = _state.update { it.copy(showTmdb = false, tmdbSearching = false) }

    fun searchTmdb(query: String) {
        val q = query.trim()
        if (q.isBlank()) {
            _state.update { it.copy(tmdbError = "先填个剧名再搜", tmdbResults = null) }
            return
        }
        val store = tmdbStore
        if (store == null) {
            _state.update { it.copy(tmdbError = "TMDB 不可用") }
            return
        }
        val credential = store.loadCredential()
        if (credential.isNullOrBlank()) {
            _state.update { it.copy(tmdbError = "还没配置 TMDB，请先到设置页填写凭证") }
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(tmdbSearching = true, tmdbError = null) }
            TmdbClient(credential, store.loadBaseUrl()).searchTv(q)
                .onSuccess { list ->
                    _state.update { it.copy(tmdbSearching = false, tmdbResults = list) }
                }
                .onFailure { e ->
                    _state.update {
                        it.copy(tmdbSearching = false, tmdbResults = null, tmdbError = e.message ?: "搜索失败")
                    }
                }
        }
    }

    /** 选中一条：剧名换成 TMDB 官方名，再把这部剧的季列表取回来给「季度」用 */
    fun pickTmdb(item: TmdbSearchItem) {
        _state.update {
            it.copy(
                showName = item.title(),
                tmdbId = item.id.toString(),
                tmdbTitle = item.title(),
                showTmdb = false,
                tmdbError = null,
            )
        }
        val store = tmdbStore ?: return
        val credential = store.loadCredential() ?: return
        viewModelScope.launch {
            val info = TmdbClient(credential, store.loadBaseUrl()).fetchTv(item.id).getOrNull() ?: return@launch
            val seasons = info.seasons.filter { s -> s.seasonNumber >= 1 }
                .sortedBy { s -> s.seasonNumber }
            val season = _state.value.seasonOverride ?: (_state.value.seasonNumber)
            val count = seasons.firstOrNull { s -> s.seasonNumber == season }?.episodeCount ?: 0
            _state.update {
                it.copy(
                    tmdbSeasons = seasons.map { s -> s.seasonNumber },
                    tmdbEpisodeHint = if (seasons.isEmpty()) "" else buildString {
                        append("TMDB：共 ${seasons.size} 季")
                        if (count > 0) append("，S%02d 共 %d 集".format(season, count))
                    },
                    // 只有一季就直接替用户选上，省一次点击
                    seasonNumber = if (it.seasonMode == SeasonMode.FLAT && seasons.size == 1) {
                        seasons.first().seasonNumber
                    } else it.seasonNumber,
                )
            }
        }
    }

    fun clearTmdb() = _state.update {
        it.copy(
            tmdbId = "",
            tmdbTitle = "",
            tmdbSeasons = emptyList(),
            tmdbEpisodeHint = "",
            tmdbError = null,
            useTmdbId = false,
        )
    }

    // ---------------- 预览 ----------------

    fun buildPlan() {
        val cur = _state.value
        val rule = cur.rule ?: run {
            _state.update { it.copy(error = "内置的「通用视频命名」规则不可用，请到设置里启用") }
            return
        }
        val dir = cur.currentDir ?: run {
            _state.update { it.copy(error = "请先选择一个目录") }
            return
        }
        if (cur.showName.isBlank()) {
            _state.update { it.copy(error = "请填写剧名（规则里的 {TASKNAME} 用它）") }
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(planning = true, error = null, phase = "扫描目录") }
            val a = adapter
            if (a == null) {
                _state.update { it.copy(planning = false, error = "网盘未就绪") }
                return@launch
            }
            // 文件名里只放剧名（年份）；tmdb id 只进文件夹名，见 folderTargetName
            val nameForRule = cur.fileShowName
            runCatching {
                val core = RenameCore(a, rule)
                core.plan(
                    rootFid = dir.fid,
                    // 路径上除根之外的名字都带上，季号才能从「Season 3」这类目录名读出来
                    rootDirNames = cur.path.drop(1).map { it.name },
                    showName = nameForRule,
                    seasonOverride = cur.seasonOverride,
                    folderOldName = dir.name,
                    folderNewName = cur.folderTargetName,
                    onPhase = { p -> _state.update { it.copy(phase = p) } },
                )
            }.onSuccess { plan ->
                _state.update {
                    it.copy(
                        planning = false,
                        phase = "",
                        step = RenameStep.PREVIEW,
                        plan = plan,
                        // 默认全选可改项，用户再取消
                        selected = plan.willRename.map { p -> p.file.fid }.toSet(),
                    )
                }
            }.onFailure { e ->
                _state.update { it.copy(planning = false, phase = "", error = e.message ?: "扫描失败") }
            }
        }
    }

    fun toggle(fid: String) {
        _state.update {
            val sel = it.selected.toMutableSet()
            if (!sel.add(fid)) sel.remove(fid)
            it.copy(selected = sel)
        }
    }

    fun toggleAll() {
        _state.update {
            val all = it.plan?.willRename?.map { p -> p.file.fid }?.toSet() ?: emptySet()
            it.copy(selected = if (it.selected.size == all.size) emptySet() else all)
        }
    }

    // ---------------- 执行 / 撤销 ----------------

    fun execute() {
        val cur = _state.value
        val plan = cur.plan ?: return
        val a = adapter ?: return
        if (cur.selected.isEmpty() && plan.folderRename?.status != RenameCore.PlanStatus.WILL_RENAME) {
            _state.update { it.copy(error = "没有勾选任何文件") }
            return
        }
        if (cur.selected.isEmpty() && cur.folderTargetName.isBlank()) {
            _state.update { it.copy(error = "没有勾选任何文件") }
            return
        }
        val rule = cur.rule ?: return
        viewModelScope.launch {
            _state.update {
                it.copy(executing = true, error = null, phase = "开始改名", done = 0, total = cur.selected.size)
            }
            val core = RenameCore(a, rule)
            val result = runCatching { core.execute(plan, cur.selected) { done, total ->
                _state.update { s -> s.copy(done = done, total = total, phase = "改名 $done/$total") }
            } }.getOrElse { e ->
                _state.update { s -> s.copy(executing = false, error = e.message ?: "改名失败") }
                return@launch
            }
            _state.update {
                val newFolder = plan.folderRename?.takeIf { f -> f.status == RenameCore.PlanStatus.WILL_RENAME }
                    ?.takeIf { f -> result.renamed.any { r -> r.fid == f.fid } }
                val newPath = if (newFolder != null && it.path.isNotEmpty()) {
                    it.path.dropLast(1) + it.path.last().copy(name = newFolder.newName)
                } else {
                    it.path
                }
                it.copy(
                    path = newPath,
                    executing = false,
                    step = RenameStep.DONE,
                    phase = "",
                    result = result,
                    undo = (it.undo + result.renamed.map { r -> r.fid to r.oldName }).distinctBy { p -> p.first },
                    message = if (result.failures.isEmpty()) null else result.failures.first(),
                )
            }
        }
    }

    /** 撤销本次（只撤销这个会话里改过的，按倒序把名字改回去） */
    fun undoAll() {
        val cur = _state.value
        val a = adapter ?: return
        if (cur.undo.isEmpty()) return
        viewModelScope.launch {
            _state.update { it.copy(executing = true, phase = "撤销中") }
            val rule = cur.rule ?: cur.rules.firstOrNull()
            val core = if (rule != null) RenameCore(a, rule) else null
            var failed = 0
            cur.undo.asReversed().forEach { (fid, oldName) ->
                val reason = core?.renameRaw(fid, oldName)
                if (reason != null) failed++
            }
            _state.update {
                it.copy(
                    executing = false,
                    undo = if (failed == 0) emptyList() else it.undo,
                    message = if (failed == 0) "已撤销 ${cur.undo.size} 项改名" else "撤销有 $failed 项失败",
                )
            }
        }
    }

    /** 回到第一步，方便接着处理另一个目录 */
    fun restart() {
        val cur = _state.value
        _state.update {
            it.copy(
                step = RenameStep.SELECT,
                plan = null,
                result = null,
                selected = emptySet(),
                undo = emptyList(),
                message = null,
                error = null,
            )
        }
        // 顺手刷新当前目录，避免还显示改名前的列表
        if (cur.path.isNotEmpty()) backTo(cur.path.size - 1)
    }

    fun back(): Boolean {
        val cur = _state.value
        return when {
            // 二级页先退出来，不能一步跳回任务页
            cur.picking -> {
                cancelPick()
                true
            }
            cur.step == RenameStep.PREVIEW -> {
                _state.update { it.copy(step = RenameStep.SETUP, plan = null, selected = emptySet()) }
                true
            }
            cur.step == RenameStep.SETUP -> {
                _state.update { it.copy(step = RenameStep.SELECT) }
                true
            }
            cur.step == RenameStep.DONE -> {
                restart()
                true
            }
            cur.path.size > 1 -> {
                backTo(cur.path.size - 2)
                true
            }
            else -> false
        }
    }

    fun clearError() = _state.update { it.copy(error = null) }

    fun clearMessage() = _state.update { it.copy(message = null) }

    private suspend fun ensureAdapter(type: DriveType): CloudDriveAdapter? {
        adapter?.let { return it }
        return DriveSession.ensure(type, credentialStore).fold(
            onSuccess = { adapter = it; it },
            onFailure = { e ->
                _state.update { s -> s.copy(error = e.message ?: "登录已失效，请到设置里重新登录") }
                null
            },
        )
    }
}