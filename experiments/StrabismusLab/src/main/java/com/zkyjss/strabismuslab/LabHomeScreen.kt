package com.zkyjss.strabismuslab

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

@Composable
internal fun LabHomeScreen(
    feedback: LabAndroidFeedback,
    historySize: Int,
    onOpen: (LabWorkspace) -> Unit,
    onHistory: () -> Unit,
) {
    var voice by remember { mutableStateOf(feedback.voiceEnabled) }
    var cues by remember { mutableStateOf(feedback.soundHapticsEnabled) }
    Column(
        Modifier.fillMaxSize().background(LabColors.canvas).safeDrawingPadding()
            .verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("StrabismusLab", style = LabType.title)
            Text("斜视研究采集工作台", style = LabType.body, color = LabColors.inkSecondary)
        }
        listOf(LabWorkspace.NEAR, LabWorkspace.INTERNAL, LabWorkspace.BENCH, LabWorkspace.CLINICAL, LabWorkspace.FULL_SCREEN).forEachIndexed { i, section ->
            val accent = when (section) {
                LabWorkspace.BENCH -> LabColors.caution
                LabWorkspace.CLINICAL -> LabColors.verified
                LabWorkspace.FULL_SCREEN -> LabColors.caution
                else -> LabColors.accent
            }
            Row(
                Modifier.fillMaxWidth().clip(LabShapes.card)
                    .background(if (i == 0) LabColors.accentSoft else LabColors.surface)
                    .border(1.dp, if (i == 0) LabColors.accent.copy(alpha = 0.35f) else LabColors.hairline, LabShapes.card)
                    .clickable(role = Role.Button) { onOpen(section) }.padding(18.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("0" + (i + 1), style = LabType.metricMono, color = accent)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(section.title, style = if (i == 0) LabType.title else LabType.section)
                    Text(section.detail, style = LabType.body, color = LabColors.inkSecondary)
                }
                LabVectorIcon(LabGlyph.PLAY, tint = accent, size = 16.dp)
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(onClick = onHistory, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                Text("测量报告 · $historySize", style = LabType.body)
            }
            OutlinedButton(onClick = { onOpen(LabWorkspace.CUSTOM) }, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                Text("自定义协议", style = LabType.body)
            }
        }
        LabCard("语音与辅助") {
            Row(
                Modifier.fillMaxWidth().toggleable(voice, role = Role.Switch, onValueChange = {
                    voice = it
                    feedback.voiceEnabled = it
                }), verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("中文语音引导", Modifier.weight(1f), style = LabType.body)
                Switch(checked = voice, onCheckedChange = null, modifier = Modifier.heightIn(min = 48.dp))
            }
            Row(
                Modifier.fillMaxWidth().toggleable(cues, role = Role.Switch, onValueChange = {
                    cues = it
                    feedback.soundHapticsEnabled = it
                }), verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("提示音与触感反馈", Modifier.weight(1f), style = LabType.body)
                Switch(checked = cues, onCheckedChange = null, modifier = Modifier.heightIn(min = 48.dp))
            }
            OutlinedButton(
                onClick = {
                    feedback.play(LabAndroidFeedback.Cue.CONFIRM)
                    feedback.speak("请看中央小点，保持手机平稳")
                },
                enabled = voice || cues,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) { Text("试听与测试触感", style = LabType.body) }
        }
    }
}
