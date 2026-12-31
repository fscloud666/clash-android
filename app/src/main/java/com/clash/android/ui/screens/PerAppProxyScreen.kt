package com.clash.android.ui.screens

import android.graphics.drawable.Drawable
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import com.clash.android.data.model.AppSettings
import com.clash.android.data.model.InstalledAppInfo
import com.clash.android.data.model.PerAppProxyMode
import com.clash.android.data.model.VpnState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Karing-style Per-App Proxy screen:
 * - Master enable toggle
 * - Blacklist (Bypass selected) / Whitelist (Proxy selected only) mode switcher
 * - Hide System Apps toggle
 * - Show Selected Only filter
 * - Real-time search by app name or package name
 * - Quick batch actions (Select All / Invert / Clear) on visible apps
 * - Selected apps sorted to the top for quick inspection
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PerAppProxyScreen(
    settings: AppSettings,
    vpnState: VpnState,
    installedApps: List<InstalledAppInfo>,
    isLoadingApps: Boolean,
    onLoadApps: () -> Unit,
    onLoadIcon: (String) -> Drawable?,
    onBack: () -> Unit,
    onEnabledChange: (Boolean) -> Unit,
    onModeChange: (PerAppProxyMode) -> Unit,
    onHideSystemChange: (Boolean) -> Unit,
    onTogglePackage: (String) -> Unit,
    onBatchSetPackages: (Set<String>) -> Unit
) {
    var searchQuery by remember { mutableStateOf("") }
    var showSelectedOnly by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        onLoadApps()
    }

    val filteredApps = remember(
        installedApps,
        settings.hideSystemApps,
        settings.selectedPackages,
        searchQuery,
        showSelectedOnly
    ) {
        val query = searchQuery.trim().lowercase()
        installedApps
            .asSequence()
            .filter { app ->
                if (settings.hideSystemApps && app.isSystemApp) return@filter false
                if (showSelectedOnly && app.packageName !in settings.selectedPackages) return@filter false
                if (query.isNotEmpty()) {
                    app.appName.lowercase().contains(query) ||
                        app.packageName.lowercase().contains(query)
                } else {
                    true
                }
            }
            // Selected apps float to the top (Karing-style convenience)
            .sortedWith(
                compareByDescending<InstalledAppInfo> { it.packageName in settings.selectedPackages }
                    .thenBy { it.appName.lowercase() }
            )
            .toList()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("应用分流")
                        Text(
                            text = "已选 ${settings.selectedPackages.size} 个应用" +
                                if (vpnState == VpnState.RUNNING) " · 修改后重连生效" else "",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回")
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp)
        ) {
            // 1. Master Switch & Blacklist/Whitelist Selector
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "启用应用分流",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Medium
                            )
                        }
                        Switch(
                            checked = settings.perAppEnabled,
                            onCheckedChange = onEnabledChange
                        )
                    }

                    Spacer(Modifier.height(10.dp))

                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        PerAppProxyMode.entries.forEachIndexed { idx, mode ->
                            SegmentedButton(
                                selected = settings.perAppMode == mode,
                                onClick = { onModeChange(mode) },
                                shape = SegmentedButtonDefaults.itemShape(idx, PerAppProxyMode.entries.size),
                                label = {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Text(
                                            text = if (mode == PerAppProxyMode.BYPASS) "黑名单模式" else "白名单模式",
                                            maxLines = 1
                                        )
                                        Icon(
                                            imageVector = Icons.Rounded.ErrorOutline,
                                            contentDescription = "模式说明",
                                            modifier = Modifier.size(15.dp)
                                        )
                                    }
                                }
                            )
                        }
                    }

                    Spacer(Modifier.height(10.dp))

                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ErrorOutline,
                                contentDescription = null,
                                modifier = Modifier
                                    .padding(top = 1.dp)
                                    .size(16.dp),
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = if (settings.perAppMode == PerAppProxyMode.BYPASS) {
                                    "黑名单模式：下方勾选的应用将绕过代理（直接连接），未勾选的应用正常走代理。"
                                } else {
                                    "白名单模式：仅下方勾选的应用走代理，未勾选的应用全部绕过代理（直接连接）。"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            // 2. Search bar
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("搜索应用名称或包名") },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { searchQuery = "" }) {
                            Icon(Icons.Rounded.Close, contentDescription = "清除")
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(14.dp)
            )

            Spacer(Modifier.height(8.dp))

            // 3. Karing-style Filter & Batch Actions Row
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(vertical = 2.dp)
            ) {
                item {
                    FilterChip(
                        selected = settings.hideSystemApps,
                        onClick = { onHideSystemChange(!settings.hideSystemApps) },
                        label = { Text("隐藏系统应用") }
                    )
                }
                item {
                    FilterChip(
                        selected = showSelectedOnly,
                        onClick = { showSelectedOnly = !showSelectedOnly },
                        label = { Text("仅看已选") }
                    )
                }
                item {
                    AssistChip(
                        onClick = {
                            val next = settings.selectedPackages + filteredApps.map { it.packageName }
                            onBatchSetPackages(next)
                        },
                        label = { Text("全选当前") }
                    )
                }
                item {
                    AssistChip(
                        onClick = {
                            val visibleSet = filteredApps.map { it.packageName }.toSet()
                            val current = settings.selectedPackages
                            val inverted = (current - visibleSet) + (visibleSet - current)
                            onBatchSetPackages(inverted)
                        },
                        label = { Text("反选") }
                    )
                }
                item {
                    AssistChip(
                        onClick = { onBatchSetPackages(emptySet()) },
                        label = { Text("清空") }
                    )
                }
            }

            Spacer(Modifier.height(6.dp))

            // 4. Installed App List
            if (isLoadingApps) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            } else if (filteredApps.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = "没有匹配的应用",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    items(filteredApps, key = { it.packageName }) { app ->
                        val isSelected = app.packageName in settings.selectedPackages
                        AppListItemRow(
                            app = app,
                            selected = isSelected,
                            onLoadIcon = onLoadIcon,
                            onToggle = { onTogglePackage(app.packageName) }
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))
                    }
                }
            }
        }
    }
}

@Composable
private fun AppListItemRow(
    app: InstalledAppInfo,
    selected: Boolean,
    onLoadIcon: (String) -> Drawable?,
    onToggle: () -> Unit
) {
    val iconBitmap by produceState<androidx.compose.ui.graphics.ImageBitmap?>(
        initialValue = null,
        key1 = app.packageName
    ) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                onLoadIcon(app.packageName)?.toBitmap(96, 96)?.asImageBitmap()
            }.getOrNull()
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (iconBitmap != null) {
            Image(
                bitmap = iconBitmap!!,
                contentDescription = app.appName,
                modifier = Modifier.size(40.dp)
            )
        } else {
            Surface(
                modifier = Modifier.size(40.dp),
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceVariant
            ) {}
        }

        Spacer(Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = app.appName,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (app.isSystemApp) {
                    Spacer(Modifier.width(6.dp))
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant
                    ) {
                        Text(
                            text = "系统",
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            Text(
                text = app.packageName,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Checkbox(
            checked = selected,
            onCheckedChange = { onToggle() }
        )
    }
}
