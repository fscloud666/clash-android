package com.clash.android.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.Sort
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.clash.android.data.model.ProxyGroup
import com.clash.android.data.model.VpnState

@Composable
fun ProxiesScreen(
    vpnState: VpnState,
    proxyGroups: List<ProxyGroup>,
    previewGroups: List<ProxyGroup>,
    testingGroup: String?,
    onRefresh: () -> Unit,
    onSelectProxy: (groupName: String, proxyName: String) -> Unit,
    onTestLatency: (groupName: String) -> Unit,
    onImportSingleNodes: (name: String, uriText: String) -> Unit,
    onShowMessage: (String) -> Unit
) {
    val context = LocalContext.current
    var selectedGroupName by remember { mutableStateOf<String?>(null) }
    var sortByDelay by remember { mutableStateOf(false) }
    var showImportNodeDialog by remember { mutableStateOf(false) }

    LaunchedEffect(vpnState) {
        onRefresh()
    }

    val isLive = vpnState == VpnState.RUNNING && proxyGroups.isNotEmpty()
    val displayGroups = if (isLive) proxyGroups else previewGroups
    val activeGroup = displayGroups.firstOrNull { it.name == selectedGroupName } ?: displayGroups.firstOrNull()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "代理节点",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (activeGroup != null) {
                    IconButton(onClick = { sortByDelay = !sortByDelay }) {
                        Icon(
                            imageVector = Icons.Rounded.Sort,
                            contentDescription = "按延迟排序",
                            tint = if (sortByDelay) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (testingGroup == activeGroup.name) {
                        CircularProgressIndicator(
                            modifier = Modifier
                                .padding(horizontal = 12.dp)
                                .size(20.dp),
                            strokeWidth = 2.dp
                        )
                    } else {
                        IconButton(onClick = {
                            if (isLive) {
                                onTestLatency(activeGroup.name)
                            } else {
                                onShowMessage("请先在首页启动代理后再测速")
                            }
                        }) {
                            Icon(
                                imageVector = Icons.Rounded.Bolt,
                                contentDescription = "一键测速",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
                IconButton(onClick = {
                    if (!isLive) {
                        onShowMessage("请先启动代理后再打开 Web 规则面板")
                    } else {
                        val url = "https://metacubex.github.io/metacubexd/#/setup?hostname=127.0.0.1&port=9090"
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                        }
                    }
                }) {
                    Icon(
                        imageVector = Icons.Rounded.OpenInBrowser,
                        contentDescription = "打开 Web 规则面板"
                    )
                }
                IconButton(onClick = { showImportNodeDialog = true }) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = "导入单节点",
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        if (displayGroups.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = "暂无可用节点",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "点击右上角 + 导入单节点链接，或在「配置」页添加订阅",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            // Group tabs
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(vertical = 4.dp)
            ) {
                items(displayGroups, key = { it.name }) { group ->
                    FilterChip(
                        selected = group.name == activeGroup?.name,
                        onClick = { selectedGroupName = group.name },
                        label = { Text(group.name) }
                    )
                }
            }

            if (!isLive) {
                Text(
                    text = "当前为节点预览，前往「首页」启动代理后可测速与切换",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp, bottom = 4.dp)
                )
            }

            Spacer(Modifier.height(8.dp))

            if (activeGroup != null) {
                val nodes = remember(activeGroup, sortByDelay) {
                    if (!sortByDelay) {
                        activeGroup.all
                    } else {
                        activeGroup.all.sortedBy { name ->
                            val delay = activeGroup.delays[name] ?: 0
                            if (delay <= 0) Int.MAX_VALUE else delay
                        }
                    }
                }

                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(nodes, key = { "${activeGroup.name}_$it" }) { nodeName ->
                        val isSelected = activeGroup.now == nodeName
                        val delay = activeGroup.delays[nodeName] ?: 0
                        NodeCard(
                            name = nodeName,
                            delayMs = delay,
                            selected = isSelected,
                            onClick = {
                                if (isLive) onSelectProxy(activeGroup.name, nodeName)
                            }
                        )
                    }
                }
            }
        }
    }

    if (showImportNodeDialog) {
        ImportSingleNodeDialog(
            onDismiss = { showImportNodeDialog = false },
            onConfirm = { name, uri ->
                showImportNodeDialog = false
                onImportSingleNodes(name, uri)
            }
        )
    }
}

@Composable
private fun ImportSingleNodeDialog(
    onDismiss: () -> Unit,
    onConfirm: (name: String, uriText: String) -> Unit
) {
    var name by remember { mutableStateOf("") }
    var uriText by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("导入单节点 / 节点链接") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("备注名称（可选）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = uriText,
                    onValueChange = { uriText = it },
                    label = { Text("节点链接（支持多行）") },
                    placeholder = { Text("vmess://、vless://、ss://、trojan://、hy2://") },
                    maxLines = 5,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(name, uriText) },
                enabled = uriText.isNotBlank()
            ) {
                Text("导入")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消")
            }
        }
    )
}

@Composable
private fun NodeCard(
    name: String,
    delayMs: Int,
    selected: Boolean,
    onClick: () -> Unit
) {
    val border = if (selected) {
        BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
    } else null

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        border = border,
        colors = CardDefaults.cardColors(
            containerColor = if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
            else MaterialTheme.colorScheme.surface
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = name,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (selected) {
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            DelayBadge(delayMs = delayMs)
        }
    }
}

@Composable
private fun DelayBadge(delayMs: Int) {
    val (text, color) = when {
        delayMs <= 0 -> "--" to MaterialTheme.colorScheme.onSurfaceVariant
        delayMs < 200 -> "${delayMs} ms" to Color(0xFF16A34A)
        delayMs < 600 -> "${delayMs} ms" to Color(0xFFD97706)
        else -> "${delayMs} ms" to Color(0xFFDC2626)
    }
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = color.copy(alpha = 0.12f)
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall,
            color = color
        )
    }
}
