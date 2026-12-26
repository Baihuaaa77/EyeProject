package com.zkyjss.eyeproject.core.designsystem.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/** 固定暗色光学采集语义令牌，和科研版 LabColors、iOS LabPalette 对齐，不依赖产品主题。 */
object EyeClinical {
    val canvas = Color(0xFF090C10)
    val black = Color.Black
    val white = Color.White
    val surface = Color(0xFF12171F)
    val elevated = Color(0xFF1A212C)
    val line = Color(0xFF334155)
    val primary = Color(0xFFF1F5F9)
    val secondary = Color(0xFF94A3B8)
    val accent = Color(0xFF38BDF8)
    val onAccent = Color(0xFF06131D)
    val ready = Color(0xFF22C55E)
    val warn = Color(0xFFFBBF24)
    val title = TextStyle(fontSize = 32.sp, lineHeight = 42.sp, fontWeight = FontWeight.Bold)
    val heading = TextStyle(fontSize = 22.sp, lineHeight = 31.sp, fontWeight = FontWeight.SemiBold)
    val body = TextStyle(fontSize = 18.sp, lineHeight = 26.sp, fontWeight = FontWeight.Medium)
    val small = TextStyle(fontSize = 16.sp, lineHeight = 23.sp, fontWeight = FontWeight.Medium)
    val digits = title.copy(fontFamily = FontFamily.Monospace, fontFeatureSettings = EYE_TABULAR_NUMBERS)
    val number = digits.copy(fontSize = 72.sp, lineHeight = 88.sp)
}
