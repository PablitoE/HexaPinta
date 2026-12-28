package com.hexapinta.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

object HexGridGenerator {
    private const val PAINT_OPACITY = 0.8f
    private const val SSIM_WIN = 7
    // Resolución de trabajo de los métodos SSIM adaptativos: se apunta a un
    // punto de ~9 px (equivalente a A4 45 DPI con punto de 5 mm), sin superar
    // la resolución de salida.
    private const val TARGET_WORK_DOT_PX = 8.858f

    enum class GenerationMethod {
        NEAREST,
        SSIM_LOCAL,
        SSIM_GLOBAL,
        SSIM_RAPIDO,
        SSIM_OPTIMO
    }

    data class GenerationParams(
        val method: GenerationMethod = GenerationMethod.NEAREST,
        val paintUnpainted: Boolean = false,
        val unpaintedThreshold: Float = 0.95f,
        val drawBlackSymbols: Boolean = true
    )

    data class Generated(val guide: Bitmap, val painted: Bitmap)

    fun generate(
        source: Bitmap,
        outW: Int,
        outH: Int,
        dotPx: Float,
        colors: List<Int>,
        params: GenerationParams,
        progress: (Float) -> Unit = { }
    ): Bitmap = generateBoth(source, outW, outH, dotPx, colors, params, progress).guide

    fun generatePainted(
        source: Bitmap,
        outW: Int,
        outH: Int,
        dotPx: Float,
        colors: List<Int>,
        params: GenerationParams,
        progress: (Float) -> Unit = { }
    ): Bitmap = generateBoth(source, outW, outH, dotPx, colors, params, progress).painted

    private class NewColors(val colors: IntArray, val white: BooleanArray)

    fun generateBoth(
        source: Bitmap,
        outW: Int,
        outH: Int,
        dotPx: Float,
        colors: List<Int>,
        params: GenerationParams,
        progress: (Float) -> Unit = { }
    ): Generated {
        val cover = scaleToCover(source, outW, outH)
        val cw = cover.width
        val ch = cover.height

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

        val r = dotPx * 0.55f
        val sampleR = dotPx * 0.4f
        val hexV = dotPx * 0.8660254f
        val symbolR = dotPx * 0.225f

        val paintPainted = Paint(Paint.ANTI_ALIAS_FLAG)
        val paintSymbol = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            style = Paint.Style.STROKE
            strokeWidth = dotPx * 0.05f
            textSize = dotPx * 0.4f
            textAlign = Paint.Align.CENTER
            typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
        }

        // Mapear cada color a una letra (A, B, C, ...)
        val colorToLetter = HashMap<Int, Char>()
        val letters = "ABCDEFGHIJKLMNOPQRSTUVWXYZ"
        colors.forEachIndexed { i, c ->
            colorToLetter[c] = letters.getOrElse(i) { '?' }
        }

        val c1 = 0.01f * 255f
        val c2 = 0.03f * 255f
        val c3 = c2 / 2f
        val paintAlphaInt = (PAINT_OPACITY * 255).toInt()

        // Centros de todos los nodos en orden row-major (misma geometría para
        // B, la pintada y ambos métodos nuevos).
        var totalNodes = 0
        var tempCy = -dotPx / 2f
        var tempRow = 0
        while (tempCy < outH) {
            val tempCxOffset = if (tempRow % 2 == 0) 0f else dotPx / 2f
            var tempCx = -dotPx / 2f + tempCxOffset
            while (tempCx < outW) {
                totalNodes++
                tempCx += dotPx
            }
            tempCy += hexV
            tempRow++
        }
        val nodeX = FloatArray(totalNodes)
        val nodeY = FloatArray(totalNodes)
        var cy = -dotPx / 2f
        var row = 0
        var nodeIndex = 0
        while (cy < outH) {
            val cxOffset = if (row % 2 == 0) 0f else dotPx / 2f
            var cx = -dotPx / 2f + cxOffset
            while (cx < outW) {
                nodeX[nodeIndex] = cx
                nodeY[nodeIndex] = cy
                nodeIndex++
                cx += dotPx
            }
            cy += hexV
            row++
        }

        val isNewMethod = params.method == GenerationMethod.SSIM_RAPIDO ||
                params.method == GenerationMethod.SSIM_OPTIMO
        val newColors: NewColors? = if (isNewMethod) {
            computeNewMethodColors(cover, outW, outH, dotPx, colors, params.method, nodeX, nodeY, progress)
        } else {
            null
        }

        val coverPixels: IntArray? = if (!isNewMethod) {
            IntArray(cw * ch).also { cover.getPixels(it, 0, cw, 0, 0, cw, ch) }
        } else {
            null
        }

        var processedNodes = 0L
        for (idx in 0 until totalNodes) {
            val cx = nodeX[idx]
            val cyNode = nodeY[idx]

            val bestColor: Int
            val isUnpainted: Boolean
            if (newColors != null) {
                bestColor = newColors.colors[idx]
                isUnpainted = newColors.white[idx]
            } else {
                val srcX = (cx - sx) / scale
                val srcY = (cyNode - sy) / scale
                val srcR = r / scale
                val sampleSrcR = sampleR / scale
                val avg = averageColorInCircle(coverPixels!!, cw, ch, srcX, srcY, sampleSrcR)
                if (params.paintUnpainted && isCloseToWhite(avg, params.unpaintedThreshold)) {
                    isUnpainted = true
                    bestColor = Color.WHITE
                } else {
                    isUnpainted = false
                    bestColor = when (params.method) {
                        GenerationMethod.NEAREST -> nearestColor(avg, colors)
                        GenerationMethod.SSIM_LOCAL -> chooseColorBySsim(
                            coverPixels, cw, ch, srcX, srcY, srcR, colors, SSIM_WIN, c1, c2, c3, PAINT_OPACITY
                        )
                        GenerationMethod.SSIM_GLOBAL -> chooseColorBySsimGlobal(
                            coverPixels, cw, ch, srcX, srcY, srcR, colors, c1, c2, c3, PAINT_OPACITY
                        )
                        else -> nearestColor(avg, colors)
                    }
                }
            }

            val drawColor = if (isUnpainted) Color.WHITE else bestColor
            // Paint.setColor reemplaza también el alpha: aplicarlo explícitamente.
            paintPainted.color = (drawColor and 0x00FFFFFF) or (paintAlphaInt shl 24)

            // Dibujar símbolo en B: letra correspondiente al color elegido
            if (params.drawBlackSymbols && !isUnpainted) {
                val letter = colorToLetter[bestColor] ?: '?'
                val textBounds = android.graphics.Rect()
                paintSymbol.getTextBounds(letter.toString(), 0, 1, textBounds)
                val textY = cyNode + (textBounds.height() / 2f)
                guideCanvas.drawText(letter.toString(), cx, textY, paintSymbol)
            }
            paintedCanvas.drawCircle(cx, cyNode, r, paintPainted)

            processedNodes++
            if (processedNodes % 50L == 0L) {
                val nodeProgress = processedNodes.toFloat() / totalNodes
                val p = if (isNewMethod) 0.6f + 0.4f * nodeProgress else nodeProgress
                progress(p)
            }
        }

        // Dibujar leyenda en esquina inferior derecha de B (guía)
        if (colors.isNotEmpty() && params.drawBlackSymbols) {
            drawLegend(guide, colors, symbolR, colors)
        }

        cover.recycle()
        progress(1.0f)
        return Generated(guide, painted)
    }

    private fun computeNewMethodColors(
        cover: Bitmap,
        outW: Int,
        outH: Int,
        dotPx: Float,
        colors: List<Int>,
        method: GenerationMethod,
        nodeX: FloatArray,
        nodeY: FloatArray,
        progress: (Float) -> Unit
    ): NewColors {
        val kScale = min(1f, TARGET_WORK_DOT_PX / dotPx)
        val workW = max(1, (outW * kScale).roundToInt())
        val workH = max(1, (outH * kScale).roundToInt())
        val scaled = Bitmap.createScaledBitmap(cover, workW, workH, true)
        val workPixels = IntArray(workW * workH)
        scaled.getPixels(workPixels, 0, workW, 0, 0, workW, workH)
        if (scaled !== cover) scaled.recycle()

        val workRgb = FloatArray(workW * workH * 3)
        for (i in workPixels.indices) {
            val c = workPixels[i]
            val p3 = i * 3
            workRgb[p3] = ((c ushr 16) and 0xFF).toFloat()
            workRgb[p3 + 1] = ((c ushr 8) and 0xFF).toFloat()
            workRgb[p3 + 2] = (c and 0xFF).toFloat()
        }

        val kx = workW.toFloat() / outW
        val ky = workH.toFloat() / outH
        val count = nodeX.size
        val workNodeX = FloatArray(count) { nodeX[it] * kx }
        val workNodeY = FloatArray(count) { nodeY[it] * ky }
        val workDot = dotPx * 0.5f * (kx + ky)
        val stride = if (method == GenerationMethod.SSIM_OPTIMO) {
            max(1, (workDot / 1.5f).roundToInt())
        } else {
            max(1, workDot.roundToInt())
        }

        val optimizer = SsimGridOptimizer(
            width = workW,
            height = workH,
            dotPx = workDot,
            nodeX = workNodeX,
            nodeY = workNodeY,
            coverRgb = workRgb,
            paletteArgb = colors,
            stride = stride,
            maxSweeps = 10,
            onProgress = { p -> progress(p.coerceIn(0f, 1f) * 0.6f) }
        )
        val indices = if (method == GenerationMethod.SSIM_OPTIMO) {
            optimizer.optimizeIdeal()
        } else {
            optimizer.optimizeFast()
        }
        val outColors = IntArray(count)
        val outWhite = BooleanArray(count)
        for (i in 0 until count) {
            val k = indices[i]
            if (optimizer.whiteCandidate[k]) {
                outColors[i] = Color.WHITE
                outWhite[i] = true
            } else {
                outColors[i] = optimizer.candidateArgb[k]
                outWhite[i] = false
            }
        }
        return NewColors(outColors, outWhite)
    }

    private fun drawLegend(canvas: Bitmap, colors: List<Int>, symbolR: Float, allColors: List<Int>) {
        val w = canvas.width
        val h = canvas.height
        val c = Canvas(canvas)
        val swatchSize = symbolR * 3f
        val gap = symbolR * 0.5f
        val letters = "ABCDEFGHIJKLMNOPQRSTUVWXYZ"
        val colorToLetter = HashMap<Int, Char>()
        allColors.forEachIndexed { i, col -> colorToLetter[col] = letters.getOrElse(i) { '?' } }
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = symbolR * 1.5f
            textAlign = Paint.Align.CENTER
            typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
        }
        val swatchPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        val letterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            style = Paint.Style.STROKE
            strokeWidth = symbolR * 0.05f
            textSize = symbolR * 1.5f
            textAlign = Paint.Align.CENTER
            typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
        }

        val cols = 4
        val rows = ((colors.size + cols - 1) / cols).coerceAtLeast(1)
        val legendW = cols * (swatchSize + gap) + gap * 2
        val legendH = rows * (swatchSize + gap * 2) + gap * 2

        val startX = w - legendW - symbolR
        val startY = h - legendH - symbolR

        // Fondo semitransparente blanco para la leyenda
        val bgPaint = Paint().apply {
            color = Color.argb(200, 255, 255, 255)
        }
        c.drawRoundRect(startX - gap, startY - gap, startX + legendW, startY + legendH, 8f, 8f, bgPaint)

        for ((i, color) in colors.withIndex()) {
            val col = i % cols
            val row = i / cols
            val sx = startX + gap + col * (swatchSize + gap)
            val sy = startY + gap + row * (swatchSize + gap * 2)
            swatchPaint.color = color
            c.drawRect(sx, sy, sx + swatchSize, sy + swatchSize, swatchPaint)
            // Letra debajo del cuadrado
            val letter = colorToLetter[color] ?: '?'
            val letterY = sy + swatchSize + gap * 1.5f
            c.drawText(letter.toString(), sx + swatchSize / 2f, letterY, letterPaint)
        }
    }

    private fun isCloseToWhite(color: Int, threshold: Float): Boolean {
        val r = Color.red(color)
        val g = Color.green(color)
        val b = Color.blue(color)
        val lum = (0.299f * r + 0.587f * g + 0.114f * b) / 255f
        return lum >= threshold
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

    private fun chooseColorBySsim(
        sourcePixels: IntArray,
        sw: Int,
        sh: Int,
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
        val maxX = ((cx + half).toInt() + 1).coerceAtMost(sw - 1)
        val minY = ((cy - half).toInt() - 1).coerceAtLeast(0)
        val maxY = ((cy + half).toInt() + 1).coerceAtMost(sh - 1)

        if (minX > maxX || minY > maxY) return colors[0]

        val winW = maxX - minX + 1
        val winH = maxY - minY + 1
        val n = winW * winH

        val grayA = FloatArray(n)
        var idx = 0
        for (y in minY..maxY) {
            val rowOffset = y * sw
            for (x in minX..maxX) {
                val c = sourcePixels[rowOffset + x]
                grayA[idx++] = 0.299f * Color.red(c) + 0.587f * Color.green(c) + 0.114f * Color.blue(c)
            }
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
                val ay2 = ay * ay
                for (xx in minX..maxX) {
                    val ax = xx - cxI
                    val a = grayA[idx]
                    val p: Float
                    if (ax * ax + ay2 <= r2) {
                        val c = sourcePixels[yy * sw + xx]
                        val ar = Color.red(c)
                        val ag = Color.green(c)
                        val ab = Color.blue(c)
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

    private fun chooseColorBySsimGlobal(
        sourcePixels: IntArray,
        sw: Int,
        sh: Int,
        cx: Float,
        cy: Float,
        r: Float,
        colors: List<Int>,
        c1: Float,
        c2: Float,
        c3: Float,
        alpha: Float
    ): Int {
        // Método global: usa una ventana más grande (21x21) y pondera el centro más
        return chooseColorBySsim(
            sourcePixels, sw, sh, cx, cy, r, colors, 21, c1, c2, c3, alpha
        )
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

    private fun averageColorInCircle(pixels: IntArray, sw: Int, sh: Int, cx: Float, cy: Float, radius: Float): Int {
        val r2 = radius * radius
        val minX = ((cx - radius).toInt() - 1).coerceAtLeast(0)
        val maxX = ((cx + radius).toInt() + 1).coerceAtMost(sw - 1)
        val minY = ((cy - radius).toInt() - 1).coerceAtLeast(0)
        val maxY = ((cy + radius).toInt() + 1).coerceAtMost(sh - 1)
        var rr = 0; var gg = 0; var bb = 0; var aa = 0; var count = 0
        for (y in minY..maxY) {
            val rowOffset = y * sw
            for (x in minX..maxX) {
                val dx = x - cx
                val dy = y - cy
                if (dx * dx + dy * dy <= r2) {
                    val c = pixels[rowOffset + x]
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
