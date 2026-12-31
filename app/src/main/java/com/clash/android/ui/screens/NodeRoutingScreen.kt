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
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.NetworkCheck
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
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
 * Node Routing (节点分流) secondary screen:
 * Displays YAML policy groups in exact order with per-group recursive latency testing,
 * plus a top-right shortcut to Domain Rule Diagnostics (域名检测).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NodeRoutingScreen(
    vpnState: VpnState,
    proxyGroups: List<ProxyGroup>,
    previewGroups: List<ProxyGroup>,
    testingGroup: String?,
    isTestingAll: Boolean,
    onRefresh: () -> Unit,
    onSelectProxy: (groupName: String, proxyName: String) -> Unit,
    onTestLatency: (groupName: String) -> Unit,
    onTestAll: () -> Unit,
    onOpenNetworkDiag: () -> Unit,
    onShowMessage: (String) -> Unit,
    onBack: () -> Unit
) {
    var expandedGroups by remember { mutableStateOf<Set<String>>(emptySet()) }
    var initializedExpand by remember { mutableStateOf(false) }

    LaunchedEffect(vpnState) {
        onRefresh()
    }

    val isLive = vpnState == VpnState.RUNNING && proxyGroups.isNotEmpty()
    val displayGroups = if (isLive) proxyGroups else previewGroups

    LaunchedEffect(displayGroups) {
        if (!initializedExpand && displayGroups.isNotEmpty()) {
            expandedGroups = setOf(displayGroups.first().name)
            initializedExpand = true
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("节点分流") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    Surface(
                        modifier = Modifier
                            .padding(end = 4.dp)
                            .clickable(onClick = onOpenNetworkDiag),
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.NetworkCheck,
                                contentDescription = null,
                                modifier = Modifier.size(15.dp),
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = "域名检测",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                    if (displayGroups.isNotEmpty()) {
                        if (isTestingAll) {
                            CircularProgressIndicator(
                                modifier = Modifier
                                    .padding(horizontal = 12.dp)
                                    .size(18.dp),
                                strokeWidth = 2.dp
                            )
                        } else {
                            IconButton(onClick = onTestAll) {
                                Icon(
                                    imageVector = Icons.Rounded.Bolt,
                                    contentDescription = "全部测速",
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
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
            if (!isLive && displayGroups.isNotEmpty()) {
                Text(
                    text = "请先在首页启动代理，即可切换各分流策略组并测速",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 8.dp)
                )
            }

            if (displayGroups.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = "当前配置暂无分流策略组",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(displayGroups, key = { it.name }) { group ->
                        val isExpanded = group.name in expandedGroups
                        val isTesting = testingGroup == group.name
                        RoutingGroupCard(
                            group = group,
                            expanded = isExpanded,
                            isTesting = isTesting,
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
                                else onShowMessage("请先在首页启动代理后再切换分流")
                            }
                        )
                    }
                    item { Spacer(Modifier.height(14.dp)) }
                }
            }
        }
    }
}

@Composable
private fun RoutingGroupCard(
    group: ProxyGroup,
    expanded: Boolean,
    isTesting: Boolean,
    onToggleExpand: () -> Unit,
    onTestGroup: () -> Unit,
    onSelectNode: (String) -> Unit
) {
    val currentDelay = group.delays[group.now] ?: 0

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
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
                            text = group.now.ifBlank { "${group.all.size} 项" },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (currentDelay in 1..64999) {
                            Spacer(Modifier.width(6.dp))
                            RoutingDelayBadge(delayMs = currentDelay)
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
                    group.all.chunked(2).forEach { rowNodes ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            rowNodes.forEach { nodeName ->
                                RoutingOptionCard(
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
private fun RoutingOptionCard(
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
            RoutingDelayBadge(delayMs = delayMs)
        }
    }
}

@Composable
private fun RoutingDelayBadge(delayMs: Int) {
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
