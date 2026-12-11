package com.ashchan.cloudsaver.ui.tools

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ashchan.cloudsaver.rename.RenameCore
import com.ashchan.cloudsaver.storage.RenameToolPrefs
import com.ashchan.cloudsaver.ui.AppTabBar
import com.ashchan.cloudsaver.ui.MainTab

/**
 * 「文件」页：对网盘里已有目录做批量改名。
 *
 * 单页四步（选目录 → 规则与参数 → 预览 → 结果），状态全在 [RenameToolViewModel]：
 * - 不新建任务、不写运行日志、不动任务数据；
 * - 只改文件名，目录结构完全不动；
 * - 先预览、默认全选但可逐个取消，执行完能一键撤销。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RenameToolScreen(
    viewModel: RenameToolViewModel,
    onSelectTab: (MainTab) -> Unit = {},
    onExit: () -> Unit = {},
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }

    LaunchedEffect(state.error) {
        state.error?.let {
            snackbar.showSnackbar(it)
            viewModel.clearError()
        }
    }
    LaunchedEffect(state.message) {
        state.message?.let {
            snackbar.showSnackbar(it)
            viewModel.clearMessage()
        }
    }
    // 返回键先按步骤回退，退到头才交给外层（回任务页）
    BackHandler { if (!viewModel.back()) onExit() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = if (state.picking) "选择目录" else "文件",
                        fontWeight = FontWeight.SemiBold,
                    )
                },
                navigationIcon = {
                    if (state.picking) {
                        IconButton(onClick = { viewModel.cancelPick() }) {
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "返回",
                                modifier = Modifier.size(24.dp),
                            )
                        }
                    }
                },
                actions = {
                    if (state.step == RenameStep.SELECT && state.picking) {
                        IconButton(onClick = { viewModel.refresh() }, enabled = !state.browsing) {
                            Icon(Icons.Filled.Refresh, contentDescription = "刷新列表", modifier = Modifier.size(24.dp))
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                ),
            )
        },
        bottomBar = {
            AppTabBar(selected = MainTab.FILES, onSelect = onSelectTab)
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize(),
        ) {
            // 二级页是全屏目录选择器，不显示步骤条
            if (!state.picking) StepBar(state.step)
            when (state.step) {
                RenameStep.SELECT -> SelectStep(viewModel, state)
                RenameStep.SETUP -> SetupStep(viewModel, state)
                RenameStep.PREVIEW -> PreviewStep(viewModel, state)
                RenameStep.DONE -> DoneStep(viewModel, state)
            }
        }
    }
}

// ---------------- 步骤条 ----------------

private val STEP_TITLES = listOf("选目录", "规则", "预览")

@Composable
private fun StepBar(step: RenameStep) {
    val current = when (step) {
        RenameStep.SELECT -> 0
        RenameStep.SETUP -> 1
        RenameStep.PREVIEW -> 2
        RenameStep.DONE -> 3
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        STEP_TITLES.forEachIndexed { i, title ->
            val done = i < current
            val active = i == current
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = when {
                    active -> MaterialTheme.colorScheme.primaryContainer
                    done -> MaterialTheme.colorScheme.secondaryContainer
                    else -> MaterialTheme.colorScheme.surfaceContainer
                },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (done) {
                        Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(4.dp))
                    }
                    Text(
                        text = "${i + 1} $title",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (active) MaterialTheme.colorScheme.onPrimaryContainer
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (i < STEP_TITLES.lastIndex) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(1.dp)
                        .background(MaterialTheme.colorScheme.outlineVariant),
                )
            }
        }
    }
}

// ---------------- 第一步：选目录 ----------------

@Composable
private fun SelectStep(viewModel: RenameToolViewModel, state: RenameToolViewModel.State) {
    if (state.picking) {
        DirPickerStep(viewModel, state)
    } else {
        PickedSummaryStep(viewModel, state)
    }
}

/**
 * 首页只显示「选好的目录」，真正的浏览在二级页里做。
 * 这样即使进到没有子文件夹的目录，也有明确的地方点「选这个目录」，不会再出现找不到下一步的问题。
 */
@Composable
private fun PickedSummaryStep(viewModel: RenameToolViewModel, state: RenameToolViewModel.State) {
    Column(Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
        ) {
            SectionTitle("当前目录")
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(14.dp)) {
                    Text(
                        text = state.drive?.displayName ?: "未选择网盘",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = state.pathText,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = if (state.hasTarget) {
                            "该目录下的文件会按规则批量改名"
                        } else {
                            "还没进到具体目录，点下面去选一个剧集文件夹"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
            OutlinedButton(
                onClick = { viewModel.openPicker() },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (state.hasTarget) "重新选择目录" else "选择目录")
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = "只能选到具体文件夹（网盘根目录不支持批量改名）",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        BottomBar {
            Text(
                text = state.currentDir?.name ?: "未选择目录",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Button(
                onClick = { viewModel.setStep(RenameStep.SETUP) },
                enabled = state.canNext,
            ) { Text("下一步") }
        }
    }
}

/** 二级页：全屏目录浏览器，底栏常驻「选这个目录」，空目录也能确认 */
@Composable
private fun DirPickerStep(viewModel: RenameToolViewModel, state: RenameToolViewModel.State) {
    // 时间排序时把修改时间显示出来，否则「按时间排」看不出凭什么排的
    val timeFmt = remember { java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA) }
    Column(Modifier.fillMaxSize()) {
        // 网盘选择（只列已登录的）
        if (state.drives.size > 1) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                state.drives.forEach { type ->
                    FilterChip(
                        selected = state.drive == type,
                        onClick = { viewModel.selectDrive(type) },
                        label = { Text(type.displayName) },
                    )
                }
            }
        }

        // 面包屑：点前面的节点直接跳回去
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            state.path.forEachIndexed { i, crumb ->
                Text(
                    text = crumb.name,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (i == state.path.lastIndex) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.clickable { viewModel.backTo(i) },
                )
                if (i < state.path.lastIndex) {
                    Icon(
                        Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.outline,
                    )
                }
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        ListToolbar(state, viewModel)

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        // 用 weight 占住剩余高度，空态/加载态都不会把底栏挤出屏幕
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            when {
                state.browsing -> CircularProgressIndicator(Modifier.size(28.dp))
                state.visibleFolders.isEmpty() -> Text(
                    text = if (state.query.isNotBlank()) {
                        "没有匹配「${state.query.trim()}」的文件夹"
                    } else {
                        "这个目录下没有子文件夹\n直接点右下角「选这个目录」即可对它里面的文件改名"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                else -> LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(vertical = 4.dp),
                ) {
                    items(state.visibleFolders, key = { it.fid }) { folder ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { viewModel.open(folder) }
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = folder.name,
                                style = MaterialTheme.typography.bodyLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (state.sortMode == RenameToolPrefs.SortMode.TIME) {
                                Text(
                                    text = folder.mtime?.let { timeFmt.format(java.util.Date(it)) } ?: "无时间",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 8.dp),
                                )
                            }
                            Icon(
                                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp),
                                tint = MaterialTheme.colorScheme.outline,
                            )
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                }
            }
        }

        BottomBar {
            TextButton(onClick = { viewModel.cancelPick() }) { Text("取消") }
            Text(
                text = state.currentDir?.name ?: "未选择",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.weight(1f),
            )
            Button(
                onClick = { viewModel.confirmPick() },
                enabled = state.hasTarget && !state.browsing,
            ) { Text("选这个目录") }
        }
    }
}

/**
 * 列表工具条：搜索框 + 排序方式 + 排序方向。选目录页和预览页共用同一套控件，
 * 搜索词也共用（切步骤时由 ViewModel 清空，避免上一页的搜索词把新列表筛成空）。
 */
@Composable
private fun ListToolbar(state: RenameToolViewModel.State, viewModel: RenameToolViewModel) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        OutlinedTextField(
            value = state.query,
            onValueChange = viewModel::setQuery,
            singleLine = true,
            placeholder = { Text("搜索名称") },
            leadingIcon = {
                Icon(Icons.Filled.Search, contentDescription = null, modifier = Modifier.size(18.dp))
            },
            trailingIcon = {
                if (state.query.isNotEmpty()) {
                    IconButton(onClick = { viewModel.clearQuery() }) {
                        Icon(Icons.Filled.Close, contentDescription = "清空搜索", modifier = Modifier.size(18.dp))
                    }
                }
            },
            textStyle = MaterialTheme.typography.bodyMedium,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth(),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 6.dp, bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilterChip(
                selected = state.sortMode == RenameToolPrefs.SortMode.NAME,
                onClick = { viewModel.setSortMode(RenameToolPrefs.SortMode.NAME) },
                label = { Text("名称") },
            )
            FilterChip(
                selected = state.sortMode == RenameToolPrefs.SortMode.TIME,
                onClick = { viewModel.setSortMode(RenameToolPrefs.SortMode.TIME) },
                label = { Text("时间") },
            )
            Spacer(Modifier.weight(1f))
            FilterChip(
                selected = state.ascending,
                onClick = { viewModel.toggleAscending() },
                label = { Text(directionLabel(state)) },
            )
        }
    }
}

/** 方向标签：名称用 A→Z，时间用新→旧，避免「升序」这种要翻译一遍才知道是哪个 */
private fun directionLabel(state: RenameToolViewModel.State): String = when (state.sortMode) {
    RenameToolPrefs.SortMode.NAME -> if (state.ascending) "A→Z" else "Z→A"
    RenameToolPrefs.SortMode.TIME -> if (state.ascending) "旧→新" else "新→旧"
}

// ---------------- 第二步：规则与参数 ----------------

@Composable
private fun SetupStep(viewModel: RenameToolViewModel, state: RenameToolViewModel.State) {
    Column(Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
        ) {
            SectionTitle("命名规则")
            if (state.rules.isEmpty()) {
                Text(
                    "还没有启用的命名规则，先去设置里打开或新建一条",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            }
            state.rules.forEach { rule ->
                val active = rule.key == state.ruleKey
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { viewModel.chooseRule(rule.key) }
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = active, onClick = { viewModel.chooseRule(rule.key) })
                    Column(Modifier.weight(1f)) {
                        Text(rule.name, style = MaterialTheme.typography.bodyLarge)
                        Text(
                            rule.replace,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
            SectionTitle("剧名（{TASKNAME}）")
            OutlinedTextField(
                value = state.showName,
                onValueChange = viewModel::setShowName,
                singleLine = true,
                placeholder = { Text("例如：庆余年") },
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(Modifier.height(16.dp))
            SectionTitle("季号（{SXX}）")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("自动", "1", "2", "3").forEach { option ->
                    FilterChip(
                        selected = state.seasonText == option,
                        onClick = { viewModel.setSeason(option) },
                        label = { Text(if (option == "自动") "按目录" else "S0$option") },
                    )
                }
            }
            Text(
                "「按目录」= 从文件所在目录名读季号（Season 2 → S02），读不出按 S01",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp),
            )
            Spacer(Modifier.height(24.dp))
        }

        BottomBar {
            TextButton(onClick = { viewModel.setStep(RenameStep.SELECT) }) { Text("上一步") }
            Spacer(Modifier.weight(1f))
            Button(onClick = { viewModel.buildPlan() }, enabled = !state.planning) {
                if (state.planning) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                }
                Text(if (state.planning) state.phase.ifBlank { "扫描中" } else "生成预览")
            }
        }
    }
}

// ---------------- 第三步：预览 ----------------

@Composable
private fun PreviewStep(viewModel: RenameToolViewModel, state: RenameToolViewModel.State) {
    val plan = state.plan
    Column(Modifier.fillMaxSize()) {
        if (plan == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("没有可预览的内容") }
            return@Column
        }
        SummaryRow(plan)
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        ListToolbar(state, viewModel)
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        if (plan.entries.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text("目录里没有视频文件", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else if (state.visibleEntries.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text(
                    "没有匹配「${state.query.trim()}」的文件",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(vertical = 4.dp)) {
                items(state.visibleEntries, key = { it.file.fid }) { item ->
                    val selectable = item.status == RenameCore.PlanStatus.WILL_RENAME
                    val checked = item.file.fid in state.selected
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = selectable) { viewModel.toggle(item.file.fid) }
                            .padding(end = 16.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = checked,
                            onCheckedChange = { viewModel.toggle(item.file.fid) },
                            enabled = selectable,
                        )
                        Column(Modifier.weight(1f)) {
                            Text(
                                item.file.name,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = item.newName ?: statusText(item.status, item.note),
                                style = MaterialTheme.typography.bodyMedium,
                                color = when (item.status) {
                                    RenameCore.PlanStatus.WILL_RENAME -> MaterialTheme.colorScheme.onSurface
                                    RenameCore.PlanStatus.ALREADY_OK -> MaterialTheme.colorScheme.onSurfaceVariant
                                    else -> MaterialTheme.colorScheme.error
                                },
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
        }

        BottomBar {
            TextButton(onClick = { viewModel.toggleAll() }) {
                Text(if (state.selected.size == state.selectableCount && state.selectableCount > 0) "全不选" else "全选")
            }
            Text(
                "已选 ${state.selected.size}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.weight(1f))
            Button(
                onClick = { viewModel.execute() },
                enabled = !state.executing && state.selected.isNotEmpty(),
            ) {
                if (state.executing) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                }
                Text(if (state.executing) state.phase.ifBlank { "改名中" } else "开始改名")
            }
        }
        if (state.executing && state.total > 0) {
            LinearProgressIndicator(
                progress = { state.done.toFloat() / state.total },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun SummaryRow(plan: RenameCore.Plan) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Stat("可改", plan.willRename.size, MaterialTheme.colorScheme.primary)
        Stat("已正确", plan.count(RenameCore.PlanStatus.ALREADY_OK), MaterialTheme.colorScheme.onSurfaceVariant)
        Stat("冲突", plan.count(RenameCore.PlanStatus.CONFLICT), MaterialTheme.colorScheme.error)
        Stat(
            "跳过",
            plan.skippedNoEpisode + plan.skippedNoRuleMatch + plan.count(RenameCore.PlanStatus.UNRESOLVED),
            MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun Stat(label: String, value: Int, color: androidx.compose.ui.graphics.Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("$value", style = MaterialTheme.typography.titleMedium, color = color, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.width(3.dp))
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun statusText(status: RenameCore.PlanStatus, note: String?): String = when (status) {
    RenameCore.PlanStatus.ALREADY_OK -> "名字已符合规则"
    RenameCore.PlanStatus.CONFLICT -> "冲突：${note ?: "目标名已存在"}"
    RenameCore.PlanStatus.NO_EPISODE -> "识别不到集号，跳过"
    RenameCore.PlanStatus.NO_RULE -> "规则不匹配，跳过"
    RenameCore.PlanStatus.UNRESOLVED -> "占位符缺值：${note ?: ""}"
    RenameCore.PlanStatus.WILL_RENAME -> "—"
}

// ---------------- 第四步：结果 ----------------

@Composable
private fun DoneStep(viewModel: RenameToolViewModel, state: RenameToolViewModel.State) {
    val result = state.result
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
    ) {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(16.dp)) {
                Text(
                    text = "改名完成",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "成功 ${result?.renamed?.size ?: 0} 项 · 失败 ${result?.failures?.size ?: 0} 项",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        if (result != null && result.failures.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            SectionTitle("失败明细")
            result.failures.forEach { line ->
                Text(
                    "· $line",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(vertical = 2.dp),
                )
            }
        }

        if (state.undo.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            Text(
                "本次已改 ${state.undo.size} 个文件名，不满意可以整体改回去（不会动文件内容）。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = { viewModel.undoAll() }, enabled = !state.executing) {
                Text("撤销本次改名", color = MaterialTheme.colorScheme.error)
            }
        }

        Spacer(Modifier.height(24.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = { viewModel.restart() }, modifier = Modifier.weight(1f)) {
                Text("继续处理其他目录")
            }
        }
    }
}

// ---------------- 小部件 ----------------

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(top = 8.dp, bottom = 8.dp),
    )
}

@Composable
private fun BottomBar(content: @Composable RowScope.() -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surface) {
        Column {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                content = content,
            )
        }
    }
}