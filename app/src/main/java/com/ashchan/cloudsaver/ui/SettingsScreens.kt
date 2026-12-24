@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.ashchan.cloudsaver.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ashchan.cloudsaver.core.model.DriveType
import com.ashchan.cloudsaver.storage.TmdbStore

/**
 * 设置页：主页只放分组入口与开关，具体配置拆到二级页。
 *
 * 二级页用局部 state 切换 + 全屏子页面 + 顶栏返回 + BackHandler 实现，
 * 不引入 Navigation 路由依赖；所有业务调用（切网盘、登录取 token、TMDB 校验、
 * 排程调度、通知开关、主题切换、关于/打赏跳转）都保持原来的 ViewModel / 存储调用。
 */

private enum class SettingsPage { MAIN, ACCOUNT, TMDB, SCHEDULE }

@Composable
fun SettingsScreen(
    viewModel: AppViewModel,
    themeMode: Int = THEME_AUTO,
    onThemeModeChange: (Int) -> Unit = {},
    updateManager: com.ashchan.cloudsaver.update.UpdateManager,
    onSelectTab: (MainTab) -> Unit = {},
) {
    var page by remember { mutableStateOf(SettingsPage.MAIN) }

    val driveType by viewModel.settingsDriveType.collectAsState()
    val accounts by viewModel.accounts.collectAsState()
    val updateAvailable by updateManager.available.collectAsState()

    when (page) {
        SettingsPage.MAIN -> SettingsMainPage(
            viewModel = viewModel,
            driveType = driveType,
            loggedIn = accounts[driveType] != null,
            hasUpdate = updateAvailable != null,
            themeMode = themeMode,
            onThemeModeChange = onThemeModeChange,
            onSelectTab = onSelectTab,
            onOpenAccount = { page = SettingsPage.ACCOUNT },
            onOpenTmdb = { page = SettingsPage.TMDB },
            onOpenSchedule = { page = SettingsPage.SCHEDULE },
        )

        SettingsPage.ACCOUNT -> AccountSettingsPage(
            viewModel = viewModel,
            driveType = driveType,
            onBack = { page = SettingsPage.MAIN },
        )

        SettingsPage.TMDB -> TmdbSettingsPage(onBack = { page = SettingsPage.MAIN })

        SettingsPage.SCHEDULE -> AutoSyncSchedulePage(onBack = { page = SettingsPage.MAIN })
    }
}

// ==================== 主页 ====================

@Composable
private fun SettingsMainPage(
    viewModel: AppViewModel,
    driveType: DriveType,
    loggedIn: Boolean,
    hasUpdate: Boolean,
    themeMode: Int,
    onThemeModeChange: (Int) -> Unit,
    onSelectTab: (MainTab) -> Unit,
    onOpenAccount: () -> Unit,
    onOpenTmdb: () -> Unit,
    onOpenSchedule: () -> Unit,
) {
    val context = LocalContext.current
    // 只读展示「已配置/未配置」，与 TMDB 页用的是同一个存储
    val tmdbConfigured = remember { TmdbStore(context.applicationContext).loadCredential() != null }

    // 系统返回键回主页（而不是退出 App）
    BackHandler { viewModel.go(Screen.TASKS) }

    Scaffold(
        topBar = { AppTopBar("设置", onBack = null) },
        bottomBar = { AppTabBar(selected = MainTab.SETTINGS, onSelect = onSelectTab) },
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
        ) {
            SettingsSection("外观") {
                ThemeChips(themeMode = themeMode, onThemeModeChange = onThemeModeChange)
            }

            SettingsSection("账号与配置") {
                SettingsNavRow(
                    title = "网盘账号",
                    subtitle = if (loggedIn) "已登录 · 点击管理凭证" else "未登录 · 点击填写凭证",
                    value = driveType.displayName,
                    onClick = onOpenAccount,
                )
                SettingsCardDivider()
                SettingsNavRow(
                    title = "TMDB 接口",
                    subtitle = if (tmdbConfigured) "已配置" else "未配置（可选）",
                    onClick = onOpenTmdb,
                )
            }

            SettingsSection("自动化与通知") {
                AutoSyncSettingsCards(onOpenSchedule = onOpenSchedule)
            }

            SettingsSection("关于与支持") {
                SettingsNavRow(
                    title = "关于",
                    subtitle = "版本信息与使用说明",
                    showDot = hasUpdate,
                    onClick = { viewModel.go(Screen.ABOUT) },
                )
                SettingsCardDivider()
                SettingsNavRow(
                    title = "打赏作者",
                    subtitle = "如果觉得好用，请作者喝杯奶茶",
                    onClick = { viewModel.go(Screen.DONATE) },
                )
            }

            Spacer(Modifier.height(24.dp))
        }
    }
}

/** 主题选择：统一 FilterChip，选中带勾 */
@Composable
private fun ThemeChips(themeMode: Int, onThemeModeChange: (Int) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        listOf(
            THEME_AUTO to "跟随系统",
            THEME_LIGHT to "浅色",
            THEME_DARK to "深色",
        ).forEach { (mode, label) ->
            val selected = themeMode == mode
            FilterChip(
                selected = selected,
                onClick = { onThemeModeChange(mode) },
                label = { Text(label) },
                leadingIcon = if (selected) {
                    { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(18.dp)) }
                } else {
                    null
                },
                modifier = Modifier.height(40.dp),
            )
        }
    }
}

// ==================== 二级页：网盘账号 ====================

@Composable
private fun AccountSettingsPage(
    viewModel: AppViewModel,
    driveType: DriveType,
    onBack: () -> Unit,
) {
    val accounts by viewModel.accounts.collectAsState()
    val account = accounts[driveType]
    val loading by viewModel.loginLoading.collectAsState()
    val error by viewModel.loginError.collectAsState()
    val smsState by viewModel.smsLoginState.collectAsState()

    var refreshToken by remember { mutableStateOf("") }
    var cookie by remember { mutableStateOf("") }
    var showQuarkCookie by remember { mutableStateOf(false) }

    // 回填已保存凭证
    LaunchedEffect(driveType) {
        val saved = viewModel.loadSavedCredential()
        if (saved != null) {
            when (driveType) {
                DriveType.GUANGYA -> {
                    val parts = saved.split("||", limit = 2)
                    refreshToken = parts.getOrElse(1) { "" }.ifBlank { parts.getOrElse(0) { "" } }
                }
                DriveType.QUARK -> cookie = saved
            }
        }
    }

    BackHandler { onBack() }

    Scaffold(topBar = { AppTopBar("网盘账号", onBack = onBack) }) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
        ) {
            // 网盘选择（右上角带「已登录」绿点，不遮挡标题文字）
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DriveType.entries.forEach { type ->
                    val loggedIn = accounts[type] != null
                    Card(
                        modifier = Modifier
                            .weight(1f)
                            .clickable { viewModel.selectDrive(type) },
                        colors = CardDefaults.cardColors(
                            containerColor = if (driveType == type) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            },
                        ),
                        shape = RoundedCornerShape(16.dp),
                    ) {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .padding(vertical = 12.dp),
                        ) {
                            Text(
                                text = type.displayName,
                                modifier = Modifier.align(Alignment.Center),
                                textAlign = TextAlign.Center,
                                fontWeight = FontWeight.SemiBold,
                            )
                            if (loggedIn) {
                                // 右上角已登录绿点（状态指示，不挡文字）
                                Surface(
                                    shape = CircleShape,
                                    color = SuccessGreen,
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(top = 8.dp, end = 8.dp)
                                        .size(10.dp),
                                ) {}
                            }
                        }
                    }
                }
            }

            SettingsSection("凭证") {
                when (driveType) {
                    DriveType.GUANGYA -> {
                        SettingsNavRow(
                            title = "验证码登录获取 Refresh Token",
                            subtitle = if (account != null) {
                                "已登录，需先退出才能重新获取"
                            } else {
                                "用手机号 + 短信验证码换取 token"
                            },
                            enabled = account == null,
                            onClick = { viewModel.openSmsLogin() },
                        )
                        SettingsCardDivider()
                        Column(Modifier.padding(16.dp)) {
                            OutlinedTextField(
                                value = if (account != null) maskSecret(refreshToken) else refreshToken,
                                onValueChange = { refreshToken = it },
                                label = { Text("Refresh Token") },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true,
                                readOnly = account != null,
                            )
                            Spacer(Modifier.height(12.dp))
                            if (account != null) {
                                // 仅退出登录，不清空输入框里的凭证（方便再次登录）；样式为次要按钮
                                OutlinedButton(onClick = { viewModel.logout() }, enabled = !loading) {
                                    if (loading) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                    else Text("退出登录")
                                }
                            } else {
                                Button(
                                    onClick = { viewModel.login("||$refreshToken") },
                                    enabled = !loading && refreshToken.isNotBlank(),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    if (loading) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                                    else Text("登录")
                                }
                            }
                        }
                    }

                    DriveType.QUARK -> {
                        SettingsNavRow(
                            title = "获取 Quark Cookie",
                            subtitle = if (account != null) {
                                "已登录，需先退出才能重新获取"
                            } else {
                                "在应用内登录夸克网页，自动读取 Cookie"
                            },
                            enabled = account == null,
                            onClick = { if (account == null) showQuarkCookie = true },
                        )
                        SettingsCardDivider()
                        Column(Modifier.padding(16.dp)) {
                            OutlinedTextField(
                                value = if (account != null) maskSecret(cookie) else cookie,
                                onValueChange = { cookie = it },
                                label = { Text("Cookie") },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true,
                                readOnly = account != null,
                            )
                            Spacer(Modifier.height(12.dp))
                            if (account != null) {
                                OutlinedButton(onClick = { viewModel.logout() }, enabled = !loading) {
                                    if (loading) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                    else Text("退出登录")
                                }
                            } else {
                                Button(
                                    onClick = { viewModel.login(cookie.trim()) },
                                    enabled = !loading && cookie.isNotBlank(),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    if (loading) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                                    else Text("登录")
                                }
                            }
                        }
                    }
                }
            }

            error?.let {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                    ),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 16.dp),
                ) {
                    Text(
                        it,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }

            Spacer(Modifier.height(24.dp))
        }
    }

    // 光鸭短信验证码登录弹框
    if (smsState.open) {
        GuangYaSmsDialog(
            state = smsState,
            onAgree = { viewModel.smsAgreeDeclaration() },
            onRequestCode = { viewModel.smsRequestCode(it) },
            onHumanVerified = { viewModel.smsHumanVerified(it) },
            onSubmitCode = { viewModel.smsSubmitCode(it) },
            onClose = { viewModel.closeSmsLogin() },
            onTokenObtained = { refreshToken = it },
        )
    }

    // 夸克 Cookie 获取弹框（内置 WebView 登录 → 自动读取 Cookie）
    if (showQuarkCookie) {
        QuarkCookieDialog(
            onCookieObtained = {
                cookie = it
                showQuarkCookie = false
            },
            onClose = { showQuarkCookie = false },
        )
    }
}

// ==================== 二级页：TMDB ====================

@Composable
private fun TmdbSettingsPage(onBack: () -> Unit) {
    BackHandler { onBack() }

    Scaffold(topBar = { AppTopBar("TMDB 设置", onBack = onBack) }) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
        ) {
            Text(
                "用于匹配海报与剧集信息，不填也能正常转存。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 16.dp, start = 4.dp),
            )
            SettingsSection("接口凭证") {
                Box(Modifier.padding(16.dp)) {
                    TmdbCredentialSection(showTitle = false)
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

// ==================== 共用小部件 ====================

/** 分区：小标题 + 分组卡片，卡片内用 ListItem 行 */
@Composable
internal fun SettingsSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    Text(
        title,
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
        Column(content = content)
    }
}

/** 卡片内分隔线：留左内缩，别把卡片切成两半 */
@Composable
internal fun SettingsCardDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(start = 16.dp),
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
    )
}

/** 可点击设置行：标题 + 副标题 + 右侧值/红点/箭头 */
@Composable
internal fun SettingsNavRow(
    title: String,
    subtitle: String? = null,
    value: String? = null,
    showDot: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    ListItem(
        headlineContent = {
            Text(
                title,
                style = MaterialTheme.typography.bodyLarge,
                color = if (enabled) MaterialTheme.colorScheme.onSurface
                else MaterialTheme.colorScheme.outline,
            )
        },
        supportingContent = if (subtitle != null) {
            {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            null
        },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (value != null) {
                    // 限宽 + 单行省略：右侧值再长也不能把标题列挤成逐字竖排
                    Text(
                        value,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 120.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                }
                if (showDot) {
                    Box(
                        Modifier
                            .size(8.dp)
                            .background(UpdateDotRed, CircleShape),
                    )
                    Spacer(Modifier.width(8.dp))
                }
                Icon(
                    Icons.AutoMirrored.Filled.ArrowForward,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.clickable(enabled = enabled) { onClick() },
    )
}

/** 开关行：标题 + 副标题 + 右侧 Switch */
@Composable
internal fun SettingsSwitchRow(
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    ListItem(
        headlineContent = {
            Text(title, style = MaterialTheme.typography.bodyLarge)
        },
        supportingContent = if (subtitle != null) {
            {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            null
        },
        trailingContent = {
            Switch(checked = checked, onCheckedChange = onCheckedChange)
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.clickable { onCheckedChange(!checked) },
    )
}

/** 凭证脱敏显示：前 9 位可见，其后以星号遮蔽（仅界面展示，存储保持原样） */
private fun maskSecret(raw: String): String {
    if (raw.length <= 9) return raw
    val rest = raw.length - 9
    return raw.take(9) + "*".repeat(minOf(rest, 12))
}
