package com.hexapinta.app

import android.graphics.Bitmap
import android.graphics.Color
import java.util.ArrayDeque

object CircleDetector {
    data class Circle(val x: Int, val y: Int, val r: Int, val color: Int)

    data class DetectionParams(
        val maxWorkSize: Int = 800,
        val colorTolerance: Int = 25,
        val minArea: Int = 500,
        val circMin: Float = 0.3f,
        val aspectMin: Float = 0.5f,
        val aspectMax: Float = 2.0f,
        val maxCircles: Int = 32
    )

    fun detectColors(bmp: Bitmap, params: DetectionParams = DetectionParams()): List<Circle> {
        val work = fitToMax(bmp, params.maxWorkSize)
        val w = work.width
        val h = work.height
        val scaleX = bmp.width.toFloat() / w
        val scaleY = bmp.height.toFloat() / h

        val pixels = IntArray(w * h)
        work.getPixels(pixels, 0, w, 0, 0, w, h)

        val isColor = BooleanArray(w * h)
        for (i in pixels.indices) {
            val c = pixels[i]
            val r = Color.red(c)
            val g = Color.green(c)
            val b = Color.blue(c)
            isColor[i] = (abs(r - g) > params.colorTolerance) ||
                    (abs(g - b) > params.colorTolerance) ||
                    (abs(r - b) > params.colorTolerance)
        }

        val visited = BooleanArray(w * h)
        val found = ArrayList<Circle>()

        for (i in pixels.indices) {
            if (found.size >= params.maxCircles) break
            if (!isColor[i] || visited[i]) continue

            val region = floodFillMask(isColor, visited, i, w, h)
            if (region.size < params.minArea) continue

            var minX = Int.MAX_VALUE; var maxX = Int.MIN_VALUE
            var minY = Int.MAX_VALUE; var maxY = Int.MIN_VALUE
            var sumX = 0L; var sumY = 0L
            for (idx in region) {
                val x = idx % w
                val y = idx / w
                minX = min(minX, x); maxX = max(maxX, x)
                minY = min(minY, y); maxY = max(maxY, y)
                sumX += x; sumY += y
            }
            val regionW = maxX - minX + 1
            val regionH = maxY - minY + 1
            val area = region.size.toDouble()
            val box = (regionW * regionH).toDouble()
            val fill = if (box > 0) area / box else 0.0
            val aspect = regionW.toFloat() / regionH.toFloat().coerceAtLeast(1f)

            val cx = (sumX / region.size).toInt()
            val cy = (sumY / region.size).toInt()

            if (fill >= params.circMin && aspect in params.aspectMin..params.aspectMax) {
                val rad = Math.round(((regionW + regionH) / 2f) / 2f).coerceAtLeast(1)
                val origX = (cx * scaleX).toInt().coerceIn(0, bmp.width - 1)
                val origY = (cy * scaleY).toInt().coerceIn(0, bmp.height - 1)
                val origRad = (rad * Math.min(scaleX, scaleY)).toInt().coerceAtLeast(1)
                val centerColor = sampleCenterColor(bmp, origX, origY, origRad)
                found.add(Circle(origX, origY, origRad, centerColor))
            }
        }
        work.recycle()
        return found
    }

    private fun floodFillMask(isColor: BooleanArray, visited: BooleanArray, startIdx: Int, w: Int, h: Int): IntArray {
        val result = ArrayList<Int>()
        val stack = ArrayDeque<Int>()
        stack.push(startIdx)
        visited[startIdx] = true
        while (stack.isNotEmpty()) {
            val idx = stack.pop()
            result.add(idx)
            val x = idx % w
            val y = idx / w
            val neighbors = intArrayOf(
                    if (x > 0) idx - 1 else -1,
                    if (x < w - 1) idx + 1 else -1,
                    if (y > 0) idx - w else -1,
                    if (y < h - 1) idx + w else -1
            )
            for (n in neighbors) {
                if (n >= 0 && !visited[n] && isColor[n]) {
                    visited[n] = true
                    stack.push(n)
                }
            }
        }
        return result.toIntArray()
    }

    private fun sampleCenterColor(bmp: Bitmap, cx: Int, cy: Int, radius: Int): Int {
        val w = bmp.width; val h = bmp.height
        val r2 = radius * radius
        val outerRadius = (radius * 1.5f).toInt().coerceAtLeast(radius + 1)
        val r2Out = outerRadius * outerRadius

        // Estimar color de fondo en la corona alrededor del círculo
        var bgR = 0; var bgG = 0; var bgB = 0; var bgN = 0
        for (y in max(0, cy - outerRadius)..min(h - 1, cy + outerRadius)) {
            for (x in max(0, cx - outerRadius)..min(w - 1, cx + outerRadius)) {
                val dx = x - cx; val dy = y - cy
                val d2 = dx * dx + dy * dy
                if (d2 > r2 && d2 <= r2Out) {
                    val c = bmp.getPixel(x, y)
                    bgR += Color.red(c); bgG += Color.green(c); bgB += Color.blue(c); bgN++
                }
            }
        }
        val bgColor = if (bgN > 0) Color.rgb(bgR / bgN, bgG / bgN, bgB / bgN) else Color.WHITE

        // Promediar el interior excluyendo píxeles similares al fondo
        val bgTolSq = 40 * 40
        var rr = 0; var gg = 0; var bb = 0; var n = 0
        for (y in max(0, cy - radius)..min(h - 1, cy + radius)) {
            for (x in max(0, cx - radius)..min(w - 1, cx + radius)) {
                val dx = x - cx; val dy = y - cy
                if (dx * dx + dy * dy <= r2) {
                    val c = bmp.getPixel(x, y)
                    if (dist(c, bgColor) > bgTolSq) {
                        rr += Color.red(c); gg += Color.green(c); bb += Color.blue(c); n++
                    }
                }
            }
        }
        return if (n == 0) Color.BLACK else Color.rgb(rr / n, gg / n, bb / n)
    }

    private fun fitToMax(bmp: Bitmap, max: Int): Bitmap {
        val maxDim = maxOf(bmp.width, bmp.height)
        if (maxDim <= max) return bmp.copy(Bitmap.Config.ARGB_8888, true)
        val scale = max.toFloat() / maxDim
        return Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt(), (bmp.height * scale).toInt(), true)
    }

    private fun min(a: Int, b: Int): Int = if (a < b) a else b
    private fun max(a: Int, b: Int): Int = if (a > b) a else b
    private fun maxOf(a: Int, b: Int): Int = if (a > b) a else b
    private fun abs(v: Int): Int = if (v < 0) -v else v

    private fun dist(a: Int, b: Int): Int {
        val dr = Color.red(a) - Color.red(b)
        val dg = Color.green(a) - Color.green(b)
        val db = Color.blue(a) - Color.blue(b)
        return dr * dr + dg * dg + db * db
    }
}
