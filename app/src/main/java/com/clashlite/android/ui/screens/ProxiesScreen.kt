package com.clashlite.android.ui.screens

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
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Sort
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import com.clashlite.android.data.model.ProxyGroup
import com.clashlite.android.data.model.VpnState

@Composable
fun ProxiesScreen(
    vpnState: VpnState,
    proxyGroups: List<ProxyGroup>,
    testingGroup: String?,
    onRefresh: () -> Unit,
    onSelectProxy: (groupName: String, proxyName: String) -> Unit,
    onTestLatency: (groupName: String) -> Unit
) {
    var selectedGroupName by remember { mutableStateOf<String?>(null) }
    var sortByDelay by remember { mutableStateOf(false) }

    LaunchedEffect(vpnState) {
        if (vpnState == VpnState.RUNNING) {
            onRefresh()
        }
    }

    val activeGroup = proxyGroups.firstOrNull { it.name == selectedGroupName } ?: proxyGroups.firstOrNull()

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
            if (activeGroup != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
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
                        IconButton(onClick = { onTestLatency(activeGroup.name) }) {
                            Icon(
                                imageVector = Icons.Rounded.Bolt,
                                contentDescription = "一键测速",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        if (vpnState != VpnState.RUNNING) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = "请先在首页启动代理以查看和切换节点",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            return
        }

        if (proxyGroups.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = "当前配置未包含可选代理组",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            return
        }

        // Group tabs
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(vertical = 4.dp)
        ) {
            items(proxyGroups, key = { it.name }) { group ->
                FilterChip(
                    selected = group.name == activeGroup?.name,
                    onClick = { selectedGroupName = group.name },
                    label = { Text(group.name) }
                )
            }
        }

        Spacer(Modifier.height(10.dp))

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
                        onClick = { onSelectProxy(activeGroup.name, nodeName) }
                    )
                }
            }
        }
    }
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
