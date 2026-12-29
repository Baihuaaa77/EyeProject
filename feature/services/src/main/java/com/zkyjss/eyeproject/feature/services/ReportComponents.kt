package com.zkyjss.eyeproject.feature.services

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.zkyjss.eyeproject.core.designsystem.theme.EyeColors
import com.zkyjss.eyeproject.core.designsystem.theme.EyeShapes
import com.zkyjss.eyeproject.core.designsystem.theme.LocalEyeColors
import com.zkyjss.eyeproject.core.designsystem.theme.LocalEyeTypography
import com.zkyjss.eyeproject.core.ui.component.AiCardState
import com.zkyjss.eyeproject.core.ui.component.AiExplanationCard
import com.zkyjss.eyeproject.core.ui.component.EyeButton
import com.zkyjss.eyeproject.core.ui.component.EyeButtonRole
import com.zkyjss.eyeproject.core.ui.component.EyeFullScreenPage
import com.zkyjss.eyeproject.core.ui.component.EyeHeroCard
import com.zkyjss.eyeproject.core.ui.component.EyeSubPage
import com.zkyjss.eyeproject.core.ui.component.EyeText
import com.zkyjss.eyeproject.core.ui.component.eyeGlass

private fun EyeColors.toneFor(level: ScreeningRiskLevel): Color = when (level) {
    ScreeningRiskLevel.LOW -> success
    ScreeningRiskLevel.MEDIUM -> warning
    ScreeningRiskLevel.HIGH -> danger
    ScreeningRiskLevel.UNCERTAIN -> primary
    ScreeningRiskLevel.UNKNOWN -> textSecondary
}

/** 先看结论和各项读数，再看补充资料。所有开始新测试的操作都放在报告末尾。 */
@Composable
internal fun ResultReportView(
    report: ResultReport,
    onExport: (() -> Unit)?,
    actions: @Composable ColumnScope.() -> Unit,
    aiCard: AiCardState? = null,
    onExplain: (agreeFirst: Boolean) -> Unit = {},
    saveError: String? = null,
    topBanner: (@Composable () -> Unit)? = null,
    extraData: @Composable ColumnScope.() -> Unit = {},
) {
    var dataOpen by rememberSaveable { mutableStateOf(false) }
    val colors = LocalEyeColors.current
    val typography = LocalEyeTypography.current
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        ResultHero(report)
        if (saveError != null) EyeText(saveError, style = typography.body, color = colors.danger)
        if (report.readings.isNotEmpty()) ReadingPanel(report.readings)
        if (!report.valid && report.problems.isNotEmpty()) {
            EyeText("数据不足的环节与原因", style = typography.subtitle, color = colors.textPrimary)
            report.problems.distinct().forEach { reason ->
                EyeText("· $reason", style = typography.body, color = colors.textPrimary)
            }
        }
        topBanner?.invoke()
        if (aiCard != null) AiExplanationCard(aiCard, onGenerate = { onExplain(false) }, onAgree = { onExplain(true) })
        if (onExport != null && LocalDensity.current.fontScale > 1.15f) {
            EyeButton("查看本次数据", EyeButtonRole.SECONDARY, { dataOpen = true }, Modifier.fillMaxWidth())
            EyeButton("导出数据", EyeButtonRole.SECONDARY, onExport, Modifier.fillMaxWidth())
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                EyeButton("查看本次数据", EyeButtonRole.SECONDARY, { dataOpen = true }, Modifier.weight(1f))
                if (onExport != null) EyeButton("导出数据", EyeButtonRole.SECONDARY, onExport, Modifier.weight(1f))
            }
        }
        EyeText(ResultReports.FOOTNOTE, Modifier.fillMaxWidth(), textAlign = TextAlign.Center,
            style = typography.bodySecondary, color = colors.textSecondary)
        actions()
    }
    if (dataOpen) EyeFullScreenPage({ dataOpen = false }) {
        EyeSubPage("本次测试数据", { dataOpen = false }) { DataSheetContent(report, onExport, extraData) }
    }
}

@Composable
private fun ResultHero(report: ResultReport) {
    val colors = LocalEyeColors.current
    val typography = LocalEyeTypography.current
    val tone = colors.toneFor(report.level)
    val count = report.readings.count { it.status == EvidenceStatus.ABNORMAL }
    EyeHeroCard(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.size(8.dp).background(tone, CircleShape))
            EyeText(report.dataStatus, Modifier.weight(1f), style = typography.label, color = colors.textSecondary)
            if (count > 0) EyeText("$count 项需关注", style = typography.label, color = colors.danger,
                modifier = Modifier.clip(EyeShapes.chip).background(colors.dangerSoft).padding(horizontal = 10.dp, vertical = 4.dp))
        }
        val title = buildAnnotatedString {
            val split = report.title.lastIndexOf('：') + 1
            append(report.title.take(split))
            withStyle(SpanStyle(color = if (split > 0) tone else colors.textPrimary)) { append(report.title.drop(split)) }
        }
        val compact = report.title.length > 8 || LocalDensity.current.fontScale > 1.12f
        EyeText(title, Modifier.semantics { heading() }, style = if (compact) typography.title else typography.headline,
            color = colors.textPrimary)
        EyeText(report.advice, style = typography.body, color = colors.textPrimary)
    }
}

/** 常规宽度保持数值对齐。字体放大时，把读数放在项目名下，判断仍与本行关联。 */
@Composable
private fun ReadingPanel(readings: List<ResultReading>) {
    val colors = LocalEyeColors.current
    val typography = LocalEyeTypography.current
    BoxWithConstraints(Modifier.fillMaxWidth().eyeGlass(colors, EyeShapes.large).padding(horizontal = 16.dp, vertical = 6.dp)) {
        val compact = maxWidth < 302.dp * LocalDensity.current.fontScale
        Column(Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                EyeText("测试指标", Modifier.weight(1f).semantics { heading() }, style = typography.subtitle, color = colors.textPrimary)
                EyeText("判断依据", style = typography.label, color = colors.textSecondary)
            }
            readings.forEach { item ->
                Box(Modifier.fillMaxWidth().height(1.dp).background(colors.borderSubtle))
                val (strong, soft) = when (item.status) {
                    EvidenceStatus.NORMAL -> colors.success to colors.successSoft
                    EvidenceStatus.ABNORMAL -> colors.danger to colors.dangerSoft
                    EvidenceStatus.UNCERTAIN -> colors.warning to colors.warningSoft
                    EvidenceStatus.UNAVAILABLE -> colors.textSecondary to colors.neutralSoft
                }
                val badge: @Composable () -> Unit = {
                    EyeText(item.verdict, style = typography.label, color = strong,
                        modifier = Modifier.clip(EyeShapes.chip).background(soft).padding(horizontal = 10.dp, vertical = 4.dp))
                }
                val rowModifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.padding(vertical = 13.dp)
                if (item.rounds.isNotEmpty()) {
                    Column(rowModifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            EyeText(item.label, Modifier.weight(1f), style = typography.body, color = colors.textPrimary)
                            badge()
                        }
                        val values: @Composable () -> Unit = {
                            item.rounds.forEach { value ->
                                EyeText(value.replace(' ', '\u00a0'), if (compact) Modifier.fillMaxWidth() else Modifier,
                                    style = typography.subtitle, color = colors.textPrimary)
                            }
                        }
                        if (compact) Column(verticalArrangement = Arrangement.spacedBy(4.dp)) { values() }
                        else FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)) { values() }
                    }
                    return@forEach
                }
                Row(rowModifier,
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val valueColor = if (item.status == EvidenceStatus.ABNORMAL) strong else colors.textPrimary
                    if (compact) {
                        Column(Modifier.weight(1f)) {
                            EyeText(item.label, style = typography.body, color = colors.textSecondary)
                            EyeText(item.value, style = typography.subtitle, color = valueColor)
                        }
                    } else {
                        EyeText(item.label, Modifier.weight(1.3f), style = typography.body, color = colors.textPrimary)
                        EyeText(item.value, Modifier.weight(1f), style = typography.subtitle, color = valueColor,
                            textAlign = TextAlign.End)
                    }
                    Box(if (compact) Modifier else Modifier.weight(0.8f), contentAlignment = Alignment.CenterEnd) {
                        badge()
                    }
                }
            }
        }
    }
}

/** 二级页保留读数、作答和测试条件，专业分析仍可通过完整记录导出。 */
@Composable
private fun DataSheetContent(report: ResultReport, onExport: (() -> Unit)?, extraData: @Composable ColumnScope.() -> Unit) {
    val colors = LocalEyeColors.current
    val typography = LocalEyeTypography.current
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        report.userSections.forEach { section ->
            DataPanel(section.title) {
                section.rows.forEach { row ->
                    if (row.label.isEmpty()) EyeText(row.value, style = typography.body, color = colors.textSecondary)
                    else Row(Modifier.fillMaxWidth().heightIn(min = 28.dp), verticalAlignment = Alignment.CenterVertically) {
                        EyeText(row.label, Modifier.weight(1f), style = typography.body, color = colors.textSecondary)
                        EyeText(row.value, Modifier.weight(1.2f), style = typography.body, color = colors.textPrimary, textAlign = TextAlign.End)
                    }
                }
            }
        }
        if (report.readings.isNotEmpty()) extraData()
        if (onExport != null) EyeButton("导出完整数据", EyeButtonRole.SECONDARY, onExport, Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
internal fun DataPanel(title: String, content: @Composable ColumnScope.() -> Unit) {
    val colors = LocalEyeColors.current
    Column(
        Modifier.fillMaxWidth().eyeGlass(colors, EyeShapes.large).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        EyeText(title, style = LocalEyeTypography.current.subtitle, color = colors.textPrimary)
        content()
    }
}
