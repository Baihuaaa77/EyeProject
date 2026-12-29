package com.zkyjss.eyeproject.strabismuslab

import com.zkyjss.eyeproject.core.model.EyeRegion
import kotlin.test.*

class DualCodeTimingTest {
    private val ticks = (0..63).map {
        SymmetricDisplayTick(1000L + 125*it + if (it % 3 == 0) 9 else 0, it,
            SymmetricDualCodeProtocol.PER_ON_CHIP_SLOTS[it])
    }
    private val clock = DualCodeTiming(ticks, 5000L)
    private fun frame(t: Long, cm: Float = 33f) = SymmetricObsFrame(
        t,cm,0.020,-1f,2160,3840,1360f,1920f,80f,null,true,940f,1920f,80f,null,true)

    @Test fun exposureStraddlingRealDisplayCallbackIsExcludedFromMeans() {
        val change = ticks[6].timeMs
        assertEquals(-1,clock.slot(frame(change+40),40.0))
        assertEquals(2,clock.slot(frame(change+19),40.0))
        assertEquals(0,clock.slot(frame(change+61),40.0))
        assertEquals(0.0,clock.level(frame(change+40),40.0,0))
        assertEquals(0,SymmetricDualCodeProtocol.slotAt(8000))
    }

    @Test fun freezeTrainingAndRejectUnrelatedHeldOutCode() {
        val pos = XY(80.0,48.0)
        val p2 = XY(80.0,51.0)
        fun track(shift: Int): EyeTrack {
            val observations = (0 until 240).map { i ->
                val t = 1000L+i*100/3
                val chip = ticks.lastOrNull { it.timeMs <= t-40 }?.chip
                val slot = if (chip == null) 0 else ticks[(chip+if(t<5000) 0 else shift)%64].slot
                val image = ByteArray(N) { 28 }
                // 固定亮斑比真实双灯更亮，模拟网络给出了高置信度的错误坐标。
                image[40*W+90] = 249.toByte()
                image[43*W+90] = 247.toByte()
                if (slot > 0) image[(if(slot==1) 48 else 51)*W+80] = 180.toByte()
                AlignedEye(frame(t),pos,pos,image,800.0,0.0)
            }
            return EyeTrack(observations,20.0,true,0.5)
        }
        val a = track(0)
        val b = track(7)
        val dark = FloatArray(N) { 28f }
        val pass = assertNotNull(clock.verify(a,dark,pos,p2))
        val fail = assertNotNull(clock.verify(b,dark,pos,p2))
        assertEquals(pass.lag,fail.lag)
        assertEquals(pass.train,fail.train)
        assertTrue(pass.passed)
        assertFalse(fail.passed)
        assertEquals(clock.fit(a),clock.fit(b))
        val net = object : EyeNetworks {
            override fun iris(gray: ByteArray): EyeMask = error("已有虹膜位置")
            var calls = 0
            override fun glint(on: ByteArray, off: ByteArray) =
                floatArrayOf(90f, if (calls++ % 2 == 0) 40f else 43f, .99f)
        }
        fun solve(trace: EyeTrack) = assertNotNull(trace.means(clock,40.0)?.solve(clock,IrisCircle(pos,20.0,10.0),3.0,net))
        val recovered = solve(a)
        assertFalse(recovered.neuralGlint)
        assertTrue(kotlin.math.abs(recovered.glint1RelX) < .02)
        assertTrue(recovered.codeVerified && recovered.spatialVerified)
        assertFalse(solve(b).codeVerified)

    }

    @Test fun allFarObservationsOutsideWorkingDistanceAreExcludedBeforeInference() {
        val crop = EyeRegion(0,0,0.5f,ByteArray(EyeRegion.WIDTH*EyeRegion.HEIGHT))
        val samples = (0..237).map { frame(1000L+it*33,38.52f).copy(leftPatch=crop,rightPatch=crop) }
        val backend = object : EyeNetworks {
            override fun iris(gray: ByteArray): EyeMask = error("越界帧进入网络")
            override fun glint(on: ByteArray, off: ByteArray): FloatArray = error("越界帧进入网络")
        }
        assertNull(SymmetricDualCodeAnalyzer.analyzeStage(samples,ticks,1000L,
            LabCameraIntrinsics(2604.0,2604.0,1080.0,1920.0),true,backend,1500))
    }

    @Test fun commonReflectionShiftIsNotRelativeDeviation() {
        val camera = LabCameraIntrinsics(2618.0,2618.0,1080.0,1920.0)
        val solution = assertNotNull(CornealOptics3D.solveBinocular(
            1363.4,1893.6,1348.4,1895.5,80.4,952.9,1900.4,937.9,1902.3,82.2,camera,-1.0,false))
        assertTrue(kotlin.math.abs(solution.hdeAsymmetryPrism) > 100.0)
        val zero = HorizontalZero(0.0, 0.0, 0.0)
        assertTrue(kotlin.math.abs(zero.correct(solution.hdeVergencePrism)!!) < 10.0)
        for (relative in listOf(-8.90, 0.0, 8.90)) assertEquals(relative, zero.correct(relative)!!, 1e-6)
    }
}
