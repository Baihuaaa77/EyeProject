package com.zkyjss.eyeproject.strabismuslab

import kotlin.math.*

internal fun FloatArray.at(x: Double, y: Double): Double {
    val i = x.toInt()
    val j = y.toInt()
    if (i !in 0 until W-1 || j !in 0 until H-1) return 0.0
    val k = j*W+i
    val fx = x-i
    val fy = y-j
    return (this[k]*(1-fx)+this[k+1]*fx)*(1-fy) + (this[k+W]*(1-fx)+this[k+W+1]*fx)*fy
}

internal fun gaussian(sigma: Double): DoubleArray {
    val r = (4*sigma).roundToInt()
    val kernel = DoubleArray(2*r+1) { exp(-(it-r).toDouble().pow(2)/(2*sigma*sigma)) }
    val sum = kernel.sum()
    return DoubleArray(kernel.size) { kernel[it]/sum }
}

private fun FloatArray.blur(sigma: Double): FloatArray {
    val k = gaussian(sigma)
    val r = k.size/2
    val temp = FloatArray(N)
    val out = FloatArray(N)
    for (j in 0 until H) for (i in 0 until W) {
        var sum = 0.0
        for (t in k.indices) sum += k[t]*this[j*W+(i+t-r).coerceIn(0,W-1)]
        temp[j*W+i] = sum.toFloat()
    }
    for (j in 0 until H) for (i in 0 until W) {
        var sum = 0.0
        for (t in k.indices) sum += k[t]*temp[(j+t-r).coerceIn(0,H-1)*W+i]
        out[j*W+i] = sum.toFloat()
    }
    return out
}

internal fun dog(img: FloatArray): FloatArray {
    val a = img.blur(0.9)
    val b = img.blur(3.4)
    return FloatArray(N) { a[it]-b[it] }
}

internal data class IrisCircle(val p: XY, val radius: Double, val confidence: Double)

/** EXP-022 三弧径向梯度与 3B 分割联合求圆。双眼共用半径，圆心分别拟合。 */
private class LimbField(src: FloatArray, mask: EyeMask) {
    val gx = FloatArray(N)
    val gy = FloatArray(N)
    val saturation = FloatArray(N)
    init {
        val img = src.blur(1.0)
        val iris = mask.iris.blur(1.0)
        val lid = mask.upperLid.blur(1.0)
        fun sobel(im: FloatArray, i: Int, d: Int, t: Int) =
            (im[i+d+t]+2*im[i+d]+im[i+d-t]-im[i-d+t]-2*im[i-d]-im[i-d-t])/8f
        for (j in 1 until H-1) for (k in 1 until W-1) {
            val i = j*W+k
            val w = 14f*(1-0.85f*lid[i]).coerceIn(0.15f,1f)
            gx[i] = sobel(img,i,1,W)-w*sobel(iris,i,1,W)
            gy[i] = sobel(img,i,W,1)-w*sobel(iris,i,W,1)
            saturation[i] = (1-(src[i]-215)/40).coerceIn(0.2f,1f)
        }
    }
    private val values = DoubleArray(53)
    private fun score(x: Double, y: Double, r: Double): Double {
        if (x-r < 1 || x+r >= W-2 || y+r >= H-2 || y-r*0.5 < 1) return -1e9
        for (k in arc.indices) {
            val a = arc[k]
            val u = x+a.x*r
            val v = y+a.y*r
            values[k] = (gx.at(u,v)*a.x+gy.at(u,v)*a.y)*saturation.at(u,v)
        }
        values.sort(0,17)
        values.sort(17,34)
        values.sort(34,53)
        val right = values[8]
        val left = values[25]
        val bottom = values[43]
        if (left <= 0.4 || right <= 0.4) return -1e9
        val tri = if (bottom > 0.4) (left*right*bottom).pow(1.0/3) else 0.72*sqrt(left*right)
        return tri - 0.14*hypot(x-CX,y-CY)
    }
    fun best(r: Double, seed: XY, fine: Boolean): IrisCircle {
        val step = if (fine) 0.25 else 1.0
        val dx = if (fine) 5 else 7
        var best = IrisCircle(seed,r,-1e9)
        for (j in -5..5) for (i in -dx..dx) {
            val x = seed.x+i*step
            val y = seed.y+j*step
            val s = score(x,y,r)
            if (s > best.confidence) best = IrisCircle(XY(x,y),r,s)
        }
        return best
    }
    companion object {
        val arc = buildList {
            fun part(lo: Int, hi: Int, n: Int) {
                for (i in 0 until n) {
                    val angle = (lo+(hi-lo)*i.toDouble()/(n-1))*PI/180
                    add(XY(cos(angle),sin(angle)))
                }
            }
            part(-26,28,17)
            part(152,206,17)
            part(44,136,19)
        }
    }
}

internal fun sharedCircles(left: FloatArray, right: FloatArray, radius: Double, net: EyeNetworks): Pair<IrisCircle,IrisCircle>? {
    val a = LimbField(left, net.iris(left.image()) ?: return null)
    val b = LimbField(right, net.iris(right.image()) ?: return null)
    var score = -1e8
    var best: Pair<IrisCircle,IrisCircle>? = null
    fun search(r: Double, seed: Pair<IrisCircle,IrisCircle>?) {
        if (r !in 10.0..(H*0.45)) return
        val l = a.best(r,seed?.first?.p ?: center,seed != null)
        val rEye = b.best(r,seed?.second?.p ?: center,seed != null)
        if (l.confidence+rEye.confidence > score) {
            best = l to rEye
            score = l.confidence+rEye.confidence
        }
    }
    val lo = max(10.0,0.90*radius)
    val hi = min(H*0.45,1.14*radius)
    if (hi < lo) return null
    for (k in 0..10) search(lo+(hi-lo)*k/10,null)
    val seed = best ?: return null
    for (i in -3..3) search(seed.first.radius+i*0.25,seed)
    return best
}
