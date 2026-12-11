package com.ashchan.cloudsaver.ui.tools

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ashchan.cloudsaver.core.adapter.CloudDriveAdapter
import com.ashchan.cloudsaver.core.model.DriveFile
import com.ashchan.cloudsaver.core.model.DriveType
import com.ashchan.cloudsaver.core.model.RenameRule
import com.ashchan.cloudsaver.core.model.RuleMode
import com.ashchan.cloudsaver.drive.DriveSession
import com.ashchan.cloudsaver.rename.RenameCore
import com.ashchan.cloudsaver.storage.CredentialStore
import com.ashchan.cloudsaver.storage.RuleStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 文件页的四步 */
enum class RenameStep { SELECT, SETUP, PREVIEW, DONE }

/** 目录路径上的一节（root = 网盘根目录，不可参与改名） */
data class DirCrumb(val fid: String, val name: String, val isRoot: Boolean = false)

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
        val fixedSeason: Int? = null,      // null = 按目录名自动识别
        val seasonText: String = "自动",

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
    ) {
        val currentDir: DirCrumb? get() = path.lastOrNull()
        val rule: RenameRule? get() = rules.firstOrNull { it.key == ruleKey }
        val canNext: Boolean get() = currentDir != null && !browsing
        val selectableCount: Int get() = plan?.willRename?.size ?: 0
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private var adapter: CloudDriveAdapter? = null

    init {
        val rules = ruleStore.loadRules().filter { it.enabled && it.mode == RuleMode.RENAME }
        val drives = DriveType.entries.filter {
            credentialStore.loadCredential(it)?.isNotBlank() == true
        }
        _state.update {
            it.copy(rules = rules, ruleKey = rules.firstOrNull()?.key ?: "", drives = drives, drive = drives.firstOrNull())
        }
        drives.firstOrNull()?.let { loadRoot(it) }
    }

    // ---------------- 目录浏览 ----------------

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
                        // 进目录顺便把剧名默认填成目录名，少打一次字
                        showName = it.showName.ifBlank { folder.name },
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
        if (ok) _state.update { it.copy(step = step) }
    }

    fun chooseRule(key: String) = _state.update { it.copy(ruleKey = key) }

    fun setShowName(text: String) = _state.update { it.copy(showName = text) }

    fun setSeason(mode: String) {
        _state.update {
            when (mode) {
                "自动" -> it.copy(seasonText = "自动", fixedSeason = null)
                else -> it.copy(seasonText = mode, fixedSeason = mode.filter { c -> c.isDigit() }.toIntOrNull() ?: 1)
            }
        }
    }

    // ---------------- 预览 ----------------

    fun buildPlan() {
        val cur = _state.value
        val rule = cur.rule ?: run {
            _state.update { it.copy(error = "请先选一条命名规则") }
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
            runCatching {
                val core = RenameCore(a, rule)
                core.plan(
                    rootFid = dir.fid,
                    // 路径上除根之外的名字都带上，季号才能从「Season 3」这类目录名读出来
                    rootDirNames = cur.path.drop(1).map { it.name },
                    showName = cur.showName.trim(),
                    seasonOverride = cur.fixedSeason,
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
        if (cur.selected.isEmpty()) {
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
                it.copy(
                    executing = false,
                    step = RenameStep.DONE,
                    phase = "",
                    result = result,
                    undo = (it.undo + result.undoList).distinctBy { p -> p.first },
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