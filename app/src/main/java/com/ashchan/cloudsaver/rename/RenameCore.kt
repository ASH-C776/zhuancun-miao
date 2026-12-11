package com.ashchan.cloudsaver.rename

import com.ashchan.cloudsaver.core.adapter.CloudDriveAdapter
import com.ashchan.cloudsaver.core.model.DriveFile
import com.ashchan.cloudsaver.core.model.RenameRule
import com.ashchan.cloudsaver.core.model.VideoTypes
import com.ashchan.cloudsaver.data.SeasonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * 目录改名的业务核心：扫描 → 算新名 → 冲突预判 → 执行。
 *
 * 从 [com.ashchan.cloudsaver.transfer.RenamePass] 抽出来，两边共用：
 * - 任务侧（RenamePass）把 TaskEntity 翻译成参数后调用它，行为与 v0.16.4 一致；
 * - 工具侧（文件页）由用户选目录、规则、剧名后调用它。
 *
 * 硬边界（与任务改名口径一致）：
 * - 只改文件名，不移动、不新建、不删除任何文件或目录；
 * - 不改目录名（季号以文件所在目录名为准）；
 * - 目标名已被别的文件占用 → 记冲突跳过，不覆盖；
 * - 解析不出集号 → 跳过不猜；
 * - 同一批里两个文件算出同一个新名 → 全部记冲突。
 */
class RenameCore(
    private val adapter: CloudDriveAdapter,
    private val rule: RenameRule,
) {

    enum class PlanStatus {
        /** 可改，默认勾选 */
        WILL_RENAME,

        /** 新旧同名，无需处理 */
        ALREADY_OK,

        /** 目标名被占用 / 同批撞名 */
        CONFLICT,

        /** 解析不出集号 */
        NO_EPISODE,

        /** 规则没命中 */
        NO_RULE,

        /** 占位符解析失败（如缺剧名、缺扩展名） */
        UNRESOLVED,
    }

    data class PlannedFile(
        val dirFid: String,
        val dirNames: List<String>,
        val file: DriveFile,
        val newName: String?,
        val status: PlanStatus,
        val note: String? = null,
    )

    data class Plan(
        val rootFid: String,
        val entries: List<PlannedFile>,
        val skippedNoEpisode: Int,
        val skippedNoRuleMatch: Int,
        /** 选中的那个文件夹本身要不要改名（剧名 (年份) [tmdb-123]） */
        val folderRename: PlannedFolder? = null,
    ) {
        val willRename: List<PlannedFile>
            get() = entries.filter { it.status == PlanStatus.WILL_RENAME && it.newName != null }

        fun count(status: PlanStatus): Int = entries.count { it.status == status }
    }

    /** 文件夹改名：只改选中目录自身，不动层级 */
    data class PlannedFolder(
        val fid: String,
        val oldName: String,
        val newName: String,
        val status: PlanStatus,
        val note: String? = null,
    )

    data class RenamedItem(val fid: String, val oldName: String, val newName: String)

    data class ExecResult(
        val renamed: List<RenamedItem>,
        val failures: List<String>,
    ) {
        /** 供「撤销本次」使用：fid → 原文件名 */
        val undoList: List<Pair<String, String>>
            get() = renamed.map { it.fid to it.oldName }
    }

    private data class Entry(
        val dirFid: String,
        val dirNames: List<String>,
        val season: Int,
        val file: DriveFile,
    )

    private val engine = RenameEngine()

    /**
     * 递归扫描 + 算新名，不落地任何改名。
     *
     * @param rootFid 起始目录 fid
     * @param rootDirNames 起始目录自身的名字链（从根到该目录），用于推导季号
     * @param showName `{TASKNAME}` 的取值（工具里是「剧名」输入框）
     * @param seasonOverride 指定季（非 null 时所有文件统一用这一季）；null = 按目录名自动识别
     * @param folderOldName 选中目录现在的名字（用于算文件夹改名）
     * @param folderNewName 选中目录的目标名（「剧名 (年份)」，开了 tmdb id 就再接「 tmdb-12345」）
     */
    suspend fun plan(
        rootFid: String,
        rootDirNames: List<String> = emptyList(),
        showName: String,
        seasonOverride: Int? = null,
        maxDepth: Int = DEFAULT_MAX_DEPTH,
        folderOldName: String? = null,
        folderNewName: String? = null,
        onPhase: (String) -> Unit = {},
    ): Plan {
        onPhase("扫描目录")
        val raw = mutableListOf<Entry>()
        collect(rootFid, rootDirNames, raw, depth = 0, maxDepth = maxDepth)

        val folder = folderPlan(rootFid, folderOldName, folderNewName)

        onPhase("识别集号 ${raw.size}")
        if (raw.isEmpty()) return Plan(rootFid, emptyList(), 0, 0, folder)

        val draft = mutableListOf<PlannedFile>()
        var noEpisode = 0
        var noRule = 0

        // 按目录分组：补零宽度按该目录的最大集号决定（与转存时一致）
        raw.groupBy { it.dirFid }.forEach { (_, list) ->
            val width = list.mapNotNull { episodeOf(it.file.name) }
                .maxOrNull()?.toString()?.length?.coerceAtLeast(2) ?: 2

            list.forEach { entry ->
                val ep = episodeOf(entry.file.name)
                if (ep == null) {
                    noEpisode++
                    draft += PlannedFile(
                        dirFid = entry.dirFid,
                        dirNames = entry.dirNames,
                        file = entry.file,
                        newName = null,
                        status = PlanStatus.NO_EPISODE,
                        note = "识别不到集号",
                    )
                    return@forEach
                }
                val season = seasonOverride ?: entry.season.takeIf { it >= 0 } ?: 1
                val applied = applyOne(entry.file.name, season, width, showName)
                if (applied.status == PlanStatus.NO_RULE) noRule++
                draft += PlannedFile(
                    dirFid = entry.dirFid,
                    dirNames = entry.dirNames,
                    file = entry.file,
                    newName = applied.newName,
                    status = applied.status,
                    note = applied.note,
                )
            }
        }

        // 冲突预判：目标名已存在，或同一目录内两个文件撞同一新名
        val existing = mutableMapOf<String, MutableSet<String>>()
        raw.forEach { e -> existing.getOrPut(e.dirFid) { mutableSetOf() } += e.file.name }

        // 本轮会被改掉的原名：放行「整体移位」式改名（01→02、02→03 这类不该被判冲突）
        val plannedAway = mutableMapOf<String, MutableSet<String>>()
        draft.filter { it.status == PlanStatus.WILL_RENAME }
            .forEach { plannedAway.getOrPut(it.dirFid) { mutableSetOf() } += it.file.name }

        val plannedNames = mutableMapOf<String, MutableSet<String>>()
        val resolved = draft.map { item ->
            if (item.status != PlanStatus.WILL_RENAME) return@map item
            val newName = item.newName ?: return@map item.copy(status = PlanStatus.UNRESOLVED)

            val used = existing[item.dirFid].orEmpty()
            val movingAway = plannedAway[item.dirFid].orEmpty()
            if (newName in used && newName !in movingAway) {
                return@map item.copy(status = PlanStatus.CONFLICT, note = "目标名已存在")
            }
            val bucket = plannedNames.getOrPut(item.dirFid) { mutableSetOf() }
            if (!bucket.add(newName)) {
                return@map item.copy(status = PlanStatus.CONFLICT, note = "同集撞名")
            }
            item
        }

        return Plan(
            rootFid = rootFid,
            entries = resolved,
            skippedNoEpisode = noEpisode,
            skippedNoRuleMatch = noRule,
            folderRename = folder,
        )
    }

    /** 文件夹改名预判：同名 / 空名都当「已经是目标名」，不产生改动 */
    private fun folderPlan(fid: String, oldName: String?, newName: String?): PlannedFolder? {
        if (oldName.isNullOrBlank() || newName.isNullOrBlank()) return null
        val target = newName.trim().replace(Regex("[/\\\\:*?\"<>|]"), "_")
        if (target.isBlank()) return null
        return if (target == oldName) {
            PlannedFolder(fid, oldName, target, PlanStatus.ALREADY_OK, "已经是目标名")
        } else {
            PlannedFolder(fid, oldName, target, PlanStatus.WILL_RENAME)
        }
    }

    /** 执行选中条目；[onlyFids] 为 null 表示执行全部可改项 */
    suspend fun execute(
        plan: Plan,
        onlyFids: Set<String>? = null,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): ExecResult {
        val todo = plan.entries.filter {
            it.status == PlanStatus.WILL_RENAME && it.newName != null &&
                (onlyFids == null || it.file.fid in onlyFids)
        }
        if (todo.isEmpty() && plan.folderRename?.status != PlanStatus.WILL_RENAME) {
            return ExecResult(emptyList(), emptyList())
        }

        val renamed = java.util.Collections.synchronizedList(mutableListOf<RenamedItem>())
        val failures = java.util.Collections.synchronizedList(mutableListOf<String>())
        val total = todo.size

        // 先把文件改完，最后再改文件夹名：文件按 fid 操作，与文件夹名字无关
        if (plan.folderRename?.status == PlanStatus.WILL_RENAME) {
            val folder = plan.folderRename
            val reason = renameRaw(folder.fid, folder.newName)
            if (reason == null) {
                renamed += RenamedItem(folder.fid, folder.oldName, folder.newName)
            } else {
                failures += "文件夹改名失败：${folder.oldName} → ${folder.newName}（$reason）"
            }
        }
        if (todo.isEmpty()) return ExecResult(renamed.toList(), failures.toList())
        val done = java.util.concurrent.atomic.AtomicInteger(0)

        coroutineScope {
            val slots = Semaphore(CONCURRENCY)
            todo.map { item ->
                async(Dispatchers.IO) {
                    slots.withPermit {
                        val reason = renameRaw(item.file.fid, item.newName!!)
                        if (reason == null) {
                            renamed += RenamedItem(item.file.fid, item.file.name, item.newName)
                        } else {
                            failures += "改名失败：${item.file.name} → ${item.newName}（$reason）"
                        }
                        onProgress(done.incrementAndGet(), total)
                    }
                }
            }.awaitAll()
        }
        return ExecResult(renamed.toList(), failures.toList())
    }

    /** 直接改单个文件的名字（撤销时也走这里）；成功返回 null，失败返回原因 */
    suspend fun renameRaw(fid: String, newName: String): String? {
        var reason: String? = "改名请求异常"
        var attempt = 0
        while (attempt < ATTEMPTS) {
            val result = runCatching { adapter.renameFile(fid, newName) }.getOrNull()
            if (result?.isSuccess == true) return null
            reason = result?.exceptionOrNull()?.message ?: "改名请求异常（$newName）"
            attempt++
            if (attempt < ATTEMPTS) {
                val wait = if (isThrottled(reason.orEmpty())) THROTTLE_DELAY_MS * attempt else RETRY_DELAY_MS * attempt
                delay(wait)
            }
        }
        return reason
    }

    // ---------------- 内部 --------------

    private data class Applied(val newName: String?, val status: PlanStatus, val note: String? = null)

    private fun applyOne(fileName: String, season: Int, epWidth: Int, showName: String): Applied {
        // 规则是否命中（applyRule 不暴露匹配状态，先用同一个正则判断）
        val matched = runCatching {
            java.util.regex.Pattern.compile(rule.pattern, java.util.regex.Pattern.CASE_INSENSITIVE)
                .matcher(fileName).find()
        }.getOrDefault(false)
        if (!matched) return Applied(null, PlanStatus.NO_RULE, "规则不匹配")

        // 季号以所在目录为准：把 {SXX} 提前替换掉，避免文件名里的季号和目录不一致时改错
        val replace = rule.replace.replace("{SXX}", "S%02d".format(season))
        val applied = engine.applyRule(
            rule = rule.copy(replace = replace),
            fileName = fileName,
            taskName = showName,
            epWidth = epWidth,
        )
        if (applied.unresolvedPlaceholders.isNotEmpty()) {
            return Applied(null, PlanStatus.UNRESOLVED, "缺 ${applied.unresolvedPlaceholders.joinToString(" ")}")
        }
        val newName = applied.newName.trim()
        if (newName.isEmpty() || newName.contains('/')) {
            return Applied(null, PlanStatus.UNRESOLVED, "新名为空或含非法字符")
        }
        return Applied(newName, if (newName == fileName) PlanStatus.ALREADY_OK else PlanStatus.WILL_RENAME)
    }

    private fun episodeOf(fileName: String): Int? = FileNameContext(fileName).episodeRaw?.toIntOrNull()

    /** 递归收集视频文件；超过 [maxDepth] 的目录保留不展开 */
    private suspend fun collect(
        dirFid: String,
        dirNames: List<String>,
        out: MutableList<Entry>,
        depth: Int,
        maxDepth: Int,
    ) {
        val items = adapter.listFiles(dirFid).getOrNull() ?: return
        val season = SeasonParser.parse(dirNames.lastOrNull().orEmpty())
            ?: dirNames.mapNotNull { SeasonParser.parse(it) }.lastOrNull()
            ?: -2

        items.filter { !it.isDir && VideoTypes.isVideoLike(it.name) }.forEach {
            out += Entry(dirFid, dirNames, season, it)
        }
        if (depth >= maxDepth) return
        items.filter { it.isDir }.forEach { child ->
            collect(child.fid, dirNames + child.name, out, depth + 1, maxDepth)
        }
    }

    private fun isThrottled(message: String): Boolean =
        message.contains("频繁") || message.contains("127") || message.contains("rate", true)

    companion object {
        const val DEFAULT_MAX_DEPTH = 3
        private const val CONCURRENCY = 2
        private const val ATTEMPTS = 4
        private const val RETRY_DELAY_MS = 1000L
        private const val THROTTLE_DELAY_MS = 2500L
    }
}