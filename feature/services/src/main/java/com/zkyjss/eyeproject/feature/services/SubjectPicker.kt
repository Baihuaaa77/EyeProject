package com.zkyjss.eyeproject.feature.services

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.zkyjss.eyeproject.core.designsystem.theme.EyeGamePalette
import com.zkyjss.eyeproject.core.designsystem.theme.EyeShapes
import com.zkyjss.eyeproject.core.designsystem.theme.LocalEyeColors
import com.zkyjss.eyeproject.core.designsystem.theme.LocalEyeTypography
import com.zkyjss.eyeproject.core.ui.component.*

/** 测前交互复用当前测试的音量、语速与振动设置。选项只反馈轻触，不读选项内容。 */
internal class IntakeFlow(
    private val voice: ScreeningVoice? = null,
    private val settings: TestSettings? = null,
    private val output: AndroidTestFeedback? = null,
    val scroll: ScrollState? = null,
) {
    private var pageIndex by mutableIntStateOf(-1)
    var page: Int
        get() = pageIndex
        set(value) {
            if (value != pageIndex) voice?.stop()
            pageIndex = value
        }
    var greeted = false
    fun cue(text: String) {
        if (settings?.speechEnabled == true && text.isNotBlank()) voice?.speak(text)
    }
    fun tap(next: Boolean = false) {
        val config = settings ?: return
        val cue = if (next) ScreeningFeedbackCue.PHASE else ScreeningFeedbackCue.ANSWER
        output?.play(cue, config.soundEnabled, config.hapticsEnabled, config.soundVolume, config.hapticStrength) {
            voice?.pauseForFeedback(cue.microphonePauseMs.toLong())
        }
    }
    fun back() { if (page >= 0) { tap(); page-- } }
}

/** 入口保留三项游戏的场景，小屏问卷只保留紧凑的进度条，给选项留出空间。 */
@Composable
private fun IntakeArt(kind: String) {
    val scene = if (kind == "STRABISMUS") GameLandscape.FOREST else GameLandscape.LAKE
    val height = if ((LocalTestViewport.current?.height ?: 700.dp) < 620.dp) 88.dp else 122.dp
    LandscapeCanvas(scene, Modifier.fillMaxWidth().height(height).clip(EyeShapes.large)) {
        val h = size.height
        val x = size.width * .5f
        if (scene == GameLandscape.FOREST) {
            drawMoonlitFirefly(Offset(x, h * .52f), h * .23f, .2f)
            drawMoonlitFirefly(Offset(x - h * .8f, h * .65f), h * .09f, .45f)
            drawMoonlitFirefly(Offset(x + h * .87f, h * .32f), h * .075f, .7f)
        } else {
            drawPottedSprout(Offset(x - h * .49f, h * .91f), h / 155f, 2, false, .25f)
            val center = Offset(x + h * .42f, h * .59f)
            val r = h * .25f
            drawDropletMascot(center, r, cheer = .12f)
            if (kind == "PRESBYOPIA") {
                val ink = EyeGamePalette.Sprout.arrowDark
                val left = center + Offset(-.26f * r, .22f * r)
                val right = center + Offset(.26f * r, .22f * r)
                for (p in listOf(left, right)) drawCircle(ink, r * .23f, p, style = androidx.compose.ui.graphics.drawscope.Stroke(r * .055f))
                drawLine(ink, left + Offset(.23f * r, 0f), right - Offset(.23f * r, 0f), r * .05f)
            }
        }
    }
}

@Composable
private fun IntakeLink(text: String, action: () -> Unit) {
    val colors = LocalEyeColors.current
    Box(Modifier.heightIn(min = 48.dp).clip(EyeShapes.medium).clickable(role = Role.Button, onClick = action)
        .padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
        EyeText(text, style = LocalEyeTypography.current.label, color = colors.primary)
    }
}

@Composable
internal fun SubjectPicker(
    kind: String,
    subjects: List<SubjectProfile>,
    selectedId: String?,
    onPick: (SubjectProfile) -> Unit,
    onEdit: (String?) -> Unit,
    onSkip: () -> Unit,
    nowMs: Long = System.currentTimeMillis(),
    onContinue: () -> Unit = {},
    flow: IntakeFlow = remember { IntakeFlow() },
    initial: Map<String, String> = emptyMap(),
    onConfirm: (Map<String, String>) -> Unit = {},
    onGuestConfirm: ((Map<String, String>) -> Unit)? = null,
) {
    var practiceOpen by rememberSaveable { mutableStateOf(false) }
    val practice = when (kind) {
        "DRY_EYE" -> EyeOfflineSession.GARDEN
        "STRABISMUS" -> EyeOfflineSession.FIREFLY
        "COLOR_VISION" -> EyeOfflineSession.COLOR
        "PRESBYOPIA" -> EyeOfflineSession.POST
        else -> null
    }
    var guest by rememberSaveable { mutableStateOf(false) }
    val colors = LocalEyeColors.current
    val type = LocalEyeTypography.current
    val selected = subjects.firstOrNull { it.id == selectedId && !guest }
    var selectedVersion by remember(selectedId) { mutableStateOf(selected?.updatedAt) }
    LaunchedEffect(selected?.updatedAt, selectedId) {
        if (selected != null && selectedVersion != null && selectedVersion != selected.updatedAt) onPick(selected)
        selectedVersion = selected?.updatedAt
    }
    val missing = selected?.let { SubjectProfiles.missing(kind, it, nowMs) }.orEmpty()
    val canAsk = if (guest) onGuestConfirm != null else selected != null && missing.isEmpty() && PreTestCheck.needed(kind)
    if (flow.page >= 0 && canAsk) {
        BackHandler { flow.back() }
        PreTestQuestions(kind, if (guest) "guest" else selectedId!!, if (guest) emptyMap() else initial,
            flow, if (guest) checkNotNull(onGuestConfirm) else onConfirm)
        return
    }
    LaunchedEffect(kind) {
        flow.page = -1
        flow.scroll?.scrollTo(0)
        if (!flow.greeted) {
            flow.greeted = true
            flow.cue(PreTestCheck.welcome(kind))
        }
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (kind != "COLOR_VISION") IntakeArt(kind)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            EyeText("选择测试者", Modifier.weight(1f), style = type.title, color = colors.textPrimary)
            IntakeLink("添加家庭成员") { flow.tap(); onEdit(null) }
        }
        subjects.forEach { member ->
            val name = member.nickname.ifBlank { SubjectProfiles.relationLabel(member.relation) }
            val detail = listOfNotNull(SubjectProfiles.relationLabel(member.relation),
                SubjectProfiles.age(member.fields, nowMs)?.let { "$it 岁" }).joinToString(" · ")
            EyeOptionRow(name, detail, selected?.id == member.id, false) {
                flow.tap()
                guest = false
                if (member.id != selectedId) onPick(member)
            }
        }
        EyeOptionRow("访客", if (kind == "PRESBYOPIA") "无需建档，仅测近视力和多距离视力" else "无需建档，保留本次记录",
            guest, false) { flow.tap(); guest = true }
        if (selected != null) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                EyeText(if (missing.isEmpty()) "将保存到该成员的记录"
                    else "需补充：${missing.joinToString("、")}", Modifier.weight(1f), style = type.bodySecondary, color = colors.textSecondary)
                IntakeLink(if ("出生年份" in missing) "补充出生年份" else "编辑资料") { flow.tap(); onEdit(selected.id) }
            }
        }
        EyeButton(if (canAsk) "开始答题" else "继续自测", EyeButtonRole.PRIMARY, {
            flow.tap(true)
            when {
                canAsk -> flow.page = 0
                guest -> onSkip()
                else -> onContinue()
            }
        }, Modifier.fillMaxWidth(), enabled = guest || (selected != null && missing.isEmpty()))
        if (guest && onGuestConfirm != null) IntakeLink("跳过症状直接测试") { flow.tap(); onSkip() }
        if (kind == "STRABISMUS") EyeText("视频只存本机，可在测试记录回看、导出。", style = type.bodySecondary, color = colors.textSecondary)
        if (practice != null) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                IntakeLink(if (practice == EyeOfflineSession.COLOR) "试玩 · 不存记录" else "无相机试玩 · 不存记录") {
                    flow.tap(); practiceOpen = true
                }
            }
        }
    }
    if (practiceOpen && practice != null) EyeOfflineSessionPage(practice, { practiceOpen = false })
}

@Composable
internal fun PreTestQuestions(kind: String, subjectId: String, initial: Map<String, String>,
    flow: IntakeFlow, onConfirm: (Map<String, String>) -> Unit) {
    val colors = LocalEyeColors.current
    val type = LocalEyeTypography.current
    var answers by remember(subjectId) { mutableStateOf(initial) }
    val questions = PreTestCheck.visible(kind, answers)
    val index = flow.page.coerceIn(0, questions.lastIndex)
    val q = questions[index]
    val answer = answers[q.key].orEmpty()
    val last = index == questions.lastIndex
    LaunchedEffect(subjectId, index, q.key) {
        if (flow.page == index) flow.cue(q.title)
        flow.scroll?.scrollTo(0)
    }
    Column(Modifier.fillMaxWidth().padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        if ((LocalTestViewport.current?.height ?: 700.dp) >= 640.dp && LocalDensity.current.fontScale <= 1.2f) IntakeArt(kind)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            EyeText("测前快问", Modifier.weight(1f), style = type.label, color = colors.textSecondary)
            EyeText("${index + 1} / ${questions.size}", style = type.subtitle, color = colors.primary)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            repeat(questions.size) { n ->
                Box(Modifier.weight(1f).height(5.dp).clip(EyeShapes.chip).background(if (n <= index) colors.primary else colors.borderSubtle))
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            EyeText(q.title, style = type.title, color = colors.textPrimary)
            if (q.multiple) EyeText("可多选", style = type.label, color = colors.textSecondary)
        }
        val options = q.options.orEmpty()
        val grid = options.size > 5 && LocalDensity.current.fontScale <= 1.2f
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            options.chunked(if (grid) 2 else 1).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    row.forEach { option ->
                        Box(Modifier.weight(1f)) {
                            EyeOptionRow(option, null, "、$option、" in "、$answer、", q.multiple, dense = grid) {
                                flow.tap()
                                answers = PreTestCheck.choose(kind, answers, q.key, option)
                            }
                        }
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            EyeButton(if (index == 0) "重新选人" else "上一题", EyeButtonRole.SECONDARY, flow::back, Modifier.weight(1f))
            EyeButton(if (last) "开始测试" else "下一题", EyeButtonRole.PRIMARY, {
                if (last) {
                    flow.tap(true)
                    onConfirm(PreTestCheck.clean(kind, answers))
                } else {
                    flow.tap(true)
                    flow.page = index + 1
                }
            }, Modifier.weight(1.5f), enabled = answer.isNotBlank() && (!last || PreTestCheck.complete(kind, answers)))
        }
    }
}
