package com.zkyjss.eyeproject.strabismuslab

import kotlin.math.*
import kotlin.random.Random

/** 3B 的最大连通虹膜，闭运算后从外部巩膜向内找可见弧，不使用镜片反光孔洞。 */
private fun outerEdges(labels: ByteArray): List<XY> {
    val queue = IntArray(N)
    val seen = BooleanArray(N)
    val adjacent = intArrayOf(-W-1,-W,-W+1,-1,1,W-1,W,W+1)
    var largest = IntArray(0)
    for (start in labels.indices) {
        if (labels[start].toInt() != 2 || seen[start]) continue
        var head = 0
        var tail = 1
        seen[start] = true
        queue[0] = start
        while (head < tail) {
            val k = queue[head++]
            for (offset in adjacent) {
                val q = k+offset
                if (q !in 0 until N || abs(q%W-k%W)>1 || seen[q] || labels[q].toInt() != 2) continue
                seen[q] = true
                queue[tail++] = q
            }
        }
        if (tail > largest.size) largest = queue.copyOf(tail)
    }
    if (largest.size < 20) return emptyList()
    val dilated = BooleanArray(N)
    for (k in largest) if (k in W until N-W && k%W in 1 until W-1) {
        dilated[k] = true
        for (d in adjacent) dilated[k+d] = true
    }
    val filled = BooleanArray(N)
    for (i in W until N-W) {
        if (dilated[i] && i%W in 1 until W-1 && adjacent.all { dilated[i+it] }) filled[i] = true
    }
    val outside = BooleanArray(N)
    val cross = intArrayOf(1,-1,W,-W)
    var tail = 1
    var head = 0
    outside[0] = true
    queue[0] = 0
    while (head < tail) {
        val k = queue[head++]
        for (offset in cross) {
            val q = k+offset
            if (q !in 0 until N || outside[q] || filled[q]) continue
            outside[q] = true
            queue[tail++] = q
        }
    }
    return buildList {
        for (i in W until N-W) if (filled[i] && cross.any { outside[i+it] } &&
            adjacent.any { outside[i+it] && labels[i+it].toInt() == 1 }) {
            add(XY((i%W-CX)/20.0,(i/W-CY)/20.0))
        }
    }
}

private data class Ellipse(
    val origin: XY, val major: Double, val minor: Double, val a: Double, val b: Double, val c: Double,
) {
    fun error(p: XY): Double {
        val x = p.x-origin.x
        val y = p.y-origin.y
        return abs(sqrt(max(0.0,a*x*x+b*x*y+c*y*y))-1)*minor/2
    }
}

private fun determinant(u: Double,v: Double,w: Double,x: Double,y: Double,z: Double) =
    u*(x*z-y*y)-v*(v*z-w*y)+w*(v*y-w*x)

/** 带椭圆约束的直接最小二乘。消去线性项后，只需求解三阶矩阵的非负特征值。 */
private fun fit(points: List<XY>): Ellipse? {
    val s = Array(6) { DoubleArray(6) }
    for ((x,y) in points) {
        val basis = doubleArrayOf(x*x,x*y,y*y,x,y,1.0)
        for (i in 0..5) for (j in 0..5) s[i][j] += basis[i]*basis[j]
    }
    for (i in 3..5) {
        val d = s[i][i]
        if (abs(d)<1e-10) return null
        for (j in 0..5) s[i][j] /= d
        for (row in 0..5) if (row != i) {
            val k = s[row][i]
            for (j in 0..5) s[row][j] -= k*s[i][j]
        }
    }
    val aa = s[0][0]
    val ab = s[0][1]
    val ac = s[0][2]
    val bb = s[1][1]
    val bc = s[1][2]
    val cc = s[2][2]
    var low = 0.0
    var high = aa+bb+cc+1
    repeat(42) {
        val mid = (low+high)/2
        if (determinant(aa,ab,ac-2*mid,bb+mid,bc,cc)>0) low = mid else high = mid
    }
    val a = ab*bc-(ac-2*low)*(bb+low)
    val b = (ac-2*low)*ab-aa*bc
    val c = aa*(bb+low)-ab*ab
    val det = 4*a*c-b*b
    if (det <= 1e-16) return null
    fun term(i: Int) = -(a*s[i][0]+b*s[i][1]+c*s[i][2])
    val d = term(3)
    val e = term(4)
    val ox = (b*e-2*c*d)/det
    val oy = (b*d-2*a*e)/det
    val scale = -(term(5)+(d*ox+e*oy)/2)
    val delta = hypot(a-c,b)
    val major = 40*sqrt(2*scale/(a+c-delta))
    val minor = 40*sqrt(2*scale/(a+c+delta))
    if (major !in 12.0..(H*0.93) || minor !in 12.0..major || minor/major < 0.72 ||
        abs(ox)*20 >= CX || abs(oy)*20 >= CY) return null
    return Ellipse(XY(ox,oy),major,minor,a/scale,b/scale,c/scale)
}

internal fun visibleEllipse(labels: ByteArray): Pair<XY,Double>? {
    val edge = outerEdges(labels)
    if (edge.size < 20 || edge.last().y-edge.first().y < 0.4) return null
    val random = Random(0)
    val indices = edge.indices.toMutableList()
    var best = emptyList<XY>()
    var bestError = Double.MAX_VALUE
    repeat(25) { trial ->
        val subset = if (trial == 0) edge else List(10) { i ->
            val j = random.nextInt(i,indices.size)
            val k = indices[j]
            indices[j] = indices[i]
            indices[i] = k
            edge[k]
        }
        val ellipse = fit(subset) ?: return@repeat
        val errors = edge.map { ellipse.error(it) }
        val inliers = edge.filterIndexed { i, _ -> errors[i] < 1.8 }
        if (inliers.size < best.size) return@repeat
        val err = errors.mid()
        if (inliers.size > best.size || err < bestError) {
            best = inliers
            bestError = err
        }
    }
    if (best.size < max(18.0,edge.size*0.65)) return null
    val result = fit(best) ?: return null
    if (sqrt(best.sumOf { result.error(it).pow(2) }/best.size)>1.65) return null
    return result.origin*20.0 to result.major
}
