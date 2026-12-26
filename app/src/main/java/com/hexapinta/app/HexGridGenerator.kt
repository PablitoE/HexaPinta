package com.hexapinta.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import kotlin.math.sqrt

object HexGridGenerator {
    private const val PAINT_OPACITY = 0.8f
    private const val SSIM_WIN = 11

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
        val scale = if (outW / sw > outH / sh) outW / sw else outH / sh
        val sx = (outW - sw * scale) / 2f
        val sy = (outH - sh * scale) / 2f

        val r = dotPx / 2f
        val hexV = dotPx * 0.8660254f
        val symbolR = dotPx * 0.225f

        val paintGuide = Paint(Paint.ANTI_ALIAS_FLAG)
        val paintPainted = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            alpha = (PAINT_OPACITY * 255).toInt()
        }

        val c1 = 0.01f * 255f
        val c2 = 0.03f * 255f
        val c3 = c2 / 2f

        var cy = -dotPx / 2f
        var row = 0
        while (cy < outH) {
            val cxOffset = if (row % 2 == 0) 0f else dotPx / 2f
            var cx = -dotPx / 2f + cxOffset
            while (cx < outW) {
                val srcX = (cx - sx) / scale
                val srcY = (cy - sy) / scale
                val srcR = r / scale

                val bestColor = chooseColorBySsim(
                    cover, srcX, srcY, srcR, colors, SSIM_WIN, c1, c2, c3, PAINT_OPACITY
                )

                paintGuide.color = bestColor
                paintPainted.color = bestColor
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

    private fun chooseColorBySsim(
        source: Bitmap,
        cx: Float,
        cy: Float,
        r: Float,
        colors: List<Int>,
        winSize: Int,
        c1: Float,
        c2: Float,
        c3: Float,
        alpha: Float
    ): Int {
        if (colors.isEmpty()) return Color.WHITE
        val half = winSize / 2
        val minX = ((cx - half).toInt() - 1).coerceAtLeast(0)
        val maxX = ((cx + half).toInt() + 1).coerceAtMost(source.width - 1)
        val minY = ((cy - half).toInt() - 1).coerceAtLeast(0)
        val maxY = ((cy + half).toInt() + 1).coerceAtMost(source.height - 1)

        val winW = maxX - minX + 1
        val winH = maxY - minY + 1
        val n = winW * winH

        val pixelsA = IntArray(n)
        var idx = 0
        for (y in minY..maxY) {
            for (x in minX..maxX) {
                pixelsA[idx++] = source.getPixel(x, y)
            }
        }

        val grayA = FloatArray(n)
        for (i in pixelsA.indices) {
            val c = pixelsA[i]
            grayA[i] = 0.299f * Color.red(c) + 0.587f * Color.green(c) + 0.114f * Color.blue(c)
        }

        val cxI = cx.toInt()
        val cyI = cy.toInt()
        val r2 = r * r
        val oneMinusAlpha = 1f - alpha

        var bestColor = colors[0]
        var bestSsim = Float.NEGATIVE_INFINITY

        for (cand in colors) {
            val cr = Color.red(cand)
            val cg = Color.green(cand)
            val cb = Color.blue(cand)

            var sumP = 0L; var sumP2 = 0L; var sumAP = 0L
            var sumA = 0L; var sumA2 = 0L

            idx = 0
            for (yy in minY..maxY) {
                val ay = yy - cyI
                for (xx in minX..maxX) {
                    val ax = xx - cxI
                    val a = grayA[idx]
                    val p: Float
                    if (ax * ax + ay * ay <= r2) {
                        val ar = Color.red(pixelsA[idx])
                        val ag = Color.green(pixelsA[idx])
                        val ab = Color.blue(pixelsA[idx])
                        val pr = (alpha * cr + oneMinusAlpha * ar).toInt()
                        val pg = (alpha * cg + oneMinusAlpha * ag).toInt()
                        val pb = (alpha * cb + oneMinusAlpha * ab).toInt()
                        p = 0.299f * pr + 0.587f * pg + 0.114f * pb
                    } else {
                        p = a
                    }
                    sumA += Math.round(a).toLong()
                    sumA2 += Math.round(a * a).toLong()
                    sumP += Math.round(p).toLong()
                    sumP2 += Math.round(p * p).toLong()
                    sumAP += Math.round(a * p).toLong()
                    idx++
                }
            }

            val muA = sumA.toFloat() / n
            val muP = sumP.toFloat() / n
            val sigmaA2 = sumA2.toFloat() / n - muA * muA
            val sigmaP2 = sumP2.toFloat() / n - muP * muP
            val sigmaAP = sumAP.toFloat() / n - muA * muP

            val sigmaA = sqrt(sigmaA2.coerceAtLeast(0f))
            val sigmaP = sqrt(sigmaP2.coerceAtLeast(0f))

            val l = (2f * muA * muP + c1) / (muA * muA + muP * muP + c1)
            val c = (2f * sigmaA * sigmaP + c2) / (sigmaA2.coerceAtLeast(0f) + sigmaP2.coerceAtLeast(0f) + c2)
            val s = (sigmaAP + c3) / (sigmaA * sigmaP + c3)

            val ssim = l * c * s
            if (ssim > bestSsim) {
                bestSsim = ssim
                bestColor = cand
            }
        }
        return bestColor
    }

    private fun scaleToCover(source: Bitmap, tw: Int, th: Int): Bitmap {
        val sw = source.width.toFloat()
        val sh = source.height.toFloat()
        val scale = if (tw / sw > th / sh) tw / sw else th / sh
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
        val minX = ((cx - radius).toInt() - 1).coerceAtLeast(0)
        val maxX = ((cx + radius).toInt() + 1).coerceAtMost(bmp.width - 1)
        val minY = ((cy - radius).toInt() - 1).coerceAtLeast(0)
        val maxY = ((cy + radius).toInt() + 1).coerceAtMost(bmp.height - 1)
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
}
