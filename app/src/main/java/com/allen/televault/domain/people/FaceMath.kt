package com.allen.televault.domain.people

import kotlin.math.*

internal data class FaceBox(val x: Float, val y: Float, val width: Float, val height: Float, val score: Float, val landmarks: FloatArray)

internal object FaceMath {
    const val VERSION = "yunet2023-sface2021-v1"
    const val MATCH_THRESHOLD = .45f
    const val MATCH_MARGIN = .08f

    fun normalized(vector: FloatArray): FloatArray {
        require(vector.size == 128 && vector.all(Float::isFinite)) { "Invalid face feature." }
        val norm = sqrt(vector.sumOf { it.toDouble() * it }).toFloat()
        require(norm > 1e-6f) { "Empty face feature." }
        return FloatArray(vector.size) { vector[it] / norm }
    }

    fun cosine(a: FloatArray, b: FloatArray): Float = a.indices.sumOf { a[it].toDouble() * b[it] }.toFloat().coerceIn(-1f, 1f)

    /** Ambiguous matches stay separate; user correction takes precedence over guessing. */
    fun bestGroup(vector: FloatArray, prototypes: Map<String, FloatArray>, excluded: Set<String>): String? {
        val scores = prototypes.asSequence().filter { it.key !in excluded }.map { it.key to cosine(vector, it.value) }.sortedByDescending { it.second }.take(2).toList()
        val best = scores.firstOrNull() ?: return null
        return best.first.takeIf { best.second >= MATCH_THRESHOLD && (scores.size == 1 || best.second - scores[1].second >= MATCH_MARGIN) }
    }

    fun suppress(boxes: List<FaceBox>): List<FaceBox> {
        val kept = mutableListOf<FaceBox>()
        for (box in boxes.sortedByDescending { it.score }.take(500)) {
            if (kept.none { overlap(it, box) > .3f }) kept += box
            if (kept.size == 20) break
        }
        return kept
    }

    private fun overlap(a: FaceBox, b: FaceBox): Float {
        val area = (min(a.x + a.width, b.x + b.width) - max(a.x, b.x)).coerceAtLeast(0f) *
            (min(a.y + a.height, b.y + b.height) - max(a.y, b.y)).coerceAtLeast(0f)
        return area / (a.width * a.height + b.width * b.height - area).coerceAtLeast(1f)
    }

    /** Least-squares, rotation/scale/translation only. Returns canonical -> source transform. */
    fun alignment(points: FloatArray): FloatArray {
        require(points.size == 10 && points.all(Float::isFinite))
        val target = floatArrayOf(38.2946f, 51.6963f, 73.5318f, 51.5014f, 56.0252f, 71.7366f, 41.5493f, 92.3655f, 70.7299f, 92.2041f)
        val sx = (0..4).sumOf { points[it * 2].toDouble() }.toFloat() / 5
        val sy = (0..4).sumOf { points[it * 2 + 1].toDouble() }.toFloat() / 5
        val dx = (0..4).sumOf { target[it * 2].toDouble() }.toFloat() / 5
        val dy = (0..4).sumOf { target[it * 2 + 1].toDouble() }.toFloat() / 5
        var dot = 0f; var cross = 0f; var denominator = 0f
        for (i in 0..4) {
            val x = points[2 * i] - sx; val y = points[2 * i + 1] - sy
            val u = target[2 * i] - dx; val v = target[2 * i + 1] - dy
            dot += x * u + y * v; cross += x * v - y * u; denominator += x * x + y * y
        }
        require(denominator > 1e-4f)
        val a = dot / denominator; val b = cross / denominator
        val norm = a * a + b * b
        require(norm > 1e-8f)
        val tx = dx - a * sx + b * sy; val ty = dy - b * sx - a * sy
        return floatArrayOf(a / norm, b / norm, (-a * tx - b * ty) / norm, -b / norm, a / norm, (b * tx - a * ty) / norm)
    }

    fun sample(pixels: IntArray, width: Int, height: Int, x: Float, y: Float, channel: Int): Float {
        if (x < 0 || y < 0 || x > width - 1 || y > height - 1) return 0f
        val left = x.toInt(); val top = y.toInt(); val right = min(left + 1, width - 1); val bottom = min(top + 1, height - 1)
        val fx = x - left; val fy = y - top
        fun color(xx: Int, yy: Int) = ((pixels[yy * width + xx] shr channel) and 255).toFloat()
        return (color(left, top) * (1 - fx) + color(right, top) * fx) * (1 - fy) +
            (color(left, bottom) * (1 - fx) + color(right, bottom) * fx) * fy
    }
}
