package com.hexapinta.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import kotlin.math.max
import kotlin.math.min

object HexGridGenerator {
    private const val PAINT_OPACITY = 0.8f

    data class Generated(val guide: Bitmap, val painted: Bitmap)

    fun generate(
        source: Bitmap,
        outW: Int,
        outH: Int,
        dotPx: Float,
        colors: List<Int>
    ): Bitmap = generateBoth(source, outW, outH, dotPx, colors).guide

    fun generatePainted(
        source: Bitmap,
        outW: Int,
        outH: Int,
        dotPx: Float,
        colors: List<Int>
    ): Bitmap = generateBoth(source, outW, outH, dotPx, colors).painted

    fun generateBoth(
        source: Bitmap,
        outW: Int,
        outH: Int,
        dotPx: Float,
        colors: List<Int>
    ): Generated {
        val cover = scaleToCover(source, outW, outH)
        val guide = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val painted = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val guideCanvas = Canvas(guide)
        guideCanvas.drawColor(Color.WHITE)
        val paintedCanvas = Canvas(painted)
        paintedCanvas.drawColor(Color.WHITE)
        paintedCanvas.drawBitmap(cover, 0f, 0f, null)

        val sw = cover.width.toFloat()
        val sh = cover.height.toFloat()
        val scale = maxOf(outW / sw, outH / sh)
        val sx = (outW - sw * scale) / 2f
        val sy = (outH - sh * scale) / 2f

        val r = dotPx / 2f
        val hexV = dotPx * 0.8660254f
        val symbolR = dotPx * 0.225f

        val paintGuide = Paint(Paint.ANTI_ALIAS_FLAG)
        val paintPainted = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            alpha = (PAINT_OPACITY * 255).toInt()
        }

        var cy = -dotPx / 2f
        var row = 0
        while (cy < outH) {
            val cxOffset = if (row % 2 == 0) 0f else dotPx / 2f
            var cx = -dotPx / 2f + cxOffset
            while (cx < outW) {
                val srcX = (cx - sx) / scale
                val srcY = (cy - sy) / scale
                val srcR = r / scale
                val avg = averageColorInCircle(cover, srcX, srcY, srcR)
                val color = nearestColor(avg, colors)
                paintGuide.color = color
                paintPainted.color = color
                guideCanvas.drawCircle(cx, cy, symbolR, paintGuide)
                paintedCanvas.drawCircle(cx, cy, r, paintPainted)
                cx += dotPx
            }
            cy += hexV
            row++
        }
        cover.recycle()
        return Generated(guide, painted)
    }

    private fun scaleToCover(source: Bitmap, tw: Int, th: Int): Bitmap {
        val sw = source.width.toFloat()
        val sh = source.height.toFloat()
        val scale = maxOf(tw / sw, th / sh)
        val nw = (sw * scale).toInt()
        val nh = (sh * scale).toInt()
        val scaled = Bitmap.createScaledBitmap(source, nw, nh, true)
        val crop = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888)
        Canvas(crop).drawBitmap(scaled, (tw - nw) / 2f, (th - nh) / 2f, null)
        scaled.recycle()
        return crop
    }

    private fun averageColorInCircle(bmp: Bitmap, cx: Float, cy: Float, radius: Float): Int {
        val r2 = radius * radius
        val minX = max(0, (cx - radius).toInt() - 1)
        val maxX = min(bmp.width - 1, (cx + radius).toInt() + 1)
        val minY = max(0, (cy - radius).toInt() - 1)
        val maxY = min(bmp.height - 1, (cy + radius).toInt() + 1)
        var rr = 0; var gg = 0; var bb = 0; var aa = 0; var count = 0
        for (y in minY..maxY) {
            for (x in minX..maxX) {
                val dx = x - cx
                val dy = y - cy
                if (dx * dx + dy * dy <= r2) {
                    val c = bmp.getPixel(x, y)
                    rr += Color.red(c)
                    gg += Color.green(c)
                    bb += Color.blue(c)
                    aa += Color.alpha(c)
                    count++
                }
            }
        }
        return if (count == 0) Color.WHITE else Color.argb(aa / count, rr / count, gg / count, bb / count)
    }

    private fun nearestColor(color: Int, colors: List<Int>): Int {
        if (colors.isEmpty()) return color
        var best = colors[0]
        var bestDist = Int.MAX_VALUE
        val cr = Color.red(color)
        val cg = Color.green(color)
        val cb = Color.blue(color)
        for (c in colors) {
            val d = (cr - Color.red(c)) * (cr - Color.red(c)) +
                    (cg - Color.green(c)) * (cg - Color.green(c)) +
                    (cb - Color.blue(c)) * (cb - Color.blue(c))
            if (d < bestDist) {
                bestDist = d
                best = c
            }
        }
        return best
    }
}
