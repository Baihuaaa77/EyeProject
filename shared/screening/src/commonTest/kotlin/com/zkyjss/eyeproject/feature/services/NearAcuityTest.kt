package com.zkyjss.eyeproject.feature.services

import kotlin.test.*

class NearAcuityTest {
    private val eye = VisionEye.BOTH
    private fun answer(level: Float, index: Int, correct: Boolean, ms: Long = 700L) =
        VisionAnswer(ScreeningStep.NEAR_VISION, 40f, level, index % 4,
            if (correct) index % 4 else -1, correct, ms, 20f, eye)

    @Test fun probingDoesNotCountAsPassing() {
        val first = List(2) { answer(.5f, it, true) }
        assertNull(NearAcuity.threshold(first, eye))
        assertFalse(NearAcuity.complete(first, eye))
        assertEquals(.8f, NearAcuity.next(first, eye, .5f, 7))
        assertEquals(.5f, NearAcuity.next(first.map { it.copy(latencyMs = 2300) }, eye, .5f, 7))
        val failed = first + List(2) { answer(.8f, it, false) } + List(2) { answer(.6f, it, false) }
        assertEquals(.5f, NearAcuity.next(failed, eye, .6f, 7))
        assertNull(NearAcuity.next(failed + answer(.5f, 2, true), eye, .5f, 7))
    }

    @Test fun exactThresholdForEveryIdealObserverAndScreenCeiling() {
        for (ceiling in NearAcuity.levels.indices) for (limit in -1..7) for (ms in listOf(650L, 2400L)) {
            val answers = mutableListOf<VisionAnswer>()
            var current = NearAcuity.START
            while (true) {
                val index = NearAcuity.levels.indexOf(current)
                if (index <= ceiling) answers.add(answer(current, answers.size, index <= limit, ms))
                assertTrue(answers.size <= 18)
                current = NearAcuity.next(answers, eye, current, ceiling) ?: break
            }
            assertEquals(NearAcuity.levels.getOrNull(minOf(limit, ceiling)), NearAcuity.threshold(answers, eye))
            assertTrue(NearAcuity.complete(answers, eye))
            assertTrue(answers.groupBy { it.level }.values.all { it.size <= 4 })
            if (ceiling == 5 && limit >= 5 && ms == 650L) assertEquals(5, answers.size)
        }
    }

    @Test fun physicalSizeAndMinimumStroke() {
        val display = DisplayGeometry(1170, 2532, 460f, 460f)
        for (cm in listOf(25f, 33f, 40f, 50f, 67f)) for (level in NearAcuity.levels) {
            val target = OptotypeGeometry.calculate(display, level, cm)
            val mm = target.sizePx * 25.4 / 460
            val arcMinutes = 2 * kotlin.math.atan(mm / (20 * cm)) * 180 * 60 / kotlin.math.PI
            assertEquals(5.0 / level, arcMinutes, .0001)
            assertEquals(target.sizePx / 5, target.strokePx, .0001f)
            assertEquals(target.strokePx >= 3, target.displayable)
        }
        assertEquals(1.16355, OptotypeGeometry.calculate(display, .5f, 40f).sizePx * 25.4 / 460, .0001)
    }

    @Test fun pushNeedsThreeFreshDistancesStrictlyBelowTwelve() {
        val tracker = ScreeningDistanceTracker()
        listOf(11.8f, 12f, 11.9f, 11.8f).forEachIndexed { i, d -> tracker.addPushFrame(30L * i, d) }
        assertFalse(tracker.belowPushMinimum(90))
        tracker.addPushFrame(120, 11.9f)
        assertTrue(tracker.belowPushMinimum(120))
        tracker.addPushFrame(150, 0f)
        assertFalse(tracker.belowPushMinimum(150))
    }

    @Test fun blurCommandsOnlyDuringPush() {
        for (phrase in listOf("模糊", "看 不 清", "看不清了", "开始模糊了", "不清楚"))
            assertEquals(VoiceCommand.Blur, VoiceCommandParser.parsePush(phrase))
        for (phrase in listOf("没模糊", "还没看不清", "跳过", "不知道", ScreeningInstructions.pushSpeech))
            assertNull(VoiceCommandParser.parsePush(phrase))
        assertTrue(VoiceCommandParser.mentions(ScreeningInstructions.pushSpeech, VoiceCommand.Blur))
        assertEquals(VoiceCommand.Unsure, VoiceCommandParser.parse("看不清"))
    }
}
