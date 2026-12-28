package com.zkyjss.strabismusclinical

import android.content.ClipData
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.zkyjss.eyeproject.core.designsystem.theme.EyeClinical as Ink
import com.zkyjss.eyeproject.core.designsystem.theme.EyeSpacing as Gap
import com.zkyjss.eyeproject.strabismuslab.ClinicalRecord
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.*

@Composable
internal fun RecordsScreen(back: () -> Unit, export: () -> Unit) {
    val context = LocalContext.current
    val files = remember { ClinicalFiles(context.applicationContext) }
    val time = remember { DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault()) }
    val scope = rememberCoroutineScope()
    var rows by remember { mutableStateOf<List<ClinicalRecord>>(emptyList()) }
    var chosen by remember { mutableStateOf(setOf<String>()) }
    var message by remember { mutableStateOf("正在读取…") }
    var packing by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        try {
            rows = withContext(Dispatchers.IO) { files.records() }
            message = if (rows.isEmpty()) "暂无测试记录" else ""
        } catch (_: Exception) { message = "无法读取记录，请检查本机存储" }
    }
    BackHandler { if (!packing) back() }
    Column(Modifier.fillMaxSize().padding(horizontal = Gap.lg)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = back, enabled = !packing) { Text("返回", style = Ink.body) }
            Spacer(Modifier.weight(1f))
            Text("测试记录", style = Ink.heading, color = Ink.primary)
            Spacer(Modifier.weight(1f))
            TextButton(onClick = export, enabled = rows.isNotEmpty() && !packing) {
                Text("另存全部", style = Ink.small)
            }
        }
        if (rows.isNotEmpty()) Text("设备 ${rows.first().subject.substring(3, 7)}  ·  ${rows.size} 例  ·  可点选分享",
            color = Ink.secondary, style = Ink.small, modifier = Modifier.padding(vertical = Gap.sm))
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Gap.sm)) {
            items(rows, key = { it.subject }) { row ->
                val checked = row.subject in chosen
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
                    .background(if (checked) Ink.accent.copy(alpha = .12f) else Ink.surface)
                    .toggleable(checked, enabled = !packing, role = Role.Checkbox) {
                        chosen = if (it) chosen + row.subject else chosen - row.subject
                    }.padding(Gap.md), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Gap.xs)) {
                        Text("${row.subject.takeLast(4)}   ${row.wear}   ${row.count}/2",
                            color = Ink.primary, style = Ink.heading)
                        Text(row.reference, color = Ink.accent, style = Ink.body)
                        row.attempts.forEach {
                            Text(it.label + "   " + time.format(Instant.ofEpochMilli(it.timeMs)),
                                style = Ink.small, color = Ink.secondary)
                        }
                    }
                    Checkbox(checked, onCheckedChange = null)
                }
            }
        }
        if (message.isNotEmpty()) Text(message, style = Ink.body, color = Ink.warn)
        if (rows.isNotEmpty()) {
            Text("包含面部视频和 SPCT，请核对接收人", style = Ink.small, color = Ink.secondary,
                modifier = Modifier.padding(vertical = Gap.md))
            val label = if (chosen.isEmpty()) "打包分享全部（${rows.size} 例）" else "打包分享所选（${chosen.size} 例）"
            Primary(if (packing) "正在打包…" else label, enabled = !packing) {
                if (!packing) {
                    packing = true
                    message = ""
                    val names = rows.filter { chosen.isEmpty() || it.subject in chosen }.flatMap { it.folders }.toSet()
                    scope.launch {
                        try {
                            val uri = withContext(Dispatchers.IO) { files.share(names) }
                            val send = Intent(Intent.ACTION_SEND).apply {
                                type = "application/zip"
                                putExtra(Intent.EXTRA_STREAM, uri)
                                clipData = ClipData.newRawUri("ClinicalS1", uri)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            context.startActivity(Intent.createChooser(send, "选择授权接收人"))
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            message = "打包或分享失败，请检查空间或另存全部"
                        } finally { packing = false }
                    }
                }
            }
        }
        Spacer(Modifier.height(Gap.lg))
    }
}
