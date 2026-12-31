package com.clash.android.ui.screens

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Sort
import androidx.compose.material.icons.rounded.UnfoldLess
import androidx.compose.material.icons.rounded.UnfoldMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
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
import com.clash.android.data.model.ProxyGroup
import com.clash.android.data.model.VpnState

/**
 * iOS clash.md-style vertical collapsible proxy groups screen.
 * Groups strictly preserve the user's YAML order; tap any group to expand/collapse its 2-column node grid.
 */
@Composable
fun ProxiesScreen(
    vpnState: VpnState,
    proxyGroups: List<ProxyGroup>,
    previewGroups: List<ProxyGroup>,
    testingGroup: String?,
    isTestingAll: Boolean,
    onRefresh: () -> Unit,
    onSelectProxy: (groupName: String, proxyName: String) -> Unit,
    onTestLatency: (groupName: String) -> Unit,
    onTestAll: () -> Unit,
    onImportSingleNodes: (name: String, uriText: String) -> Unit,
    onShowMessage: (String) -> Unit
) {
    var expandedGroups by remember { mutableStateOf<Set<String>>(emptySet()) }
    var initializedExpand by remember { mutableStateOf(false) }
    var sortByDelay by remember { mutableStateOf(false) }
    var showImportNodeDialog by remember { mutableStateOf(false) }

    LaunchedEffect(vpnState) {
        onRefresh()
    }

    val isLive = vpnState == VpnState.RUNNING && proxyGroups.isNotEmpty()
    val displayGroups = if (isLive) proxyGroups else previewGroups

    // Auto-expand the first group once when groups load
    LaunchedEffect(displayGroups) {
        if (!initializedExpand && displayGroups.isNotEmpty()) {
            expandedGroups = setOf(displayGroups.first().name)
            initializedExpand = true
        }
    }

    val allExpanded = displayGroups.isNotEmpty() && expandedGroups.size >= displayGroups.size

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
                if (displayGroups.isNotEmpty()) {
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
                    IconButton(onClick = {
                        expandedGroups = if (allExpanded) emptySet()
                        else displayGroups.map { it.name }.toSet()
                    }) {
                        Icon(
                            imageVector = if (allExpanded) Icons.Rounded.UnfoldLess else Icons.Rounded.UnfoldMore,
                            contentDescription = "全部展开/收起"
                        )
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
                        contentDescription = "导入单节点",
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }

        if (!isLive && displayGroups.isNotEmpty()) {
            Text(
                text = "当前为节点预览，前往「首页」启动代理后可测速（支持 HY2）与切换策略组",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp, bottom = 8.dp)
            )
        } else {
            Spacer(Modifier.height(8.dp))
        }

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
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(displayGroups, key = { it.name }) { group ->
                    val isExpanded = group.name in expandedGroups
                    val isTesting = testingGroup == group.name
                    ProxyGroupAccordionCard(
                        group = group,
                        expanded = isExpanded,
                        isTesting = isTesting,
                        sortByDelay = sortByDelay,
                        onToggleExpand = {
                            expandedGroups = if (isExpanded) expandedGroups - group.name
                            else expandedGroups + group.name
                        },
                        onTestGroup = {
                            if (isLive) onTestLatency(group.name)
                            else onShowMessage("请先在首页启动代理后再测速")
                        },
                        onSelectNode = { nodeName ->
                            if (isLive) onSelectProxy(group.name, nodeName)
                            else onShowMessage("请先在首页启动代理后再切换节点")
                        }
                    )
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
private fun ProxyGroupAccordionCard(
    group: ProxyGroup,
    expanded: Boolean,
    isTesting: Boolean,
    sortByDelay: Boolean,
    onToggleExpand: () -> Unit,
    onTestGroup: () -> Unit,
    onSelectNode: (String) -> Unit
) {
    val currentDelay = group.delays[group.now] ?: 0
    val orderedNodes = remember(group, sortByDelay) {
        if (!sortByDelay) group.all
        else group.all.sortedBy { name ->
            val d = group.delays[name] ?: 0
            if (d <= 0 || d >= 65000) Int.MAX_VALUE else d
        }
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Group Header Row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggleExpand)
                    .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = group.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(2.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = group.now.ifBlank { "${group.all.size} 个节点" },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (currentDelay in 1..64999) {
                            Spacer(Modifier.width(6.dp))
                            DelayBadge(delayMs = currentDelay)
                        }
                    }
                }

                if (isTesting) {
                    CircularProgressIndicator(
                        modifier = Modifier
                            .padding(horizontal = 10.dp)
                            .size(18.dp),
                        strokeWidth = 2.dp
                    )
                } else {
                    IconButton(onClick = onTestGroup) {
                        Icon(
                            imageVector = Icons.Rounded.Bolt,
                            contentDescription = "测速该组",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }

                Icon(
                    imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = if (expanded) "收起" else "展开",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(end = 6.dp)
                )
            }

            // Expandable 2-column Node Grid
            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f),
                        modifier = Modifier.padding(bottom = 4.dp)
                    )
                    orderedNodes.chunked(2).forEach { rowNodes ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            rowNodes.forEach { nodeName ->
                                NodeCard(
                                    modifier = Modifier.weight(1f),
                                    name = nodeName,
                                    delayMs = group.delays[nodeName] ?: 0,
                                    selected = group.now == nodeName,
                                    onClick = { onSelectNode(nodeName) }
                                )
                            }
                            if (rowNodes.size == 1) {
                                Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun NodeCard(
    modifier: Modifier = Modifier,
    name: String,
    delayMs: Int,
    selected: Boolean,
    onClick: () -> Unit
) {
    val border = if (selected) {
        BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
    } else {
        BorderStroke(0.5.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
    }

    Surface(
        modifier = modifier.clickable(onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        border = border,
        color = if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
        else MaterialTheme.colorScheme.background
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(11.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = name,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (selected) {
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            DelayBadge(delayMs = delayMs)
        }
    }
}

@Composable
private fun DelayBadge(delayMs: Int) {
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
