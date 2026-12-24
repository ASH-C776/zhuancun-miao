package com.ashchan.cloudsaver.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.ashchan.cloudsaver.R

/**
 * 底栏四个主栏目。名称统一 2 字：任务 / 添加 / 文件 / 设置。
 *
 * 图标统一走 res/drawable 的 24dp 矢量（Material Icons 4.0.0），不再引用
 * material-icons-core，需要换图标时只改这里的资源名。
 */
enum class MainTab(val label: String, @DrawableRes val iconRes: Int) {
    TASKS("任务", R.drawable.ic_list_alt),
    ADD("添加", R.drawable.ic_add),
    FILES("文件", R.drawable.ic_drive_file_rename),
    SETTINGS("设置", R.drawable.ic_settings),
}

/**
 * 底栏：Material3 官方 NavigationBar + NavigationBarItem。
 *
 * 选中态、ripple、无障碍语义、手势条避让（windowInsets）全部交给官方实现，
 * 只把容器色对齐到页面的 surfaceContainer，与顶栏一致。
 */
@Composable
fun AppTabBar(
    selected: MainTab,
    onSelect: (MainTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    NavigationBar(
        modifier = modifier,
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        MainTab.entries.forEach { tab ->
            NavigationBarItem(
                selected = tab == selected,
                onClick = { if (tab != selected) onSelect(tab) },
                icon = {
                    Icon(
                        painter = painterResource(tab.iconRes),
                        contentDescription = null,
                        modifier = Modifier.size(24.dp),
                    )
                },
                label = { Text(tab.label) },
            )
        }
    }
}