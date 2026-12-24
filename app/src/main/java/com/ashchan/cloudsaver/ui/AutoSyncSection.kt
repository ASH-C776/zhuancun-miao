@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.ashchan.cloudsaver.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.work.WorkInfo
import com.ashchan.cloudsaver.notify.AlertPublisher
import com.ashchan.cloudsaver.sync.AutoSyncConfig
import com.ashchan.cloudsaver.sync.AutoSyncPrefs
import com.ashchan.cloudsaver.sync.AutoSyncScheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 自动同步：开关、时间点、排程状态。
 *
 * 拆成两块 UI：
 * - [AutoSyncSettingsCards]：设置主页卡片里的几行（开关 + 时间入口 + 横幅入口），只读摘要；
 * - [AutoSyncSchedulePage]：二级页「定时与排程」，时间点增删与排程状态都在这里。
 *
 * 两块状态都独立读 `auto_sync_prefs`，不碰数据库、不碰其他设置项；
 * 这一段的开关只管「后台自动刷新」，主页圆钮的手动检测不受影响。
 */

/** 设置主页「自动化与通知」卡片内的行（开关 + 入口，不含分区标题） */
@Composable
fun AutoSyncSettingsCards(onOpenSchedule: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { AutoSyncPrefs(context) }

    var enabled by remember { mutableStateOf(prefs.enabled) }
    var slots by remember { mutableStateOf(prefs.slots) }
    var notifyEnabled by remember { mutableStateOf(prefs.notifyEnabled) }

    val notifPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    SettingsSwitchRow(
        title = "自动刷新",
        subtitle = "按设定的时间点在后台检查并转存新集",
        checked = enabled,
        onCheckedChange = { v ->
            enabled = v
            prefs.enabled = v
            if (v) {
                AutoSyncScheduler.rescheduleAll(context)
                if (!AlertPublisher.canNotify(context)) {
                    notifPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                }
            } else {
                AutoSyncScheduler.cancelAll(context)
                prefs.clearState()
            }
        },
    )
    SettingsCardDivider()
    // 时间摘要放副标题，右侧只留箭头：否则 trailing 里的时间串会把标题列挤成竖排
    SettingsNavRow(
        title = "每天刷新时间",
        subtitle = when {
            !enabled -> "自动刷新已关闭"
            slots.isEmpty() -> "还没有设定时间点 · 点击调整"
            else -> slots.joinToString(" · ") + " · 点击调整"
        },
        onClick = onOpenSchedule,
    )
    SettingsCardDivider()
    SettingsSwitchRow(
        title = "跑完发通知",
        subtitle = "只在有新集时提醒，一部剧一条",
        checked = notifyEnabled,
        onCheckedChange = { v ->
            notifyEnabled = v
            prefs.notifyEnabled = v
            if (v && !AlertPublisher.canNotify(context)) {
                notifPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            }
        },
    )
    SettingsCardDivider()
    // HyperOS/MIUI 的「横幅/悬浮」是应用级开关，代码改不了；给一个直达入口，省得在系统设置里翻
    SettingsNavRow(
        title = "横幅/悬浮通知开关",
        onClick = {
            runCatching {
                context.startActivity(
                    android.content.Intent(android.provider.Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                        .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName)
                        .putExtra(
                            android.provider.Settings.EXTRA_CHANNEL_ID,
                            com.ashchan.cloudsaver.notify.Channels.EPISODE_ALERTS,
                        )
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
        },
    )
}

/** 二级页「定时与排程」：开关、时间点胶囊、真实排程状态、最近运行摘要 */
@Composable
fun AutoSyncSchedulePage(onBack: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { AutoSyncPrefs(context) }

    var enabled by remember { mutableStateOf(prefs.enabled) }
    var slots by remember { mutableStateOf(prefs.slots) }
    // 状态卡里「距上次多久 / 下次几点」是随时间变的，用一个计数触发重算
    var rev by remember { mutableIntStateOf(0) }
    // 真实排程状态（null = 还没读出来）：不是算出来的「下次几点」，而是 WorkManager 里到底有没有
    var workStates by remember { mutableStateOf<Map<String, WorkInfo.State>?>(null) }
    val scope = rememberCoroutineScope()

    val notifPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    fun reloadWorkStates() {
        scope.launch {
            workStates = withContext(Dispatchers.IO) {
                runCatching { AutoSyncScheduler.liveSlotStates(context) }.getOrDefault(emptyMap())
            }
        }
    }

    LaunchedEffect(rev, enabled) {
        workStates = withContext(Dispatchers.IO) {
            runCatching { AutoSyncScheduler.liveSlotStates(context) }.getOrDefault(emptyMap())
        }
    }

    fun refresh() {
        slots = prefs.slots
        rev++
    }

    /** 系统时间表盘：选时选分即可，用户不用记 HH:mm 格式、不用打冒号 */
    fun openTimePicker() {
        val now = java.util.Calendar.getInstance()
        android.app.TimePickerDialog(
            context,
            { _, hour, minute ->
                val value = String.format("%02d:%02d", hour, minute)
                val current = prefs.slots
                if (value in current) {
                    android.widget.Toast.makeText(
                        context,
                        "$value 已经添加过了",
                        android.widget.Toast.LENGTH_SHORT,
                    ).show()
                } else {
                    prefs.slots = AutoSyncConfig.normalize((current + value).joinToString(","))
                    AutoSyncScheduler.rescheduleAll(context)
                    refresh()
                }
            },
            now.get(java.util.Calendar.HOUR_OF_DAY),
            now.get(java.util.Calendar.MINUTE),
            true,
        ).show()
    }

    BackHandler { onBack() }

    Scaffold(topBar = { AppTopBar("定时与排程", onBack = onBack) }) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
        ) {
            Spacer(Modifier.height(12.dp))
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                ),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                SettingsSwitchRow(
                    title = "自动刷新",
                    subtitle = "按下面的时间点在后台检查并转存新集",
                    checked = enabled,
                    onCheckedChange = { v ->
                        enabled = v
                        prefs.enabled = v
                        if (v) {
                            AutoSyncScheduler.rescheduleAll(context)
                            if (!AlertPublisher.canNotify(context)) {
                                notifPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                            }
                        } else {
                            AutoSyncScheduler.cancelAll(context)
                            prefs.clearState()
                        }
                        rev++
                    },
                )
            }

            if (!enabled) {
                Text(
                    "自动刷新已关闭，打开后才会按时间点在后台运行。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 16.dp, start = 4.dp),
                )
                Spacer(Modifier.height(24.dp))
            } else {
                Text(
                    "每天刷新",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(start = 4.dp, top = 20.dp, bottom = 4.dp),
                )
                Text(
                    "到点必跑，最多 ${AutoSyncConfig.MAX_SLOTS} 个时间点",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 4.dp, bottom = 8.dp),
                )

                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    slots.forEach { slot ->
                        SlotChip(slot = slot) {
                            prefs.slots = slots - slot
                            AutoSyncScheduler.rescheduleAll(context)
                            refresh()
                        }
                    }
                    if (slots.size < AutoSyncConfig.MAX_SLOTS) {
                        AssistChip(
                            onClick = { openTimePicker() },
                            label = { Text("添加") },
                            leadingIcon = {
                                Icon(
                                    Icons.Filled.Add,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                            },
                            modifier = Modifier.height(40.dp),
                        )
                    }
                }

                Text(
                    "排程状态",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(start = 4.dp, top = 20.dp, bottom = 8.dp),
                )
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                    ),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    ScheduleStateBlock(
                        slots = slots,
                        states = workStates,
                        onRebuild = {
                            if (prefs.running) {
                                android.widget.Toast.makeText(
                                    context,
                                    "正在刷新，等这轮跑完再重建",
                                    android.widget.Toast.LENGTH_SHORT,
                                ).show()
                            } else {
                                AutoSyncScheduler.rescheduleAll(context)
                                refresh()
                                reloadWorkStates()
                            }
                        },
                    )
                }

                Text(
                    "最近运行",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(start = 4.dp, top = 20.dp, bottom = 8.dp),
                )
                StatusCard(prefs = prefs, slots = slots, rev = rev)
            }

            Spacer(Modifier.height(24.dp))
        }
    }
}

/** 时段 chip：点文字不做事，× 才删除，避免手滑改时间 */
@Composable
private fun SlotChip(slot: String, onDelete: () -> Unit) {
    Row(
        Modifier
            .heightIn(min = 40.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.secondaryContainer)
            .padding(start = 14.dp, end = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(slot, style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.width(6.dp))
        Icon(
            Icons.Default.Close,
            contentDescription = "删除 $slot",
            tint = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier
                .size(18.dp)
                .clickable(onClick = onDelete),
        )
    }
}

/**
 * 状态卡：上次 / 最近 24h 次数 / 下次。
 * 数字全部来自 prefs，界面不自己维护一份状态，避免和后台对不上。
 */
@Composable
private fun StatusCard(
    prefs: AutoSyncPrefs,
    slots: List<String>,
    rev: Int,
) {
    val zone = remember { ZoneId.systemDefault() }
    val now = remember(rev) { System.currentTimeMillis() }
    val lastStart = prefs.lastRunStartAt
    val lastNew = prefs.lastRunNew
    val lastOk = prefs.lastRunOk
    val total = prefs.lastRunTotal
    val count24h = prefs.runCount24h(now)
    // 每个时段各自算「下一次」，取最近的；没有时段就是 null
    val next = slots.minOfOrNull { AutoSyncConfig.nextTriggerAt(it, now, zone) }

    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        ),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val lastText = if (lastStart <= 0L) {
                if (total == 0) "还没跑过" else "上次没跑成"
            } else {
                val okText = when {
                    total == 0 -> "没有启用的任务"
                    !lastOk -> "有失败 · $total 个任务"
                    lastNew > 0 -> "新增 $lastNew 集"
                    else -> "没有新集 · $total 个任务"
                }
                val plan = prefs.lastPlanAt
                val planText = if (plan > 0L && plan <= lastStart) {
                    val lateSec = (lastStart - plan) / 1000
                    if (lateSec >= 60) "计划 ${timeText(plan, now, zone)} · 实际晚 ${durationText(lastStart - plan)}"
                    else "计划 ${timeText(plan, now, zone)} · 准点"
                } else {
                    "上次 ${timeText(lastStart, now, zone)}"
                }
                "$planText · $okText"
            }
            Text(lastText, style = MaterialTheme.typography.bodySmall)
            if (prefs.running) {
                Text(
                    "正在自动刷新…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Text(
                "最近 24 小时 $count24h 次",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                next?.let { "下次 ${timeText(it, now, zone)}" } ?: "没有设定时间点",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            // 超过 3 天没跑：多数是系统省电压住了，给一句可读解释
            if (lastStart > 0L && (now - lastStart) > 3L * 24 * 60 * 60 * 1000) {
                Text(
                    "已 ${(now - lastStart) / (24L * 60 * 60 * 1000)} 天未运行 · 可能被系统限制",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

/**
 * 真实排程状态：直接问 WorkManager「这几个时间点现在还排着吗」。
 *
 * 以前这里只写 `AutoSyncConfig.nextTriggerAt(...)`——纯算术，永远显示「下次 09:00」，
 * 即使后台一条 Work 都不剩。定时最坑的不是没跑，而是「没跑但界面看不出来」。
 */
@Composable
private fun ScheduleStateBlock(
    slots: List<String>,
    states: Map<String, WorkInfo.State>?,
    onRebuild: () -> Unit,
) {
    if (slots.isEmpty()) {
        Text(
            "还没有设定时间点，先在上面添加。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(16.dp),
        )
        return
    }
    val missing = states?.let { map ->
        slots.filter {
            val st = map[it]
            st == null || st == WorkInfo.State.CANCELLED || st == WorkInfo.State.FAILED
        }
    } ?: emptyList()

    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            when {
                states == null -> "读取中…"
                missing.isEmpty() -> "${slots.size} 个时间点已排好 · 全部正常"
                else -> "${slots.size - missing.size} 个已排好 · ${missing.size} 个未排上"
            },
            style = MaterialTheme.typography.bodyMedium,
            color = if (missing.isEmpty()) MaterialTheme.colorScheme.onSurface
            else MaterialTheme.colorScheme.error,
        )
        if (missing.isNotEmpty()) {
            Text(
                "${missing.size} 个时间点没有排上，后面的时间到了也不会跑",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(
                onClick = onRebuild,
                contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp),
            ) { Text("重建排程") }
        }
    }
}

/** 今天 / 明天 / 日期，避免状态卡只给一个光秃秃的 HH:mm */
private fun timeText(targetAt: Long, nowAt: Long, zone: ZoneId): String {
    val target = Instant.ofEpochMilli(targetAt).atZone(zone)
    val nowDate = Instant.ofEpochMilli(nowAt).atZone(zone).toLocalDate()
    val day = when {
        target.toLocalDate() == nowDate -> "今天"
        target.toLocalDate() == nowDate.plusDays(1) -> "明天"
        else -> target.format(DateTimeFormatter.ofPattern("MM-dd"))
    }
    return "$day ${target.format(DateTimeFormatter.ofPattern("HH:mm"))}"
}

private fun durationText(millis: Long): String {
    val totalMinutes = (millis / 60_000L).coerceAtLeast(1L)
    val h = totalMinutes / 60
    val m = totalMinutes % 60
    return when {
        h > 0 && m > 0 -> "$h 小时 $m 分"
        h > 0 -> "$h 小时"
        else -> "$m 分"
    }
}
