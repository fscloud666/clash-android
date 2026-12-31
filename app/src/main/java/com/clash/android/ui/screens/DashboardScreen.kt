package com.clash.android.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.animateColorAsState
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.clash.android.core.MihomoBridge
import com.clash.android.data.model.AppSettings
import com.clash.android.data.model.PerAppProxyMode
import com.clash.android.data.model.ProfileItem
import com.clash.android.data.model.ProxyMode
import com.clash.android.data.model.TrafficStats
import com.clash.android.data.model.VpnState
import com.clash.android.ui.FormatUtils
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DashboardScreen(
    vpnState: VpnState,
    traffic: TrafficStats,
    connectedSinceMs: Long,
    settings: AppSettings,
    activeProfile: ProfileItem?,
    lastError: String?,
    onToggleVpn: () -> Unit,
    onSelectMode: (ProxyMode) -> Unit,
    onOpenProfiles: () -> Unit,
    onOpenPerAppProxy: () -> Unit,
    onDismissError: () -> Unit,
    onShowMessage: (String) -> Unit
) {
    val context = LocalContext.current
    val isRunning = vpnState == VpnState.RUNNING
    val isTransitioning = vpnState == VpnState.STARTING || vpnState == VpnState.STOPPING

    var elapsedMs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(isRunning, connectedSinceMs) {
        if (isRunning && connectedSinceMs > 0L) {
            while (true) {
                elapsedMs = System.currentTimeMillis() - connectedSinceMs
                delay(1000L)
            }
        } else {
            elapsedMs = 0L
        }
    }

    val buttonContainer by animateColorAsState(
        targetValue = if (isRunning) MaterialTheme.colorScheme.primary
        else MaterialTheme.colorScheme.surfaceVariant,
        label = "powerButtonBg"
    )
    val buttonContent by animateColorAsState(
        targetValue = if (isRunning) MaterialTheme.colorScheme.onPrimary
        else MaterialTheme.colorScheme.onSurfaceVariant,
        label = "powerButtonFg"
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Minimal Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(
                    text = "Clash",
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = if (MihomoBridge.isCoreAvailable) "mihomo 内核就绪" else "等待打包 mihomo 内核",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = if (isRunning) MaterialTheme.colorScheme.secondaryContainer
                else MaterialTheme.colorScheme.surfaceVariant
            ) {
                Text(
                    text = when (vpnState) {
                        VpnState.RUNNING -> "运行中"
                        VpnState.STARTING -> "连接中"
                        VpnState.STOPPING -> "断开中"
                        VpnState.STOPPED -> "未连接"
                    },
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (isRunning) MaterialTheme.colorScheme.onSecondaryContainer
                    else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // Error Banner (if any)
        if (!lastError.isNullOrBlank()) {
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer
                ),
                shape = RoundedCornerShape(16.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.WarningAmber,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onErrorContainer
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = lastError,
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                    TextButton(onClick = onDismissError) {
                        Text("关闭")
                    }
                }
            }
        }

        // Main Power Card
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 28.dp, horizontal = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Surface(
                    modifier = Modifier
                        .size(96.dp)
                        .clip(CircleShape)
                        .clickable(enabled = !isTransitioning, onClick = onToggleVpn),
                    shape = CircleShape,
                    color = buttonContainer,
                    tonalElevation = if (isRunning) 6.dp else 0.dp
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.PowerSettingsNew,
                            contentDescription = "开关代理",
                            modifier = Modifier.size(44.dp),
                            tint = buttonContent
                        )
                    }
                }
                Spacer(Modifier.height(14.dp))
                Text(
                    text = if (isRunning) "已连接" else "点击启动代理",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = if (isRunning) FormatUtils.formatDuration(elapsedMs)
                    else activeProfile?.name ?: "尚未选择配置文件",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // Routing Mode Switcher
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            ProxyMode.entries.forEachIndexed { index, mode ->
                SegmentedButton(
                    selected = settings.proxyMode == mode,
                    onClick = { onSelectMode(mode) },
                    shape = SegmentedButtonDefaults.itemShape(
                        index = index,
                        count = ProxyMode.entries.size
                    ),
                    label = { Text(mode.label) }
                )
            }
        }

        // Live Traffic Row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            TrafficCard(
                modifier = Modifier.weight(1f),
                title = "下载",
                speed = FormatUtils.formatSpeed(traffic.down),
                total = "总计 ${FormatUtils.formatBytes(traffic.downTotal)}",
                icon = Icons.Rounded.ArrowDownward
            )
            TrafficCard(
                modifier = Modifier.weight(1f),
                title = "上传",
                speed = FormatUtils.formatSpeed(traffic.up),
                total = "总计 ${FormatUtils.formatBytes(traffic.upTotal)}",
                icon = Icons.Rounded.ArrowUpward
            )
        }

        // Quick Shortcut: Active Profile
        QuickInfoRowCard(
            icon = Icons.Rounded.Description,
            title = "当前配置",
            subtitle = activeProfile?.name ?: "点击导入 Clash 订阅或 YAML 配置",
            onClick = onOpenProfiles
        )

        // Quick Shortcut: Karing-style Per-App Proxy
        val perAppSummary = if (!settings.perAppEnabled) {
            "未开启（全部应用按规则代理）"
        } else {
            val modeText = if (settings.perAppMode == PerAppProxyMode.BYPASS) "黑名单" else "白名单"
            "已开启 · $modeText · 已选 ${settings.selectedPackages.size} 个应用"
        }
        QuickInfoRowCard(
            icon = Icons.Rounded.Apps,
            title = "分应用代理",
            subtitle = perAppSummary,
            onClick = onOpenPerAppProxy
        )

        // Quick Shortcut: Web Rule & Policy Panel (MetaCubeXD)
        QuickInfoRowCard(
            icon = Icons.Rounded.OpenInBrowser,
            title = "规则与分流面板（Web UI）",
            subtitle = if (isRunning) "127.0.0.1:9090 · 点击管理规则、分流与连接"
            else "启动代理后点击打开 MetaCubeXD 面板",
            onClick = {
                if (!isRunning) {
                    onShowMessage("请先启动代理后再打开 Web 规则面板")
                } else {
                    val url = "https://metacubex.github.io/metacubexd/#/setup?hostname=127.0.0.1&port=9090"
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                    }
                }
            }
        )
    }
}

@Composable
private fun TrafficCard(
    modifier: Modifier = Modifier,
    title: String,
    speed: String,
    total: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector
) {
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = speed,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = total,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun QuickInfoRowCard(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
