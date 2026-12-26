package com.hexapinta.app

import android.graphics.Bitmap
import android.graphics.Color
import java.util.ArrayDeque

object CircleDetector {
    data class Circle(val x: Int, val y: Int, val r: Int, val color: Int)

    data class DetectionParams(
        val maxWorkSize: Int = 400,
        val bucketMinCount: Int = 15,
        val maxBuckets: Int = 32,
        val colorDedupeDist: Int = 25,
        val floodTolerance: Int = 28,
        val minPixels: Int = 50,
        val circMin: Float = 0.4f,
        val aspectMin: Float = 0.65f,
        val aspectMax: Float = 1.55f
    )

    fun detectColors(bmp: Bitmap, params: DetectionParams = DetectionParams()): List<Circle> {
        val work = fitToMax(bmp, params.maxWorkSize)
        val gray = toGrayscale(work)
        val w = gray.width
        val h = gray.height
        val total = w * h

        val bucketCount = IntArray(256)
        val bucketSampleX = IntArray(256)
        val bucketSampleY = IntArray(256)
        val bucketHas = BooleanArray(256)
        val pixels = IntArray(total)
        gray.getPixels(pixels, 0, w, 0, 0, w, h)
        for (i in pixels.indices) {
            val lum = Color.red(pixels[i])
            bucketCount[lum]++
            if (!bucketHas[lum]) {
                bucketHas[lum] = true
                bucketSampleX[lum] = i % w
                bucketSampleY[lum] = i / w
            }
        }

        val threshold = max(params.bucketMinCount, total / 3000)
        val indices = IntArray(256) { it }.filter { bucketCount[it] > threshold }
            .sortedByDescending { bucketCount[it] }
            .take(params.maxBuckets)

        val visited = BooleanArray(total)
        val found = ArrayList<Circle>()
        val colorList = ArrayList<Int>()

        for (lum in indices) {
            val repColor = Color.argb(255, lum, lum, lum)

            if (colorList.any { dist(repColor, it) < (params.colorDedupeDist * params.colorDedupeDist) }) continue

            val sx = bucketSampleX[lum]
            val sy = bucketSampleY[lum]
            val region = floodFill(gray, visited, sx, sy, repColor, params.floodTolerance)
            if (region.isEmpty()) continue

            var minX = Int.MAX_VALUE; var maxX = Int.MIN_VALUE
            var minY = Int.MAX_VALUE; var maxY = Int.MIN_VALUE
            for (p in region) {
                minX = min(minX, p.first); maxX = max(maxX, p.first)
                minY = min(minY, p.second); maxY = max(maxY, p.second)
            }
            val regionW = maxX - minX + 1
            val regionH = maxY - minY + 1
            val area = region.size.toDouble()
            val box = (regionW * regionH).toDouble()
            val circ = if (box > 0) area / box else 0.0
            val aspect = regionW.toFloat() / max(1, regionH)
            val minPixels = max(params.minPixels, total / 800)

            if (region.size >= minPixels &&
                aspect in params.aspectMin..params.aspectMax &&
                circ >= params.circMin) {
                val cx = (minX + maxX) / 2
                val cy = (minY + maxY) / 2
                val rad = maxOf(regionW, regionH) / 2
                val scaleX = bmp.width.toFloat() / w
                val scaleY = bmp.height.toFloat() / h
                val minScale = min(scaleX, scaleY)
                val centerColor = averageRegionColor(bmp, (cx * scaleX).toInt(), (cy * scaleY).toInt(), (rad * minScale).toInt())
                found.add(Circle((cx * scaleX).toInt(), (cy * scaleY).toInt(), (rad * minScale).toInt(), centerColor))
                colorList.add(centerColor)
            }
        }
        work.recycle()
        gray.recycle()
        return found
    }

    private fun toGrayscale(bmp: Bitmap): Bitmap {
        val w = bmp.width
        val h = bmp.height
        val gray = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(w * h)
        bmp.getPixels(pixels, 0, w, 0, 0, w, h)
        for (i in pixels.indices) {
            val c = pixels[i]
            val r = Color.red(c)
            val g = Color.green(c)
            val b = Color.blue(c)
            val lum = (0.299 * r + 0.587 * g + 0.114 * b).toInt()
            pixels[i] = Color.argb(255, lum, lum, lum)
        }
        gray.setPixels(pixels, 0, w, 0, 0, w, h)
        return gray
    }

    private fun fitToMax(bmp: Bitmap, max: Int): Bitmap {
        val maxDim = maxOf(bmp.width, bmp.height)
        if (maxDim <= max) return bmp.copy(Bitmap.Config.ARGB_8888, true)
        val scale = max.toFloat() / maxDim
        return Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt(), (bmp.height * scale).toInt(), true)
    }

    private fun floodFill(bmp: Bitmap, visited: BooleanArray, sx: Int, sy: Int, target: Int, tol: Int): List<Pair<Int, Int>> {
        val w = bmp.width; val h = bmp.height
        val result = ArrayList<Pair<Int, Int>>()
        val stack = ArrayDeque<Pair<Int, Int>>()
        if (!inside(w, h, sx, sy)) return result
        val tr = Color.red(target)
        stack.push(sx to sy)
        while (stack.isNotEmpty()) {
            val (x, y) = stack.pop()
            if (!inside(w, h, x, y)) continue
            val idx = y * w + x
            if (visited[idx]) continue
            val c = bmp.getPixel(x, y)
            if (abs(Color.red(c) - tr) > tol) continue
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
        for (y in max(0, cy - radius)..min(h - 1, cy + radius)) {
            for (x in max(0, cx - radius)..min(w - 1, cx + radius)) {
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

    private fun min(a: Int, b: Int): Int = if (a < b) a else b
    private fun max(a: Int, b: Int): Int = if (a > b) a else b
    private fun maxOf(a: Int, b: Int): Int = if (a > b) a else b
    private fun min(a: Float, b: Float): Float = if (a < b) a else b
    private fun abs(v: Int): Int = if (v < 0) -v else v
}
