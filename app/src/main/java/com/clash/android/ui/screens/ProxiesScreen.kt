package com.clash.android.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Sort
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.clash.android.data.model.LeafNode
import com.clash.android.data.model.VpnState

/**
 * Clean flat "全部节点" (All Physical Nodes) screen:
 * Displays every physical node from the active configuration in a 2-column grid without nested groups.
 */
@Composable
fun ProxiesScreen(
    vpnState: VpnState,
    allNodes: List<LeafNode>,
    previewNodes: List<LeafNode>,
    isTestingAll: Boolean,
    onRefresh: () -> Unit,
    onSelectMainNode: (nodeName: String) -> Unit,
    onTestAll: () -> Unit,
    onImportSingleNodes: (name: String, uriText: String) -> Unit,
    onShowMessage: (String) -> Unit
) {
    var sortByDelay by remember { mutableStateOf(false) }
    var showImportNodeDialog by remember { mutableStateOf(false) }

    LaunchedEffect(vpnState) {
        onRefresh()
    }

    val isLive = vpnState == VpnState.RUNNING && allNodes.isNotEmpty()
    val rawNodes = if (isLive) allNodes else previewNodes
    val displayNodes = remember(rawNodes, sortByDelay) {
        if (!sortByDelay) rawNodes
        else rawNodes.sortedBy { n ->
            if (n.delay <= 0 || n.delay >= 65000) Int.MAX_VALUE else n.delay
        }
    }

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
                text = "全部节点",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (displayNodes.isNotEmpty()) {
                    if (isTestingAll) {
                        CircularProgressIndicator(
                            modifier = Modifier
                                .padding(horizontal = 10.dp)
                                .size(18.dp),
                            strokeWidth = 2.dp
                        )
                    } else {
                        IconButton(onClick = onTestAll) {
                            Icon(
                                imageVector = Icons.Rounded.Bolt,
                                contentDescription = "一键测速全部节点",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                    IconButton(onClick = { sortByDelay = !sortByDelay }) {
                        Icon(
                            imageVector = Icons.Rounded.Sort,
                            contentDescription = "按延迟排序",
                            tint = if (sortByDelay) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                IconButton(onClick = { showImportNodeDialog = true }) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = "添加节点",
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }

        if (displayNodes.isNotEmpty()) {
            Text(
                text = if (isLive) "共 ${displayNodes.size} 个节点 · 点击即可切换主节点"
                else "共 ${displayNodes.size} 个节点 · 启动代理后可测速与切换",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp, bottom = 10.dp)
            )
        } else {
            Spacer(Modifier.height(8.dp))
        }

        if (displayNodes.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = "暂无可用节点",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "点击右上角 + 添加单个节点，或在「配置」页添加订阅",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            val rows = remember(displayNodes) { displayNodes.chunked(2) }
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(rows, key = { row -> row.joinToString("|") { it.name } }) { rowNodes ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        rowNodes.forEach { node ->
                            FlatNodeCard(
                                modifier = Modifier.weight(1f),
                                node = node,
                                onClick = {
                                    if (isLive) onSelectMainNode(node.name)
                                    else onShowMessage("请先在首页启动代理后再切换节点")
                                }
                            )
                        }
                        if (rowNodes.size == 1) {
                            Spacer(Modifier.weight(1f))
                        }
                    }
                }
                item { Spacer(Modifier.height(12.dp)) }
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
private fun FlatNodeCard(
    modifier: Modifier = Modifier,
    node: LeafNode,
    onClick: () -> Unit
) {
    val border = if (node.selected) {
        BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
    } else {
        BorderStroke(0.5.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
    }

    Surface(
        modifier = modifier.clickable(onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        border = border,
        color = if (node.selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
        else MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = node.name,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (node.selected) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (node.selected) {
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val shortProto = formatShortProtocol(node.type)
                if (shortProto.isNotEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant
                    ) {
                        Text(
                            text = shortProto,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    Spacer(Modifier.width(1.dp))
                }
                NodeDelayBadge(delayMs = node.delay)
            }
        }
    }
}

private fun formatShortProtocol(raw: String): String {
    val lower = raw.trim().lowercase()
    return when {
        lower.isEmpty() -> ""
        lower.contains("hysteria2") || lower == "hy2" -> "HY2"
        lower.contains("vless") -> "VLESS"
        lower.contains("vmess") -> "VMess"
        lower.contains("trojan") -> "Trojan"
        lower == "ss" || lower.contains("shadowsocks") -> "SS"
        lower.contains("tuic") -> "TUIC"
        lower.contains("wireguard") -> "WG"
        else -> raw.take(8).uppercase()
    }
}

@Composable
private fun NodeDelayBadge(delayMs: Int) {
    val (text, color) = when {
        delayMs <= 0 || delayMs >= 65000 -> "--" to MaterialTheme.colorScheme.onSurfaceVariant
        delayMs < 200 -> "${delayMs} ms" to Color(0xFF16A34A)
        delayMs < 600 -> "${delayMs} ms" to Color(0xFFD97706)
        else -> "${delayMs} ms" to Color(0xFFDC2626)
    }
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = color.copy(alpha = 0.12f)
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall,
            color = color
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
        title = { Text("添加节点") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("名称（可选）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = uriText,
                    onValueChange = { uriText = it },
                    label = { Text("节点链接") },
                    placeholder = { Text("支持 VLESS / VMess / HY2 / Trojan / SS 链接") },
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
