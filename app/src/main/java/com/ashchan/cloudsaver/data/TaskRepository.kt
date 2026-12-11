package com.ashchan.cloudsaver.data

import com.ashchan.cloudsaver.data.db.AppDatabase
import com.ashchan.cloudsaver.data.db.RunRecordEntity
import com.ashchan.cloudsaver.data.db.SnapshotEntity
import com.ashchan.cloudsaver.data.db.TaskEntity
import com.ashchan.cloudsaver.data.db.TaskSourceEntity
import com.ashchan.cloudsaver.transfer.TreeSyncEngine
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map

/** 卡片数据：任务 + 最新快照（无快照时给默认值，UI 不用判空） */
data class TaskCard(
    val task: TaskEntity,
    val snapshot: SnapshotEntity,
    /** 这个任务配了几个分享链接；> 1 时卡片上标「· N 源」 */
    val sourceCount: Int = 1,
    /** 已判定失效（连续两次没连上）的源数量；> 0 时卡片上标「· N 失效」 */
    val failedSources: Int = 0,
)

/** 一条待落库的源（UI 层解析好链接再交下来，仓库不重复做正则） */
data class SourceDraft(
    val shareUrl: String,
    val shareId: String,
    val passcode: String = "",
)

/**
 * 数据仓库：UI 与 Room 之间唯一的一层。
 *
 * 说明：
 * - 单账号，不存在账号维度，执行时按 task.driveType 取唯一凭证。
 * - 所有写操作都在 IO 线程（Room suspend 自带）。
 */
class TaskRepository(private val db: AppDatabase) {

    private val taskDao = db.taskDao()
    private val snapshotDao = db.snapshotDao()
    private val runDao = db.runRecordDao()
    private val sourceDao = db.taskSourceDao()

    /**
     * 首页卡片流：任务 / 快照 / 源数三路合并。
     * 顺序见 [TaskOrder]：置顶 > 最近真有新集 > id（只影响显示，不动执行顺序）。
     */
    fun observeCards(): Flow<List<TaskCard>> =
        combine(
            taskDao.observeAll(),
            snapshotDao.observeAll(),
            sourceDao.observeAll(),
        ) { tasks, snaps, sources ->
            val byTask = snaps.associateBy { it.taskId }
            val countByTask = sources.groupingBy { it.taskId }.eachCount()
            val failedByTask = sources
                .filter { it.lastStatus == TaskSourceEntity.STATUS_FAIL }
                .groupingBy { it.taskId }
                .eachCount()
            TaskOrder.sort(
                tasks.map { task ->
                    TaskCard(
                        task = task,
                        snapshot = byTask[task.id] ?: SnapshotEntity(taskId = task.id),
                        sourceCount = countByTask[task.id] ?: 1,
                        failedSources = failedByTask[task.id] ?: 0,
                    )
                },
            )
        }

    fun observeRecentRuns(limit: Int = 30): Flow<List<RunRecordEntity>> = runDao.observeRecent(limit)

    /** 清空运行日志 */
    suspend fun clearRuns() = runDao.clearAll()

    suspend fun tasks(): List<TaskEntity> = taskDao.getAll()

    suspend fun enabledTasks(): List<TaskEntity> = taskDao.getEnabled()

    suspend fun task(id: Long): TaskEntity? = taskDao.getById(id)

    suspend fun create(task: TaskEntity): Long = taskDao.insert(task)

    /** 一个任务的全部源（按 position 升序）；老任务恰好只有一行 */
    suspend fun sourcesOf(taskId: Long): List<TaskSourceEntity> = sourceDao.listByTask(taskId)

    /** 执行完一个源回写结论（状态只影响提示，不参与转存判断） */
    suspend fun markSourceStatus(
        taskId: Long,
        position: Int,
        status: String,
        error: String,
    ) = sourceDao.updateStatus(taskId, position, status, error.trim().take(200))

    /**
     * 重写某个任务的源列表（先删后插，顺序即行序）。
     * 同时把第一行镜像回 tasks.shareUrl / shareId / passcode：老代码任何漏改的地方仍能读到主链接。
     */
    suspend fun saveSources(taskId: Long, drafts: List<SourceDraft>, task: TaskEntity) {
        sourceDao.deleteByTask(taskId)
        if (drafts.isEmpty()) return
        sourceDao.insertAll(
            drafts.mapIndexed { index, d ->
                TaskSourceEntity(
                    taskId = taskId,
                    position = index,
                    shareUrl = d.shareUrl,
                    shareId = d.shareId,
                    passcode = d.passcode,
                )
            }
        )
        val first = drafts.first()
        taskDao.update(
            task.copy(
                shareUrl = first.shareUrl,
                shareId = first.shareId,
                passcode = first.passcode,
            )
        )
    }

    suspend fun update(task: TaskEntity) =
        taskDao.update(task.copy(updatedAt = System.currentTimeMillis()))

    suspend fun delete(id: Long) {
        snapshotDao.deleteByTask(id)
        sourceDao.deleteByTask(id)
        taskDao.delete(id)
    }

    suspend fun setEnabled(id: Long, enabled: Boolean) = taskDao.setEnabled(id, enabled)

    suspend fun setPinned(id: Long, pinned: Boolean) = taskDao.setPinned(id, pinned)

    suspend fun snapshotOf(taskId: Long): SnapshotEntity? = snapshotDao.getByTask(taskId)

    suspend fun saveSnapshot(snapshot: SnapshotEntity) = snapshotDao.upsert(snapshot)

    /**
     * 打开 App 的轻量 TMDB 刷新：只改 TMDB 最新集/总集数，以及由此重算的缺口与状态。
     *
     * 不碰本地集数、最后同步时间、失败标记，避免卡片把「刚查了一次 TMDB」
     * 误显示成「刚跑完一轮转存」。任务还没有快照时先建默认行（local=0），
     * 卡片会显示 E— → 最新集，用户自己决定要不要点这张卡刷新。
     */
    suspend fun updateTmdbSnapshot(taskId: Long, latest: Int, total: Int) {
        var old = snapshotDao.getByTask(taskId)
        if (old == null) {
            snapshotDao.insertIfAbsent(SnapshotEntity(taskId = taskId))
            old = snapshotDao.getByTask(taskId)
        }
        if (old == null) return
        snapshotDao.updateTmdbFields(
            taskId = taskId,
            latest = latest,
            total = total,
            missing = SnapshotCalc.missing(old.localEpisodes, latest, total),
            status = SnapshotCalc.status(old.localEpisodes, latest, total, old.addedEpisodes),
        )
    }

    /**
     * 一次执行结束后统一落库：快照 + 执行记录 + 记录裁剪。
     * [report] 为 null 表示执行前就失败（如未登录），此时只写失败记录不动快照。
     */
    suspend fun finishRun(
        task: TaskEntity,
        trigger: String,
        startedAt: Long,
        report: TreeSyncEngine.Report?,
        localEpisodes: Int,
        localLastEpisode: Int,
        tmdbLatest: Int,
        tmdbTotal: Int = 0,
        errorMessage: String = "",
        /** false = 「运行一次」的试跑：只写运行日志，不动任务快照 */
        saveSnapshot: Boolean = true,
    ) {
        val now = System.currentTimeMillis()
        val ok = report?.ok == true
        val msg = when {
            report == null -> errorMessage
            // 一条说明一行：日志卡片里不再把所有补充说明挤成一大段
            report.failures.isNotEmpty() -> (report.failures + report.notes).joinToString("\n")
            else -> report.notes.joinToString("\n")
        }

        if (!saveSnapshot) {
            // 试跑只记日志，卡片保持不动
        } else if (report != null && ok) {
            // 没绑 TMDB（两个集数都是 0）时，「这一轮转进来多少集」靠跟上一份快照比
            // 新增几集统一用本轮真正落盘的新集数（季+集去重，见 Report.newEpisodes）。
            // 旧实现只在没绑 TMDB 时拿盘里集数差，绑了 TMDB 的任务永远显示 0，和运行日志对不上。
            val added = report.newEpisodes
            val old = snapshotDao.getByTask(task.id)
            saveSnapshot(
                SnapshotCalc.build(
                    taskId = task.id,
                    localEpisodes = localEpisodes,
                    localLastEpisode = localLastEpisode,
                    tmdbLatest = tmdbLatest,
                    tmdbTotal = tmdbTotal,
                    addedEpisodes = added,
                    now = now,
                    message = msg,
                ).copy(
                    lastOk = true,
                    // 只有真的转进来新集才推进排序时间；「改名 / 试跑 / 无新集」都保持原值，
                    // 否则一键同步会把 5 部剧的 lastNewAt 一起刷新成同一时刻，排序等于没排
                    lastNewAt = if (added > 0) startedAt else old?.lastNewAt ?: 0L,
                )
            )
        } else {
            // 失败时保留上次成功快照的集数，只更新说明与时间，避免卡片突然变空；
            // lastOk 标记为 false，卡片据此显示红点，而不是当成普通提醒
            val old = snapshotDao.getByTask(task.id)
            snapshotDao.upsert(
                (old ?: SnapshotEntity(taskId = task.id)).copy(
                    lastSyncAt = now,
                    lastMessage = msg.ifBlank { "本次同步失败" },
                    lastOk = false,
                )
            )
        }

        runDao.insert(
            RunRecordEntity(
                taskId = task.id,
                taskName = task.name,
                trigger = trigger,
                startedAt = startedAt,
                finishedAt = now,
                restoredDirs = report?.restoredDirs ?: 0,
                restoredFiles = report?.restoredFiles ?: 0,
                renamedItems = report?.renamedItems ?: 0,
                skippedFiles = report?.skippedFiles ?: 0,
                ok = ok,
                message = msg,
            )
        )
        runDao.trimTo(200)
    }
}
