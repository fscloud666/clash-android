package com.clash.android.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.clash.android.data.model.ProfileItem
import com.clash.android.ui.FormatUtils
import kotlinx.coroutines.launch

@Composable
fun ProfilesScreen(
    profiles: List<ProfileItem>,
    activeProfileId: String?,
    isBusy: Boolean,
    onSelectProfile: (ProfileItem) -> Unit,
    onImportUrl: (name: String, url: String) -> Unit,
    onImportLocalYaml: (name: String, content: String) -> Unit,
    onUpdateProfile: (ProfileItem) -> Unit,
    onDeleteProfile: (ProfileItem) -> Unit,
    onReadYaml: suspend (ProfileItem) -> String,
    onSaveYaml: (ProfileItem, String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var showImportDialog by remember { mutableStateOf(false) }
    var editingProfile by remember { mutableStateOf<ProfileItem?>(null) }
    var editingYamlText by remember { mutableStateOf("") }

    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            runCatching {
                val content = context.contentResolver.openInputStream(uri)
                    ?.bufferedReader()
                    ?.use { it.readText() }
                    .orEmpty()
                if (content.isNotBlank()) {
                    val name = uri.lastPathSegment?.substringAfterLast('/')
                        ?.removeSuffix(".yaml")
                        ?.removeSuffix(".yml")
                        ?: "本地配置"
                    onImportLocalYaml(name, content)
                }
            }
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
                text = "配置订阅",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (isBusy) {
                    CircularProgressIndicator(
                        modifier = Modifier
                            .padding(end = 8.dp)
                            .size(20.dp),
                        strokeWidth = 2.dp
                    )
                }
                IconButton(onClick = {
                    filePickerLauncher.launch(arrayOf("*/*"))
                }) {
                    Icon(
                        imageVector = Icons.Rounded.FolderOpen,
                        contentDescription = "导入本地 YAML"
                    )
                }
                IconButton(onClick = { showImportDialog = true }) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = "添加订阅链接",
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        if (profiles.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = "暂无 Clash 配置文件",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "点击右上角 + 添加订阅链接，或导入本地 YAML 文件",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(profiles, key = { it.id }) { item ->
                    val isActive = item.id == activeProfileId
                    ProfileCard(
                        profile = item,
                        isActive = isActive,
                        onSelect = { onSelectProfile(item) },
                        onUpdate = { onUpdateProfile(item) },
                        onEdit = {
                            scope.launch {
                                editingYamlText = onReadYaml(item)
                                editingProfile = item
                            }
                        },
                        onDelete = { onDeleteProfile(item) }
                    )
                }
            }
        }
    }

    if (showImportDialog) {
        ImportSubscriptionDialog(
            onDismiss = { showImportDialog = false },
            onConfirm = { name, url ->
                showImportDialog = false
                onImportUrl(name, url)
            }
        )
    }

    val targetEdit = editingProfile
    if (targetEdit != null) {
        AlertDialog(
            onDismissRequest = { editingProfile = null },
            title = { Text("编辑配置 · ${targetEdit.name}") },
            text = {
                OutlinedTextField(
                    value = editingYamlText,
                    onValueChange = { editingYamlText = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(340.dp),
                    textStyle = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace
                    )
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    onSaveYaml(targetEdit, editingYamlText)
                    editingProfile = null
                }) {
                    Text("保存")
                }
            },
            dismissButton = {
                TextButton(onClick = { editingProfile = null }) {
                    Text("取消")
                }
            }
        )
    }
}

@Composable
private fun ProfileCard(
    profile: ProfileItem,
    isActive: Boolean,
    onSelect: () -> Unit,
    onUpdate: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val border = if (isActive) BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary) else null

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onSelect),
        shape = RoundedCornerShape(18.dp),
        border = border,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = isActive, onClick = onSelect)
                Spacer(Modifier.width(4.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = profile.name,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val nodeInfo = if (profile.nodeCount > 0) " · ${profile.nodeCount} 个节点" else ""
                    Text(
                        text = (if (profile.url.isNotBlank()) "远程订阅" else "本地/节点") +
                            "$nodeInfo · ${FormatUtils.formatDate(profile.updatedAt)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (profile.url.isNotBlank()) {
                    IconButton(onClick = onUpdate) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "更新订阅")
                    }
                }
                IconButton(onClick = onEdit) {
                    Icon(Icons.Rounded.Edit, contentDescription = "编辑 YAML")
                }
                IconButton(onClick = onDelete) {
                    Icon(
                        Icons.Rounded.DeleteOutline,
                        contentDescription = "删除配置",
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            }

            if (profile.totalBytes > 0L) {
                val used = profile.uploadBytes + profile.downloadBytes
                val progress = (used.toFloat() / profile.totalBytes.toFloat()).coerceIn(0f, 1f)
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "已用 ${FormatUtils.formatBytes(used)} / ${FormatUtils.formatBytes(profile.totalBytes)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "到期 ${FormatUtils.formatDate(profile.expireTimestamp * 1000L)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun ImportSubscriptionDialog(
    onDismiss: () -> Unit,
    onConfirm: (name: String, url: String) -> Unit
) {
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("导入订阅或节点链接") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("配置名称（可选）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text("订阅链接或单/多行节点链接") },
                    placeholder = { Text("支持 https:// 订阅，或 vmess / vless / ss / trojan / hy2 链接") },
                    maxLines = 5,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(name, url) },
                enabled = url.isNotBlank()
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
