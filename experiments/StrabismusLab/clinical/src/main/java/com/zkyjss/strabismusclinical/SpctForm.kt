package com.zkyjss.strabismusclinical

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.zkyjss.eyeproject.core.designsystem.theme.EyeClinical as Ink
import com.zkyjss.eyeproject.core.designsystem.theme.EyeSpacing as Gap
import com.zkyjss.eyeproject.strabismuslab.ClinicalSpct
import com.zkyjss.eyeproject.strabismuslab.SpctInput

@Composable
internal fun SpctForm(entry: SpctInput, update: (SpctInput) -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Gap.sm)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("SPCT", style = Ink.heading, color = Ink.primary)
            Spacer(Modifier.width(Gap.sm))
            Text("33 cm · 可跳过", style = Ink.small, color = Ink.secondary, modifier = Modifier.weight(1f))
            if (!entry.empty) TextButton(onClick = { update(ClinicalSpct.blank()) }) {
                Text("清空", style = Ink.small, color = Ink.accent)
            }
        }
        Axis(false, entry, update)
        Axis(true, entry, update)
        if (!entry.ready) Text("请选两轴方向并填正数，未检查的轴选「未测」。", style = Ink.small, color = Ink.warn)
    }
}

@Composable
private fun Axis(vertical: Boolean, entry: SpctInput, update: (SpctInput) -> Unit) {
    val direction = if (vertical) entry.vertical else entry.horizontal
    val value = if (vertical) entry.vAmount else entry.hAmount
    val choices = if (vertical) listOf("0", "右高", "左高", "未测") else listOf("0", "内", "外", "未测")
    val focus = LocalFocusManager.current
    val requester = remember { FocusRequester() }
    Text(if (vertical) "垂直 · 按患者左右" else "水平", style = Ink.body, color = Ink.primary)
    Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(Gap.xs)) {
        for (option in choices) {
            val selected = option == direction
            Box(Modifier.weight(1f).clip(RoundedCornerShape(13.dp))
                .background(if (selected) Ink.accent else Ink.elevated)
                .selectable(selected, role = Role.RadioButton) {
                    focus.clearFocus()
                    update(entry.choose(vertical, option))
                }.heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
                Text(if (option == "0") "0Δ" else option,
                    color = if (selected) Ink.onAccent else Ink.primary, style = Ink.body)
            }
        }
    }
    if (direction.isNotEmpty() && direction != "0" && direction != "未测") {
        OutlinedTextField(value, { update(entry.enter(vertical, it)) },
            modifier = Modifier.fillMaxWidth().focusRequester(requester),
            textStyle = Ink.body.copy(fontFamily = Ink.digits.fontFamily),
            label = { Text(if (vertical) "垂直值" else "水平值", style = Ink.small) },
            suffix = { Text("Δ", style = Ink.body) }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }))
        LaunchedEffect(direction) { requester.requestFocus() }
    }
}
