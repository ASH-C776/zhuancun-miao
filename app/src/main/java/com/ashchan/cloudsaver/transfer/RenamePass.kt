package com.ashchan.cloudsaver.transfer

import com.ashchan.cloudsaver.core.model.DriveType
import com.ashchan.cloudsaver.data.TaskRepository
import com.ashchan.cloudsaver.data.db.RunRecordEntity
import com.ashchan.cloudsaver.data.db.TaskEntity
import com.ashchan.cloudsaver.drive.DriveSession
import com.ashchan.cloudsaver.rename.RenameCore
import com.ashchan.cloudsaver.storage.CredentialStore
import com.ashchan.cloudsaver.storage.RuleStore

/**
 * 统一重命名：只对**任务已转存目录里**的文件重跑命名规则。
 *
 * 硬边界（用户口径）：
 * - 只改文件名，**绝不移动文件、不新建目录、不改变层级**；
 * - 目录名一律不动（季号以文件所在目录为准）；
 * - 目标名已被别的文件占用 → 记冲突，跳过（不覆盖）；
 * - 解析不出集号的 → 跳过并计数（不猜）；
 * - 同一批里两个文件算出同一个新名 → 全部记冲突，避免一季的文件撞成一个名字。
 *
 * 与 [TreeSyncEngine] 的区别：那边是「转存 + 改名」一条链，这里只做后者，
 * 因此可以独立于转存重跑，修复「转存完了但改名被中断」的残留。
 *
 * 真正的扫描 / 算名 / 冲突 / 执行逻辑在 [RenameCore]：这里只负责把任务翻译成参数并写运行日志。
 */
class RenamePass(
    private val repo: TaskRepository,
    private val credentialStore: CredentialStore,
    private val ruleStore: RuleStore? = null,
) {

    data class Result(
        val scanned: Int,
        val renamed: Int,
        val alreadyOk: Int,
        val conflicts: Int,
        val failed: Int,
        val skipped: Int,
        val failures: List<String>,
        val notes: List<String>,
        /** 整体是否成功（没有失败项，且不是因为前置条件缺失直接退出） */
        val ok: Boolean,
    )

    /**
     * @return 是否整体成功（没有任何改名失败）；扫描/规则层面的硬错误会抛异常给调用方
     */
    suspend fun run(
        task: TaskEntity,
        onPhase: (String) -> Unit = {},
    ): Result {
        val startedAt = System.currentTimeMillis()
        val key = task.ruleKey.trim()
        if (key.isEmpty()) {
            return finish(task, startedAt, "任务没有设置命名规则，无需规范化")
        }
        val store = ruleStore ?: return finish(task, startedAt, "读不到命名规则")
        val rule = store.loadRules().firstOrNull { it.key == key && it.enabled }
            ?: return finish(task, startedAt, "命名规则「$key」不存在或已停用")

        val drive = DriveType.fromName(task.driveType) ?: return finish(task, startedAt, "未知网盘类型：${task.driveType}")
        val adapter = DriveSession.ensure(drive, credentialStore)
            .getOrElse { return finish(task, startedAt, it.message ?: "登录已失效") }
        if (adapter is com.ashchan.cloudsaver.drive.guangya.GuangYaAdapter) {
            // access_token 每轮会轮换，回写避免下次掉线
            runCatching { credentialStore.saveCredential(DriveType.GUANGYA, adapter.currentCredential()) }
        }

        onPhase("扫描目录")
        val baseFid = task.saveFid.ifBlank { "0" }
        val folderName = taskNameOf(task)
        val baseItems = adapter.listFiles(baseFid).getOrThrow()
        val nameFid = baseItems.firstOrNull { it.isDir && it.name == folderName }?.fid
            ?: throw IllegalStateException("找不到任务目录「$folderName」，可能已被移动或删除")

        // 本次要扫的根目录：指定季只扫该季；多季/平铺从剧名根目录递归
        val rootFid: String
        val rootNames: List<String>
        val seasonOverride: Int?
        when {
            task.seasonNo == TaskEntity.SEASON_MULTI -> {
                rootFid = nameFid
                rootNames = emptyList()
                seasonOverride = null
            }
            task.seasonNo >= TaskEntity.SEASON_SPECIALS -> {
                val seasonName = "Season ${task.seasonNo}"
                val seasonFid = adapter.listFiles(nameFid).getOrNull().orEmpty()
                    .firstOrNull { it.isDir && it.name == seasonName }?.fid
                    ?: throw IllegalStateException("找不到季目录「$seasonName」")
                rootFid = seasonFid
                rootNames = listOf(seasonName)
                seasonOverride = task.seasonNo
            }
            else -> {
                rootFid = nameFid
                rootNames = emptyList()
                seasonOverride = null
            }
        }

        val core = RenameCore(adapter, rule)
        val plan = core.plan(
            rootFid = rootFid,
            rootDirNames = rootNames,
            showName = task.name,
            seasonOverride = seasonOverride,
            onPhase = onPhase,
        )
        val scanned = plan.entries.size
        if (scanned == 0) return finish(task, startedAt, "目录里没有视频文件", scanned = 0)

        val exec = core.execute(plan) { done, total -> onPhase("重命名 $done/$total") }

        val alreadyOk = plan.count(RenameCore.PlanStatus.ALREADY_OK)
        val conflicts = plan.count(RenameCore.PlanStatus.CONFLICT)
        val unresolved = plan.count(RenameCore.PlanStatus.UNRESOLVED)
        val skipped = plan.skippedNoEpisode + plan.skippedNoRuleMatch + unresolved

        val conflictNotes = plan.entries
            .filter { it.status == RenameCore.PlanStatus.CONFLICT }
            .take(5)
            .map { "${it.file.name} → ${it.newName}（${it.note ?: "冲突"}）" }

        onPhase("收尾")
        val notes = mutableListOf<String>()
        notes += "检查 $scanned 个 · 改名 ${exec.renamed.size} · 已正确 $alreadyOk · 冲突 $conflicts · 失败 ${exec.failures.size}" +
            (if (plan.skippedNoEpisode > 0) " · 无法识别 ${plan.skippedNoEpisode}" else "") +
            (if (plan.skippedNoRuleMatch > 0) " · 规则不匹配 ${plan.skippedNoRuleMatch}" else "")
        notes += conflictNotes

        return finish(
            task = task,
            startedAt = startedAt,
            message = "",
            scanned = scanned,
            renamed = exec.renamed.size,
            alreadyOk = alreadyOk,
            conflicts = conflicts,
            failed = exec.failures.size,
            skipped = skipped,
            failures = exec.failures,
            notes = notes,
        )
    }

    // ---------------- 收尾 --------------

    /** 统一落运行日志（trigger = rename），不动任务快照里的集数 */
    private suspend fun finish(
        task: TaskEntity,
        startedAt: Long,
        message: String,
        scanned: Int = 0,
        renamed: Int = 0,
        alreadyOk: Int = 0,
        conflicts: Int = 0,
        failed: Int = 0,
        skipped: Int = 0,
        failures: List<String> = emptyList(),
        notes: List<String> = emptyList(),
    ): Result {
        val allNotes = if (message.isNotBlank()) notes + message else notes
        val report = TreeSyncEngine.Report(
            restoredDirs = 0,
            restoredFiles = 0,
            renamedItems = renamed,
            skippedFiles = alreadyOk + skipped,
            failures = failures,
            explicitOk = message.isBlank() && failures.isEmpty(),
            notes = allNotes,
        )
        repo.finishRun(
            task = task,
            trigger = RunRecordEntity.TRIGGER_RENAME,
            startedAt = startedAt,
            report = report,
            localEpisodes = 0,
            localLastEpisode = 0,
            tmdbLatest = 0,
            tmdbTotal = 0,
            saveSnapshot = false,
        )
        return Result(scanned, renamed, alreadyOk, conflicts, failed, skipped, failures, allNotes, report.ok)
    }

    private fun taskNameOf(task: TaskEntity): String {
        val base = task.name.trim()
        val id = task.tmdbId
        return if (task.folderWithTmdbId && id != null) "$base tmdb-$id" else base
    }
}