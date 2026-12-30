package com.zkyjss.eyeproject.feature.services

/** 40 cm 近视力自适应选档。探测只决定下一档，成绩必须由同一眼同一档至少三次正确支持。 */
internal object NearAcuity {
    val levels = listOf(0.1f, 0.2f, 0.3f, 0.4f, 0.5f, 0.6f, 0.8f, 1.0f)
    const val START = 0.5f
    private const val QUICK_MS = 1800L

    fun groups(answers: List<VisionAnswer>, eye: VisionEye) =
        answers.filter { it.step == ScreeningStep.NEAR_VISION && it.eye == eye }.groupBy { it.level }

    private fun passed(trials: List<VisionAnswer>) = trials.take(4).count { it.correct } >= 3

    fun threshold(answers: List<VisionAnswer>, eye: VisionEye) =
        groups(answers, eye).filterValues(::passed).keys.maxOrNull()

    fun complete(answers: List<VisionAnswer>, eye: VisionEye): Boolean {
        val groups = groups(answers, eye)
        return groups.values.any(::passed) || groups[levels.first()].orEmpty().count { !it.correct } >= 2
    }

    /** 两错后最多只剩两对，三对后已必过。回访探测档时沿用原答案，最多四题。 */
    fun next(answers: List<VisionAnswer>, eye: VisionEye, current: Float, ceiling: Int): Float? {
        val groups = groups(answers, eye)
        val low = levels.indexOfLast { passed(groups[it].orEmpty()) }
        val failed = levels.indexOfFirst { groups[it].orEmpty().count { a -> !a.correct } >= 2 }
        val high = minOf(ceiling, if (failed >= 0) failed - 1 else levels.lastIndex)
        if (high <= low) return null
        val index = levels.indexOf(current)
        val trials = groups[current].orEmpty()
        val probe = trials.size == 2 && trials.all { it.correct && it.latencyMs in 1..QUICK_MS } &&
            trials.first().expectedDirection != trials.last().expectedDirection
        val next = when {
            index > high -> if (high < levels.indexOf(START) && low < 0 && index == failed) (high + 1) / 2 else high
            index == low || probe && index < high -> minOf(high, index + 2)
            else -> index
        }
        return levels[next]
    }
}
