package com.ashchan.cloudsaver.ui.tools

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.res.painterResource
import com.ashchan.cloudsaver.R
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SetupStep(viewModel: RenameToolViewModel, state: RenameToolViewModel.State) {
    Column(Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
        ) {
            // ---- 剧名 / 片名（可搜 TMDB） ----
            FormTitle("命名")
            Row(verticalAlignment = Alignment.CenterVertically) {
                CompactField(
                    value = state.showName,
                    onValueChange = viewModel::setShowName,
                    placeholder = "剧名 / 片名",
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                SquareIconButton(onClick = { viewModel.openTmdb() }) {
                    Icon(
                        Icons.Filled.Search,
                        contentDescription = "搜索 TMDB",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            if (state.tmdbId.isNotBlank()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "已匹配：${state.tmdbTitle.ifBlank { "TMDB ${state.tmdbId}" }}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.weight(1f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    TextButton(onClick = { viewModel.clearTmdb() }) { Text("取消匹配") }
                }
                if (state.tmdbEpisodeHint.isNotBlank()) {
                    Text(
                        text = state.tmdbEpisodeHint,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // ---- 保存位置（点一下回目录选择器） ----
            Spacer(Modifier.height(24.dp))
            FormTitle("保存位置")
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerLow)
                    .clickable { viewModel.openPicker() },
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_folder),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(12.dp))
                    Text(
                        text = state.pathText,
                        style = MaterialTheme.typography.bodyLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            // ---- 季度 ----
            Spacer(Modifier.height(24.dp))
            FormTitle("季度")
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PillChip(
                    text = "平铺",
                    selected = state.seasonMode == SeasonMode.FLAT,
                    modifier = Modifier.weight(1f),
                    onClick = { viewModel.setSeasonMode(SeasonMode.FLAT) },
                )
                PillChip(
                    text = if (state.seasonMode == SeasonMode.SINGLE) "第 %d 季".format(state.seasonNumber) else "输入季数",
                    selected = state.seasonMode == SeasonMode.SINGLE,
                    modifier = Modifier.weight(1f),
                    onClick = { viewModel.setSeasonMode(SeasonMode.SINGLE) },
                )
                PillChip(
                    text = "多季",
                    selected = state.seasonMode == SeasonMode.MULTI,
                    modifier = Modifier.weight(1f),
                    onClick = { viewModel.setSeasonMode(SeasonMode.MULTI) },
                )
            }
            Text(
                text = when (state.seasonMode) {
                    SeasonMode.FLAT -> "平铺 = 文件直接在「剧名 (年份)」里，季号固定 S01"
                    SeasonMode.SINGLE -> "文件按 S%02d 排，多个季度请用「多季」".format(state.seasonNumber)
                    SeasonMode.MULTI -> "多季 = 每个 Season N 子文件夹单独识别季号（Season 2 → S02）"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp),
            )

            // ---- 命名规则：只有「通用命名 / tmdb id」两项，跟任务页一致 ----
            Spacer(Modifier.height(24.dp))
            FormTitle("命名规则")
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PillChip(
                    text = "通用命名",
                    selected = state.ruleKey == MAGIC_RULE_KEY,
                    modifier = Modifier.weight(1f),
                    enabled = state.magicRule != null,
                    onClick = { viewModel.chooseRule(MAGIC_RULE_KEY) },
                )
                PillChip(
                    text = "tmdb id",
                    selected = state.useTmdbId,
                    modifier = Modifier.weight(1f),
                    enabled = state.canUseTmdbId,
                    onClick = { viewModel.toggleTmdbId() },
                )
            }
            Text(
                text = when {
                    state.magicRule == null -> "内置的「通用视频命名」规则不可用，请到设置里启用"
                    state.useTmdbId -> "文件夹：${state.folderTargetName}／文件：${state.showName.ifBlank { "剧名" }}.S01E01.扩展名"
                    state.tmdbId.isBlank() -> "剧名 (年份).S01E01.扩展名（匹配 TMDB 后可开 tmdb id）"
                    state.canUseTmdbId -> "剧名 (年份).S01E01.扩展名；tmdb id 只加在文件夹名上"
                    else -> ""
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp),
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

    if (state.showTmdb) {
        TmdbPickDialog(state = state, viewModel = viewModel)
    }

    if (state.showSeasonInput) {
        SeasonInputDialog(
            value = state.seasonInput,
            hint = if (state.tmdbSeasons.isEmpty()) "" else "TMDB 这部剧有：${state.tmdbSeasons.joinToString("、") { s -> "S%02d".format(s) }}",
            onValueChange = viewModel::setSeasonInput,
            onDismiss = viewModel::dismissSeasonInput,
            onConfirm = viewModel::confirmSeasonInput,
        )
    }
}

/** 输入季数：只允许 1 以上的整数，顺便提示 TMDB 里这部剧实际有哪些季 */
@Composable
private fun SeasonInputDialog(
    value: String,
    hint: String,
    onValueChange: (String) -> Unit,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val focus = remember { FocusRequester() }
    var seasonField by remember { mutableStateOf(TextFieldValue(value)) }
    var selectionApplied by remember { mutableStateOf(false) }
    LaunchedEffect(value) {
        if (seasonField.text != value) seasonField = seasonField.copy(text = value)
    }
    // 弹窗刚挂载时焦点还没准备好，稍等一下再抢，键盘才会自己弹出来；光标默认落在数字末尾
    LaunchedEffect(Unit) {
        delay(180)
        focus.requestFocus()
        if (!selectionApplied) {
            selectionApplied = true
            seasonField = seasonField.copy(selection = TextRange(seasonField.text.length))
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("输入季数") },
        text = {
            Column {
                Text(
                    "填数字，比如 2 就全部写成 S02",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = seasonField,
                    onValueChange = { next ->
                        seasonField = next
                        onValueChange(next.text)
                    },
                    singleLine = true,
                    placeholder = { Text("季数") },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Number,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { onConfirm() }),
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focus)
                        .onFocusChanged {
                            if (it.isFocused && !selectionApplied) {
                                selectionApplied = true
                                seasonField = seasonField.copy(selection = TextRange(seasonField.text.length))
                            }
                        },
                )
                if (hint.isNotBlank()) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = hint,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text("确定") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

/** 表单小节标题：与任务页 SectionLabel 同款（labelLarge / SemiBold） */
@Composable
private fun FormTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.padding(bottom = 6.dp),
    )
}

/**
 * 紧凑输入框：48dp 高、12dp 圆角、1dp 描边，文字垂直居中。
 * 与任务页的 CompactStringField 同一套尺寸，避免 OutlinedTextField 的最小高度把字裁掉。
 */
@Composable
private fun CompactField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    keyboardType: KeyboardType = KeyboardType.Text,
    focusRequester: FocusRequester? = null,
    autoFocus: Boolean = false,
    imeAction: ImeAction = ImeAction.Done,
    onImeAction: () -> Unit = {},
) {
    var focused by remember { mutableStateOf(false) }
    if (autoFocus) {
        // 弹窗里刚挂载时焦点还没准备好，稍等一下再抢，键盘才会自己弹出来
        LaunchedEffect(Unit) {
            delay(180)
            focusRequester?.requestFocus()
        }
    }
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = true,
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType, imeAction = imeAction),
        keyboardActions = KeyboardActions(
            onDone = { onImeAction() },
            onGo = { onImeAction() },
            onNext = { onImeAction() },
        ),
        modifier = modifier
            .height(48.dp)
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { focused = it.isFocused },
        decorationBox = { inner ->
            Row(
                Modifier
                    .fillMaxSize()
                    .border(
                        width = if (focused) 2.dp else 1.dp,
                        color = if (focused) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.outline.copy(alpha = 0.6f)
                        },
                        shape = RoundedCornerShape(12.dp),
                    )
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.weight(1f)) {
                    if (value.isEmpty()) {
                        Text(
                            placeholder,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                    inner()
                }
            }
        },
    )
}

/** 48dp 方形描边按钮，与任务页搜索/加号按钮同尺寸同圆角 */
@Composable
private fun SquareIconButton(onClick: () -> Unit, content: @Composable () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        modifier = Modifier.size(48.dp),
        shape = RoundedCornerShape(12.dp),
        contentPadding = PaddingValues(0.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        content()
    }
}

/** 选项胶囊：48dp 高、12dp 圆角、labelMedium，与任务页 SmallChoice 完全同款 */
@Composable
private fun PillChip(
    text: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Box(
        modifier = modifier
            .height(48.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(
                when {
                    !enabled -> MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.5f)
                    selected -> MaterialTheme.colorScheme.primaryContainer
                    else -> MaterialTheme.colorScheme.surfaceContainerLow
                },
            )
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = when {
                !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                selected -> MaterialTheme.colorScheme.onPrimaryContainer
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            },
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 14.dp),
        )
    }
}

/** TMDB 搜索弹窗：搜剧名 → 挑一条 → 回填官方剧名（和任务页同一个交互） */
@Composable
private fun TmdbPickDialog(state: RenameToolViewModel.State, viewModel: RenameToolViewModel) {
    var query by remember { mutableStateOf(cleanDefaultTitle(state.showName)) }
    AlertDialog(
        onDismissRequest = { viewModel.closeTmdb() },
        title = {
            Text("匹配 TMDB")
        },
        text = {
            Column(Modifier.heightIn(max = 440.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        singleLine = true,
                        shape = RoundedCornerShape(20.dp),
                        placeholder = { Text("剧名 / 片名") },
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    SquareIconButton(
                        onClick = { viewModel.searchTmdb(query) },
                    ) {
                        if (state.tmdbSearching) {
                            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Filled.Search, contentDescription = "搜索", modifier = Modifier.size(22.dp))
                        }
                    }
                }
                state.tmdbError?.let {
                    Text(
                        it,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
                state.tmdbResults?.let { list ->
                    if (list.isEmpty()) {
                        Text(
                            "没搜到，换个名字试试",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    } else {
                        LazyColumn(Modifier.weight(1f, fill = false)) {
                            items(list, key = { it.id }) { item ->
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { viewModel.pickTmdb(item) }
                                        .padding(vertical = 12.dp),
                                ) {
                                    Text(
                                        item.title(),
                                        style = MaterialTheme.typography.bodyLarge,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        text = buildString {
                                            if (item.originalName.isNotBlank() && item.originalName != item.name) {
                                                append(item.originalName)
                                            }
                                            if (item.seasons > 0) {
                                                if (isNotEmpty()) append(" · ")
                                                append("${item.seasons} 季")
                                            }
                                            if (isNotEmpty()) append(" · ")
                                            append("TMDB ${item.id}")
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { viewModel.closeTmdb() }) { Text("关闭") } },
    )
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
        plan.folderRename?.let { folder ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_folder),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        "文件夹",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (folder.status == RenameCore.PlanStatus.WILL_RENAME) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = folder.oldName,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowForward,
                                contentDescription = "改为",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .padding(horizontal = 4.dp)
                                    .size(14.dp),
                            )
                            Text(
                                text = folder.newName,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                        }
                    } else {
                        Text(
                            text = "${folder.oldName}（${folder.note ?: "不变"}）",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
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
                enabled = !state.executing && (state.selected.isNotEmpty() ||
                    plan.folderRename?.status == RenameCore.PlanStatus.WILL_RENAME),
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