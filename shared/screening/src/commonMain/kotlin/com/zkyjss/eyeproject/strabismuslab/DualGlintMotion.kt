package com.zkyjss.eyeproject.strabismuslab

import kotlin.math.*

/** EXP-232 固定使用虹膜对齐眼区的中间 120×88，所有坐标仍是 160×96 的像素。 */
private const val R = 21
private const val D = 7
private const val SIDE = 2*(R+D)+1
private const val SEARCH = 2*D+1
private const val TEMPLATE = 2*R+1

internal fun reflectPixel(i: Int, first: Int, last: Int) = when {
    i < first -> 2*first-i
    i > last -> 2*last-i
    else -> i
}

/** 对称、可分离高斯，只计算需要的方形窗口，工作区在同一眼内反复使用。 */
internal class GlintBlur(private val size: Int, sigma: Double, private val radius: Int) {
    private val kernel = DoubleArray(radius+1) { exp(-.5*it*it/(sigma*sigma)) }.let { k ->
        val norm = 2*k.sum()-k[0]
        FloatArray(k.size) { (k[it]/norm).toFloat() }
    }
    private val pitch = size+2*radius
    private val input = FloatArray(pitch*pitch)
    private val rows = FloatArray(size*pitch)
    private val output = FloatArray(size*size)
    private val index = IntArray(pitch) { reflectPixel(it-radius,0,size-1) }

    fun patch(image: FloatArray): FloatArray {
        for (y in index.indices) {
            val row = index[y]*size
            for (x in index.indices) input[y*pitch+x] = image[row+index[x]]
        }
        return filter()
    }

    fun texture(image: ByteArray, cx: Int, cy: Int): FloatArray {
        for (y in 0 until pitch) {
            val row = reflectPixel(cy+y-pitch/2,4,91)*W
            for (x in 0 until pitch) {
                input[y*pitch+x] = image[row+reflectPixel(cx+x-pitch/2,20,139)].gray().toFloat()
            }
        }
        return filter()
    }

    private fun filter(): FloatArray {
        for (y in 0 until pitch) for (x in 0 until size) {
            val j = y*pitch+x+radius
            var v = input[j]*kernel[0]
            for (k in 1..radius) v += kernel[k]*(input[j-k]+input[j+k])
            rows[y*size+x] = v
        }
        for (i in output.indices) {
            val j = i+radius*size
            var v = rows[j]*kernel[0]
            for (k in 1..radius) v += kernel[k]*(rows[j-k*size]+rows[j+k*size])
            output[i] = v
        }
        return output
    }
}

/** 与离线逆映射一致，先量化到 1/32 像素。半补偿直接从原图取样，避免二次插值。 */
internal class GlintShift(private val image: ByteArray, delta: XY, private val scale: Double) {
    private fun fixed(v: Double) = (round((v*scale).toFloat().toDouble()*1024).toInt()+16) shr 5
    private val x = fixed(delta.x)
    private val y = fixed(delta.y)
    private val fx = x and 31
    private val fy = y and 31

    fun read(x0: Int, y0: Int, width: Int, height: Int, out: FloatArray) {
        var i = 0
        val left = x0+(x shr 5)
        val top = y0+(y shr 5)
        for (dy in 0 until height) {
            val a = (top+dy).coerceIn(4,91)*W
            val b = (top+dy+1).coerceIn(4,91)*W
            for (dx in 0 until width) {
                val l = (left+dx).coerceIn(20,139)
                val r = (left+dx+1).coerceIn(20,139)
                val u = image[a+l].gray()*(32-fx)+image[a+r].gray()*fx
                val v = image[b+l].gray()*(32-fx)+image[b+r].gray()*fx
                out[i++] = (u*(32-fy)+v*fy)*(1f/1024)
            }
        }
    }

    fun rounded(buffer: FloatArray): ByteArray {
        read(20,4,120,88,buffer)
        val out = ByteArray(N)
        for (j in 0 until 88) for (i in 0 until 120) {
            out[(j+4)*W+20+i] = round(buffer[j*120+i]).toInt().toByte()
        }
        return out
    }
}

private fun median3(a: Double, b: Double, c: Double) = b.coerceIn(min(a,c),max(a,c))

/** 前段纹理中值作模板。第二次定位运动时屏蔽中心 16 像素，映光本身不能带动跟踪。 */
internal fun glintFlow(frames: List<AlignedEye>, split: Int, point: XY, masked: Boolean): List<XY> {
    val px = round(point.x).toInt()
    val py = round(point.y).toInt()
    val cx = px.coerceIn(50,109)
    val cy = py.coerceIn(34,61)
    val small = GlintBlur(SIDE,.7,3)
    val large = GlintBlur(SIDE,3.6,15)
    val images = Array(frames.size) { i ->
        val a = small.texture(frames[i].image,cx,cy)
        val b = large.texture(frames[i].image,cx,cy)
        FloatArray(a.size) { tanh((a[it]-b[it])/14f) }
    }
    val index = IntArray(TEMPLATE*TEMPLATE)
    val wt = FloatArray(index.size)
    val ref = FloatArray(index.size)
    val samples = FloatArray(split)
    var norm = 0.0
    var count = 0
    for (y in -R..R) for (x in -R..R) {
        val u = x+cx-px
        val v = y+cy-py
        if (masked && u*u+v*v <= 16*16) continue
        val j = (y+R)*SIDE+x+R
        for (i in samples.indices) samples[i] = images[i][j+D*SIDE+D]
        samples.sort()
        val m = (samples[(split-1)/2]+samples[split/2])*.5f
        val w = exp(-.9*(x*x+y*y)/(R*R)).toFloat()
        index[count] = j
        wt[count] = w
        ref[count++] = w*m
        norm += w*m*m
    }
    val scores = DoubleArray(SEARCH*SEARCH)
    val squares = FloatArray(SIDE*SIDE)
    val raw = images.map { g ->
        for (i in g.indices) squares[i] = g[i]*g[i]
        var best = 0
        // 15 个水平偏移每三列一组。索引和模板只读一次，逐列保持相同的累加次序。
        var j = 0
        while (j<scores.size) {
            val base = j/SEARCH*SIDE+j%SEARCH
            var a = 0.0
            var b = 0.0
            var c = 0.0
            var u = 0.0
            var v = 0.0
            var w = 0.0
            for (i in 0 until count) {
                val k = base+index[i]
                val r = ref[i]
                val t = wt[i]
                a += r*g[k]
                b += r*g[k+1]
                c += r*g[k+2]
                u += t*squares[k]
                v += t*squares[k+1]
                w += t*squares[k+2]
            }
            scores[j] = a/sqrt(max(.0001,norm*u))
            scores[j+1] = b/sqrt(max(.0001,norm*v))
            scores[j+2] = c/sqrt(max(.0001,norm*w))
            j += 3
        }
        for (k in scores.indices) {
            val x = k%SEARCH-D
            val y = k/SEARCH-D
            scores[k] -= .003*(x*x+y*y)
            if (scores[k]>scores[best]) best = k
        }
        fun subpixel(d: Int): Double {
            val a = scores[max(0,best-d)]
            val b = scores[min(scores.lastIndex,best+d)]
            return (.5*(a-b)/min(-1e-6,a+b-2*scores[best])).coerceIn(-.5,.5)
        }
        XY(best%SEARCH-D+subpixel(1),best/SEARCH-D+subpixel(SEARCH))*((scores[best]-.06)/.3).coerceIn(0.0,1.0)
    }
    // 前后半程分别平滑，禁止后一半首帧改变前一半的轨迹和基准。
    val smooth = raw.mapIndexed { i,b ->
        val a = raw[if (i==0 || i==split) i else i-1]
        val c = raw[if (i+1==split || i==raw.lastIndex) i else i+1]
        b*.68+XY(median3(a.x,b.x,c.x),median3(a.y,b.y,c.y))*.32
    }
    val origin = smooth.take(split).middle()
    return smooth.map { it-origin }
}
