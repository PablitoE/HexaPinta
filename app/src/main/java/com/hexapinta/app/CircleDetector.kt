package com.hexapinta.app

import android.graphics.Bitmap
import android.graphics.Color
import java.util.ArrayDeque

object CircleDetector {
    data class Circle(val x: Int, val y: Int, val r: Int, val color: Int)

    fun detectColors(bmp: Bitmap): List<Circle> {
        val work = fitToMax(bmp, 400)
        val w = work.width
        val h = work.height
        val total = w * h

        val bucketCount = IntArray(4096)
        val bucketSumR = IntArray(4096)
        val bucketSumG = IntArray(4096)
        val bucketSumB = IntArray(4096)
        val bucketSampleX = IntArray(4096)
        val bucketSampleY = IntArray(4096)
        val bucketHas = BooleanArray(4096)
        val pixels = IntArray(total)
        work.getPixels(pixels, 0, w, 0, 0, w, h)
        for (i in pixels.indices) {
            val c = pixels[i]
            val key = ((Color.red(c) shr 4) shl 8) or ((Color.green(c) shr 4) shl 4) or (Color.blue(c) shr 4)
            bucketCount[key]++
            bucketSumR[key] += Color.red(c)
            bucketSumG[key] += Color.green(c)
            bucketSumB[key] += Color.blue(c)
            if (!bucketHas[key]) {
                bucketHas[key] = true
                bucketSampleX[key] = i % w
                bucketSampleY[key] = i / w
            }
        }

        val threshold = if (20 > total / 2000) 20 else total / 2000
        val indices = IntArray(4096) { it }.filter { bucketCount[it] > threshold }
            .sortedByDescending { bucketCount[it] }
            .take(16)

        val visited = BooleanArray(total)
        val found = ArrayList<Circle>()
        val colorList = ArrayList<Int>()

        for (key in indices) {
            val repR = bucketSumR[key] / bucketCount[key]
            val repG = bucketSumG[key] / bucketCount[key]
            val repB = bucketSumB[key] / bucketCount[key]
            val repColor = Color.rgb(repR, repG, repB)

            if (colorList.any { dist(repColor, it) < 30 }) continue

            val sx = bucketSampleX[key]
            val sy = bucketSampleY[key]
            val region = floodFill(work, visited, sx, sy, repColor, 28)
            if (region.isEmpty()) continue

            var minX = Int.MAX_VALUE; var maxX = Int.MIN_VALUE
            var minY = Int.MAX_VALUE; var maxY = Int.MIN_VALUE
            for (p in region) {
                minX = if (minX < p.first) minX else p.first; maxX = if (maxX > p.first) maxX else p.first
                minY = if (minY < p.second) minY else p.second; maxY = if (maxY > p.second) maxY else p.second
            }
            val regionW = maxX - minX + 1
            val regionH = maxY - minY + 1
            val area = region.size.toDouble()
            val box = (regionW * regionH).toDouble()
            val circ = if (box > 0) area / box else 0.0
            val aspect = regionW.toFloat() / if (1 > regionH) 1 else regionH
            val minPixels = if (40 > total / 400) 40 else total / 400

            if (region.size >= minPixels &&
                aspect in 0.65f..1.55f &&
                circ > 0.5) {
                val cx = (minX + maxX) / 2
                val cy = (minY + maxY) / 2
                val rad = (if (regionW > regionH) regionW else regionH) / 2
                val scaleX = bmp.width.toFloat() / w
                val scaleY = bmp.height.toFloat() / h
                val minScale = if (scaleX < scaleY) scaleX else scaleY
                val centerColor = averageRegionColor(bmp, (cx * scaleX).toInt(), (cy * scaleY).toInt(), (rad * minScale).toInt())
                found.add(Circle((cx * scaleX).toInt(), (cy * scaleY).toInt(), (rad * minScale).toInt(), centerColor))
                colorList.add(centerColor)
            }
        }
        work.recycle()
        return found
    }

    private fun fitToMax(bmp: Bitmap, max: Int): Bitmap {
        val maxDim = if (bmp.width > bmp.height) bmp.width else bmp.height
        if (maxDim <= max) return bmp
        val scale = max.toFloat() / maxDim
        return Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt(), (bmp.height * scale).toInt(), true)
    }

    private fun floodFill(bmp: Bitmap, visited: BooleanArray, sx: Int, sy: Int, target: Int, tol: Int): List<Pair<Int, Int>> {
        val w = bmp.width; val h = bmp.height
        val result = ArrayList<Pair<Int, Int>>()
        val stack = ArrayDeque<Pair<Int, Int>>()
        if (!inside(w, h, sx, sy)) return result
        val tr = Color.red(target); val tg = Color.green(target); val tb = Color.blue(target)
        stack.push(sx to sy)
        while (stack.isNotEmpty()) {
            val (x, y) = stack.pop()
            if (!inside(w, h, x, y)) continue
            val idx = y * w + x
            if (visited[idx]) continue
            val c = bmp.getPixel(x, y)
            if (dist(c, target) > tol) continue
            visited[idx] = true
            result.add(x to y)
            stack.push((x + 1) to y)
            stack.push((x - 1) to y)
            stack.push(x to (y + 1))
            stack.push(x to (y - 1))
        }
        return result
    }

    private fun inside(w: Int, h: Int, x: Int, y: Int): Boolean = x in 0 until w && y in 0 until h

    private fun averageRegionColor(bmp: Bitmap, cx: Int, cy: Int, radius: Int): Int {
        val w = bmp.width; val h = bmp.height
        val r2 = radius * radius
        var rr = 0; var gg = 0; var bb = 0; var n = 0
        for (y in (if (0 > cy - radius) 0 else cy - radius)..(if (h - 1 < cy + radius) h - 1 else cy + radius)) {
            for (x in (if (0 > cx - radius) 0 else cx - radius)..(if (w - 1 < cx + radius) w - 1 else cx + radius)) {
                val dx = x - cx; val dy = y - cy
                if (dx * dx + dy * dy <= r2) {
                    val c = bmp.getPixel(x, y)
                    rr += Color.red(c); gg += Color.green(c); bb += Color.blue(c); n++
                }
            }
        }
        return if (n == 0) Color.BLACK else Color.rgb(rr / n, gg / n, bb / n)
    }

    private fun dist(a: Int, b: Int): Int {
        val dr = Color.red(a) - Color.red(b)
        val dg = Color.green(a) - Color.green(b)
        val db = Color.blue(a) - Color.blue(b)
        return dr * dr + dg * dg + db * db
    }
}
