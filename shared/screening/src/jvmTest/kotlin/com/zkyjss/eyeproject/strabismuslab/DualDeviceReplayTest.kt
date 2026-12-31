package com.zkyjss.eyeproject.strabismuslab

import com.zkyjss.eyeproject.core.model.EyeRegion
import java.io.DataInputStream
import java.io.File
import kotlin.math.hypot
import kotlin.test.*
import kotlinx.serialization.json.*

/** EXP-232 真机验收。只有显式提供本地科研树路径时才运行，原始输入和参考结果均只读。 */
class DualDeviceReplayTest {
    private fun File.input() = DataInputStream(inputStream().buffered())
    private fun File.rows() = Json.parseToJsonElement(readText()).jsonArray.map { it.jsonObject }
    private fun JsonObject.number(key: String) = getValue(key).jsonPrimitive.double
    private fun model(name: String) = checkNotNull(javaClass.getResourceAsStream("/$name.onnx")).use { it.readBytes() }

    private data class Eye(val x: Float, val y: Float, val d: Float, val patch: EyeRegion, val open: Boolean)

    private fun DataInputStream.eye(scale: Float): Eye? {
        if (!readBoolean()) return null
        val x = readFloat()
        val y = readFloat()
        val d = readFloat()
        val u = readInt()
        val v = readInt()
        val open = readBoolean()
        val bytes = ByteArray(EyeRegion.WIDTH*EyeRegion.HEIGHT)
        readFully(bytes)
        return Eye(x,y,d,EyeRegion(u,v,scale,bytes),open)
    }

    private fun replay(file: File, net: EyeNetworks, shift: Int) = file.input().use { input ->
        val start = input.readLong()
        val f = input.readDouble()
        val w = input.readInt()
        val h = input.readInt()
        val scale = input.readFloat()
        val ticks = List(input.readInt().also { require(it in 1..64) }) {
            SymmetricDisplayTick(input.readLong(),input.readInt(),input.readInt())
        }
        val frames = List(input.readInt().also { require(it in 1..1000) }) {
            val ms = input.readLong()
            val cm = input.readFloat()
            val exp = input.readDouble()
            val a = input.eye(scale)
            val b = input.eye(scale)
            SymmetricObsFrame(ms,cm,exp,-1f,w,h,a?.x,a?.y,a?.d,a?.patch,a?.open==true,
                b?.x,b?.y,b?.d,b?.patch,b?.open==true)
        }
        check(input.read()==-1)
        val n = frames.takeWhile { it.timeMs<start+4000 }.size
        val rows = if (shift==0) frames else frames.mapIndexed { i,row ->
            if (i<n) row else frames[n+(i-n+shift)%(frames.size-n)].copy(timeMs=row.timeMs)
        }
        SymmetricDualCodeAnalyzer.analyzeStage(rows,ticks,start,LabCameraIntrinsics(f,f,w*.5,h*.5,0.0,27.0),false,net)
    }

    private fun compare(eye: SymmetricEyeSolution?, ref: JsonObject, geometry: DoubleArray?, label: String) {
        assertEquals(ref.getValue("accepted").jsonPrimitive.boolean,eye?.codeVerified==true,label)
        val pick = ref["pick"]?.jsonObject
        assertEquals(pick!=null,eye?.evidence!=null,label)
        if (pick==null) return
        val actual = assertNotNull(eye,label)
        val ev = assertNotNull(actual.evidence,label)
        val order = ref.getValue("orders").jsonArray.first().jsonObject
        assertEquals(pick.number("lag"),actual.verificationLagMs,label)
        assertEquals(ref.number("candidates").toInt(),ev.candidates,label)
        assertEquals(pick.getValue("counts").jsonArray.map { it.jsonPrimitive.int },
            listOf(actual.offFrames,actual.l1Frames,actual.l2Frames),label)
        assertEquals(ref.number("train"),actual.trainR,.001,label)
        assertEquals(ref.number("held"),actual.heldOutR,.001,label)
        assertEquals(ref.number("wrong"),actual.maxWrongR,.001,label)
        assertEquals(ref.number("dir1"),ev.earlyPolarity,.001,label)
        assertEquals(ref.number("dir2"),ev.latePolarity,.001,label)
        assertEquals(order.number("identity"),ev.orderScore,.001,label)
        if (label.startsWith("0/")) assertEquals(order.number("rank").toInt(),ev.orderRank,label)
        val g = assertNotNull(geometry,label)
        val x = listOf(actual.glint1RelX,actual.glint2RelX)
        val y = listOf(actual.glint1RelY,actual.glint2RelY)
        pick.getValue("points").jsonArray.forEachIndexed { i,pt ->
            val dx = g[0]+g[2]*(x[i]-actual.irisRefineShiftRelX)-pt.jsonArray[0].jsonPrimitive.double
            val dy = g[1]+g[2]*(y[i]-actual.irisRefineShiftRelY)-pt.jsonArray[1].jsonPrimitive.double
            assertTrue(hypot(dx,dy)<.001,label)
        }
    }

    @Test fun matchesIndependentDecoder() {
        val root = System.getenv("EYE_V40_REPLAY")?.let { File(it,"build") } ?: return
        val index = root.resolve("exp230/index.json").rows().associateBy { it.number("id").toInt() }
        OrtEyeNetworks(model("glint"),model("iris")).use { net ->
            for (tag in listOf("0","30","60","v40")) {
                val other = tag=="v40"
                val base = if (other) root.resolve("exp231/cross-source/build") else root
                val records = root.resolve("exp232/results-$tag.json").rows().filter {
                    other || index.getValue(it.number("id").toInt())["group"]?.jsonPrimitive?.content=="双灯V40"
                }
                assertEquals(if (other) 82 else 62,records.size)
                var passed = 0
                for (ref in records) {
                    val id = ref.number("id").toInt()
                    val key = if (other) id else index.getValue(id).number("exp229").toInt()
                    val s = replay(base.resolve("exp230/packs/$key.bin"),net,tag.toIntOrNull() ?: 0)
                    val ok = s!=null && s.bothCodeVerified && s.bothSpatialVerified
                    assertEquals(ref.getValue("passed").jsonPrimitive.boolean,ok,"$tag/$id")
                    if (ok) passed++
                    // 参考几何只在分析完成后用来换算坐标系，绝不传入检测入口。
                    val geometry = if (s==null) null else base.resolve("exp231/optics/$key.bin").input().use { input ->
                        repeat(8) { input.readDouble() }
                        List(2) {
                            DoubleArray(19) { input.readDouble() }.also {
                                input.skipNBytes(5L*W*H*4)
                            }
                        }
                    }
                    compare(s?.left,ref.getValue("L").jsonObject,geometry?.get(0),"$tag/$id/L")
                    compare(s?.right,ref.getValue("R").jsonObject,geometry?.get(1),"$tag/$id/R")
                    ref.getValue("axis").jsonArray.firstOrNull()?.let {
                        assertEquals(it.jsonPrimitive.int,(s?.left?.evidence?.axisVotes ?: 0)+
                            (s?.right?.evidence?.axisVotes ?: 0),"$tag/$id")
                    }
                }
                assertEquals(if (tag=="0") 56 else 0,passed,tag)
            }
        }
    }
}
