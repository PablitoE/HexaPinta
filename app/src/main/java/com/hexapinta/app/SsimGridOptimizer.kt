package com.hexapinta.app

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Optimizador de colores por nodo para maximizar el SSIM (RGB promedio de
 * canales) con ventana gaussiana relativa al tamaño del hexágono
 * (sigma = 0.5 * dotPx, soporte ~3 hexágonos de ancho).
 *
 * Modelo de pintado (idéntico a [HexGridGenerator]):
 *  - Círculos de radio 0.55 * dotPx dibujados en orden row-major.
 *  - Alpha 0.8 por círculo, composición source-over.
 *  - El color de cada píxel es lineal en los colores de los nodos:
 *      P(p) = base(p) * A(p) + suma_i coef_i(p) * C_i
 *
 * Con ese modelo se mantienen los momentos locales de SSIM (por canal) en una
 * subgrilla de puntos de evaluación y se actualizan de forma exacta cuando
 * cambia el color de un nodo (descenso por coordenadas / ICM).
 *
 * La clase no depende de Android para poder probarla en JVM.
 */
class SsimGridOptimizer(
    private val width: Int,
    private val height: Int,
    private val dotPx: Float,
    private val nodeX: FloatArray,
    private val nodeY: FloatArray,
    private val coverRgb: FloatArray,
    paletteArgb: List<Int>,
    private val stride: Int,
    private val maxSweeps: Int = 10,
    private val onProgress: (Float) -> Unit = {}
) {
    private val n = nodeX.size
    private val pixelCount = width * height
    private val paintRadius = dotPx * 0.55f
    private val sampleRadius = dotPx * 0.40f
    private val paintAlpha = 0.8f
    private val c1 = 6.5025f   // (0.01 * 255)^2
    private val c2 = 58.5225f  // (0.03 * 255)^2

    val candidateArgb: IntArray
    val whiteCandidate: BooleanArray
    private val kCount: Int
    private val candR: FloatArray
    private val candG: FloatArray
    private val candB: FloatArray

    // Cobertura por nodo (CSR): píxeles afectados y coeficiente lineal.
    private val pixOff: IntArray
    private val pixIdx: IntArray
    private val pixX: IntArray
    private val pixY: IntArray
    private val pixCoef: FloatArray
    private val base: FloatArray
    private val nodeMinX: IntArray
    private val nodeMaxX: IntArray
    private val nodeMinY: IntArray
    private val nodeMaxY: IntArray

    // Kernel gaussiano y subgrilla de evaluación.
    private val kernelR: Int
    private val kernel: FloatArray
    private val gridX: Int
    private val gridY: Int
    private val qCount: Int
    private val qX: IntArray
    private val qY: IntArray
    private val invNorm: FloatArray

    // Puntos de evaluación afectados por cada nodo (CSR).
    private val qOff: IntArray
    private val qIdx: IntArray
    private val maxQPerNode: Int

    // Pesos estáticos por nodo y punto de evaluación:
    //   W = G * coef_i, V = G * coef_i^2, Y = G * (coef_i * A)
    private val wArr: FloatArray
    private val vArr: FloatArray
    private val yArr: FloatArray

    init {
        val argb = ArrayList<Int>(paletteArgb.size + 1)
        val whites = ArrayList<Boolean>(paletteArgb.size + 1)
        var hasWhite = false
        for (color in paletteArgb) {
            val r = (color ushr 16) and 0xFF
            val g = (color ushr 8) and 0xFF
            val b = color and 0xFF
            val isWhite = r == 255 && g == 255 && b == 255
            argb.add(color)
            whites.add(isWhite)
            if (isWhite) hasWhite = true
        }
        if (!hasWhite) {
            argb.add(WHITE)
            whites.add(true)
        }
        candidateArgb = argb.toIntArray()
        whiteCandidate = BooleanArray(whites.size) { whites[it] }
        kCount = candidateArgb.size
        candR = FloatArray(kCount)
        candG = FloatArray(kCount)
        candB = FloatArray(kCount)
        for (k in 0 until kCount) {
            val c = candidateArgb[k]
            candR[k] = ((c ushr 16) and 0xFF).toFloat()
            candG[k] = ((c ushr 8) and 0xFF).toFloat()
            candB[k] = (c and 0xFF).toFloat()
        }

        // --- Modelo de cobertura -------------------------------------------
        val counts = IntArray(n)
        nodeMinX = IntArray(n)
        nodeMaxX = IntArray(n)
        nodeMinY = IntArray(n)
        nodeMaxY = IntArray(n)
        val rp = paintRadius + 0.5f
        val rp2 = rp * rp

        for (i in 0 until n) {
            val cx = nodeX[i]
            val cy = nodeY[i]
            val x0 = max(0, floor((cx - paintRadius - 1f).toDouble()).toInt())
            val x1 = min(width - 1, ceil((cx + paintRadius + 1f).toDouble()).toInt())
            val y0 = max(0, floor((cy - paintRadius - 1f).toDouble()).toInt())
            val y1 = min(height - 1, ceil((cy + paintRadius + 1f).toDouble()).toInt())
            var count = 0
            var minX = Int.MAX_VALUE
            var maxX = Int.MIN_VALUE
            var minY = Int.MAX_VALUE
            var maxY = Int.MIN_VALUE
            if (x1 >= x0 && y1 >= y0) {
                var y = y0
                while (y <= y1) {
                    val dy = y - cy
                    var x = x0
                    while (x <= x1) {
                        val dx = x - cx
                        val d2 = dx * dx + dy * dy
                        if (d2 < rp2) {
                            count++
                            if (x < minX) minX = x
                            if (x > maxX) maxX = x
                            if (y < minY) minY = y
                            if (y > maxY) maxY = y
                        }
                        x++
                    }
                    y++
                }
            }
            counts[i] = count
            if (count > 0) {
                nodeMinX[i] = minX
                nodeMaxX[i] = maxX
                nodeMinY[i] = minY
                nodeMaxY[i] = maxY
            } else {
                nodeMinX[i] = 0
                nodeMaxX[i] = -1
                nodeMinY[i] = 0
                nodeMaxY[i] = -1
            }
        }

        val offsets = IntArray(n + 1)
        var totalEntries = 0
        for (i in 0 until n) {
            offsets[i] = totalEntries
            totalEntries += counts[i]
        }
        offsets[n] = totalEntries
        pixOff = offsets
        pixIdx = IntArray(totalEntries)
        pixX = IntArray(totalEntries)
        pixY = IntArray(totalEntries)
        pixCoef = FloatArray(totalEntries)

        for (i in 0 until n) {
            val cx = nodeX[i]
            val cy = nodeY[i]
            val x0 = max(0, floor((cx - paintRadius - 1f).toDouble()).toInt())
            val x1 = min(width - 1, ceil((cx + paintRadius + 1f).toDouble()).toInt())
            val y0 = max(0, floor((cy - paintRadius - 1f).toDouble()).toInt())
            val y1 = min(height - 1, ceil((cy + paintRadius + 1f).toDouble()).toInt())
            var a = pixOff[i]
            if (x1 >= x0 && y1 >= y0) {
                var y = y0
                while (y <= y1) {
                    val dy = y - cy
                    var x = x0
                    while (x <= x1) {
                        val dx = x - cx
                        val d2 = dx * dx + dy * dy
                        if (d2 < rp2) {
                            val cov = (rp - sqrt(d2)).coerceAtMost(1f)
                            pixIdx[a] = y * width + x
                            pixX[a] = x
                            pixY[a] = y
                            pixCoef[a] = paintAlpha * cov
                            a++
                        }
                        x++
                    }
                    y++
                }
            }
        }

        // Transformar coberturas en coeficientes finales (dibujo row-major):
        // T acumula la transparencia de las capas dibujadas después.
        val transparency = FloatArray(pixelCount) { 1f }
        for (i in n - 1 downTo 0) {
            val a0 = pixOff[i]
            val a1 = pixOff[i + 1]
            var a = a0
            while (a < a1) {
                val p = pixIdx[a]
                val w = pixCoef[a]
                val t = transparency[p]
                pixCoef[a] = w * t
                transparency[p] = t * (1f - w)
                a++
            }
        }
        base = transparency

        // --- Kernel gaussiano y subgrilla de evaluación ---------------------
        val sigma = max(0.8f, dotPx * 0.5f)
        kernelR = max(1, ceil(3.0 * sigma).toInt())
        kernel = FloatArray(2 * kernelR + 1)
        var ksum = 0.0
        for (k in kernel.indices) {
            val d = (k - kernelR).toDouble()
            val v = exp(-0.5 * (d / sigma) * (d / sigma))
            kernel[k] = v.toFloat()
            ksum += v
        }
        for (k in kernel.indices) kernel[k] = (kernel[k] / ksum).toFloat()

        gridX = (width + stride - 1) / stride
        gridY = (height + stride - 1) / stride
        qCount = gridX * gridY
        qX = IntArray(qCount)
        qY = IntArray(qCount)
        for (iy in 0 until gridY) {
            for (ix in 0 until gridX) {
                val q = iy * gridX + ix
                qX[q] = ix * stride
                qY[q] = iy * stride
            }
        }
        val sumX = FloatArray(width)
        for (x in 0 until width) {
            var s = 0f
            for (d in -kernelR..kernelR) {
                val px = x + d
                if (px >= 0 && px < width) s += kernel[kernelR + d]
            }
            sumX[x] = s
        }
        val sumY = FloatArray(height)
        for (y in 0 until height) {
            var s = 0f
            for (d in -kernelR..kernelR) {
                val py = y + d
                if (py >= 0 && py < height) s += kernel[kernelR + d]
            }
            sumY[y] = s
        }
        invNorm = FloatArray(qCount)
        for (q in 0 until qCount) {
            invNorm[q] = 1f / (sumX[qX[q]] * sumY[qY[q]])
        }

        // --- Puntos de evaluación afectados por cada nodo -------------------
        val qCounts = IntArray(n)
        for (i in 0 until n) {
            if (counts[i] == 0) continue
            val ix0 = qFirst(nodeMinX[i] - kernelR)
            val ix1 = qEnd(nodeMaxX[i] + kernelR, gridX)
            val iy0 = qFirst(nodeMinY[i] - kernelR)
            val iy1 = qEnd(nodeMaxY[i] + kernelR, gridY)
            if (ix1 > ix0 && iy1 > iy0) {
                qCounts[i] = (ix1 - ix0) * (iy1 - iy0)
            }
        }
        qOff = IntArray(n + 1)
        var totalQ = 0
        var maxQ = 0
        for (i in 0 until n) {
            qOff[i] = totalQ
            totalQ += qCounts[i]
            if (qCounts[i] > maxQ) maxQ = qCounts[i]
        }
        qOff[n] = totalQ
        maxQPerNode = maxQ
        qIdx = IntArray(totalQ)
        var pos = 0
        for (i in 0 until n) {
            if (counts[i] == 0) continue
            val ix0 = qFirst(nodeMinX[i] - kernelR)
            val ix1 = qEnd(nodeMaxX[i] + kernelR, gridX)
            val iy0 = qFirst(nodeMinY[i] - kernelR)
            val iy1 = qEnd(nodeMaxY[i] + kernelR, gridY)
            if (ix1 <= ix0 || iy1 <= iy0) continue
            for (iy in iy0 until iy1) {
                val row = iy * gridX
                for (ix in ix0 until ix1) {
                    qIdx[pos++] = row + ix
                }
            }
        }

        // --- Pesos estáticos W, V, Y ----------------------------------------
        wArr = FloatArray(totalQ)
        vArr = FloatArray(totalQ)
        yArr = FloatArray(totalQ * 3)
        for (i in 0 until n) {
            val p0 = pixOff[i]
            val p1 = pixOff[i + 1]
            val q0 = qOff[i]
            val q1 = qOff[i + 1]
            if (p1 <= p0 || q1 <= q0) continue
            var l = q0
            while (l < q1) {
                val q = qIdx[l]
                val qx = qX[q]
                val qy = qY[q]
                val inv = invNorm[q]
                var sw = 0f
                var sv = 0f
                var yr = 0f
                var yg = 0f
                var yb = 0f
                var a = p0
                while (a < p1) {
                    val dx = qx - pixX[a]
                    if (dx >= -kernelR && dx <= kernelR) {
                        val dy = qy - pixY[a]
                        if (dy >= -kernelR && dy <= kernelR) {
                            val gv = kernel[kernelR + dx] * kernel[kernelR + dy] * inv
                            val cf = pixCoef[a]
                            val wv = gv * cf
                            sw += wv
                            sv += wv * cf
                            val p3 = pixIdx[a] * 3
                            yr += wv * coverRgb[p3]
                            yg += wv * coverRgb[p3 + 1]
                            yb += wv * coverRgb[p3 + 2]
                        }
                    }
                    a++
                }
                wArr[l] = sw
                vArr[l] = sv
                val l3 = l * 3
                yArr[l3] = yr
                yArr[l3 + 1] = yg
                yArr[l3 + 2] = yb
                l++
            }
        }
        onProgress(0.15f)
    }

    /**
     * Método ideal: inicialización por difusión de error + ICM determinista
     * (row-major) hasta convergencia o [maxSweeps].
     */
    fun optimizeIdeal(): IntArray {
        val targets = computeTargets()
        onProgress(0.25f)
        val colors = errorDiffusionInit(targets)
        onProgress(0.40f)
        val P = paintP(colors)
        val moments = computeMoments(P)
        onProgress(0.50f)
        val z = FloatArray(max(1, maxQPerNode) * 3)
        val order = IntArray(n) { it }
        for (sweep in 0 until maxSweeps) {
            val changes = runSweep(order, colors, P, moments, z)
            onProgress(0.50f + 0.50f * (sweep + 1) / maxSweeps)
            if (changes == 0) break
        }
        onProgress(1f)
        return colors
    }

    /**
     * Método rápido: inicialización al color más cercano (paleta + blanco),
     * orden por error local descendente y una sola pasada de ICM sobre una
     * subgrilla más gruesa.
     */
    fun optimizeFast(): IntArray {
        val targets = computeTargets()
        onProgress(0.30f)
        val colors = IntArray(n)
        val errors = FloatArray(n)
        for (i in 0 until n) {
            val t3 = i * 3
            val r = targets[t3]
            val g = targets[t3 + 1]
            val b = targets[t3 + 2]
            val k = nearestCandidate(r, g, b)
            colors[i] = k
            val dr = r - candR[k]
            val dg = g - candG[k]
            val db = b - candB[k]
            errors[i] = dr * dr + dg * dg + db * db
        }
        val order = Array(n) { it }.sortedWith(
            compareByDescending<Int> { errors[it] }.thenBy { it }
        ).toIntArray()
        val P = paintP(colors)
        val moments = computeMoments(P)
        onProgress(0.70f)
        val z = FloatArray(max(1, maxQPerNode) * 3)
        runSweep(order, colors, P, moments, z)
        onProgress(1f)
        return colors
    }

    // ---------------------------------------------------------------------
    // Inicializaciones
    // ---------------------------------------------------------------------

    private fun computeTargets(): FloatArray {
        val targets = FloatArray(n * 3)
        val r2 = sampleRadius * sampleRadius
        for (i in 0 until n) {
            val cx = nodeX[i]
            val cy = nodeY[i]
            val x0 = max(0, (cx - sampleRadius).toInt() - 1)
            val x1 = min(width - 1, (cx + sampleRadius).toInt() + 1)
            val y0 = max(0, (cy - sampleRadius).toInt() - 1)
            val y1 = min(height - 1, (cy + sampleRadius).toInt() + 1)
            var sr = 0f
            var sg = 0f
            var sb = 0f
            var count = 0
            if (x1 >= x0 && y1 >= y0) {
                var y = y0
                while (y <= y1) {
                    val dy = y - cy
                    var x = x0
                    while (x <= x1) {
                        val dx = x - cx
                        if (dx * dx + dy * dy <= r2) {
                            val p3 = (y * width + x) * 3
                            sr += coverRgb[p3]
                            sg += coverRgb[p3 + 1]
                            sb += coverRgb[p3 + 2]
                            count++
                        }
                        x++
                    }
                    y++
                }
            }
            val t3 = i * 3
            if (count == 0) {
                targets[t3] = 255f
                targets[t3 + 1] = 255f
                targets[t3 + 2] = 255f
            } else {
                val inv = 1f / count
                targets[t3] = sr * inv
                targets[t3 + 1] = sg * inv
                targets[t3 + 2] = sb * inv
            }
        }
        return targets
    }

    private fun nearestCandidate(r: Float, g: Float, b: Float): Int {
        var best = 0
        var bestDist = Float.MAX_VALUE
        for (k in 0 until kCount) {
            val dr = candR[k] - r
            val dg = candG[k] - g
            val db = candB[k] - b
            val d = dr * dr + dg * dg + db * db
            if (d < bestDist) {
                bestDist = d
                best = k
            }
        }
        return best
    }

    private fun errorDiffusionInit(targets: FloatArray): IntArray {
        // Filas: los nodos vienen en orden row-major y cada fila es contigua.
        val starts = IntArray(n)
        val lengths = IntArray(n)
        var nRows = 0
        var i = 0
        val rowTol = dotPx * 0.01f
        while (i < n) {
            val y = nodeY[i]
            var j = i + 1
            while (j < n && abs(nodeY[j] - y) <= rowTol) j++
            starts[nRows] = i
            lengths[nRows] = j - i
            nRows++
            i = j
        }
        val err = FloatArray(n * 3)
        val out = IntArray(n)
        val wr = 7f / 16f
        val wbl = 3f / 16f
        val wbr = 5f / 16f
        for (row in 0 until nRows) {
            val start = starts[row]
            val len = lengths[row]
            val parity = row and 1
            for (c in 0 until len) {
                val idx = start + c
                val t3 = idx * 3
                val wantR = targets[t3] + err[t3]
                val wantG = targets[t3 + 1] + err[t3 + 1]
                val wantB = targets[t3 + 2] + err[t3 + 2]
                val best = nearestCandidate(wantR, wantG, wantB)
                out[idx] = best
                val eR = wantR - candR[best]
                val eG = wantG - candG[best]
                val eB = wantB - candB[best]

                val hasRight = c + 1 < len
                var leftIdx = -1
                var rightIdx = -1
                var wLeft = 0f
                var wRight = 0f
                if (row + 1 < nRows) {
                    val ns = starts[row + 1]
                    val nl = lengths[row + 1]
                    val leftC: Int
                    val rightC: Int
                    if (parity == 0) {
                        leftC = c - 1
                        rightC = c
                    } else {
                        leftC = c
                        rightC = c + 1
                    }
                    if (leftC in 0 until nl) {
                        leftIdx = ns + leftC
                        wLeft = wbl
                    }
                    if (rightC in 0 until nl) {
                        rightIdx = ns + rightC
                        wRight = wbr
                    }
                }
                val wsum = (if (hasRight) wr else 0f) + wLeft + wRight
                if (wsum > 0f) {
                    if (hasRight) {
                        val f = wr / wsum
                        val j3 = (idx + 1) * 3
                        err[j3] += eR * f
                        err[j3 + 1] += eG * f
                        err[j3 + 2] += eB * f
                    }
                    if (leftIdx >= 0) {
                        val f = wLeft / wsum
                        val j3 = leftIdx * 3
                        err[j3] += eR * f
                        err[j3 + 1] += eG * f
                        err[j3 + 2] += eB * f
                    }
                    if (rightIdx >= 0) {
                        val f = wRight / wsum
                        val j3 = rightIdx * 3
                        err[j3] += eR * f
                        err[j3 + 1] += eG * f
                        err[j3 + 2] += eB * f
                    }
                }
            }
        }
        return out
    }

    // ---------------------------------------------------------------------
    // Momentos y optimización incremental
    // ---------------------------------------------------------------------

    private fun paintP(colorsIdx: IntArray): FloatArray {
        val p = FloatArray(pixelCount * 3)
        for (px in 0 until pixelCount) {
            val p3 = px * 3
            val b = base[px]
            p[p3] = b * coverRgb[p3]
            p[p3 + 1] = b * coverRgb[p3 + 1]
            p[p3 + 2] = b * coverRgb[p3 + 2]
        }
        for (i in 0 until n) {
            val k = colorsIdx[i]
            val cr = candR[k]
            val cg = candG[k]
            val cb = candB[k]
            val p0 = pixOff[i]
            val p1 = pixOff[i + 1]
            var a = p0
            while (a < p1) {
                val cp = pixCoef[a]
                val p3 = pixIdx[a] * 3
                p[p3] += cr * cp
                p[p3 + 1] += cg * cp
                p[p3 + 2] += cb * cp
                a++
            }
        }
        return p
    }

    private class Moments(
        val muA: FloatArray,
        val varA: FloatArray,
        val muP: FloatArray,
        val muP2: FloatArray,
        val muAP: FloatArray
    )

    private fun computeMoments(p: FloatArray): Moments {
        val muA = FloatArray(qCount * 3)
        val varA = FloatArray(qCount * 3)
        val muP = FloatArray(qCount * 3)
        val muP2 = FloatArray(qCount * 3)
        val muAP = FloatArray(qCount * 3)

        val tA = FloatArray(width)
        val tA2 = FloatArray(width)
        val tP = FloatArray(width)
        val tP2 = FloatArray(width)
        val tAP = FloatArray(width)

        for (ch in 0 until 3) {
            for (iy in 0 until gridY) {
                val qy = iy * stride
                val yLo = max(0, qy - kernelR)
                val yHi = min(height - 1, qy + kernelR)
                for (x in 0 until width) {
                    var sA = 0f
                    var sA2 = 0f
                    var sP = 0f
                    var sP2 = 0f
                    var sAP = 0f
                    var py = yLo
                    while (py <= yHi) {
                        val w = kernel[kernelR + (py - qy)]
                        val p3 = (py * width + x) * 3 + ch
                        val av = coverRgb[p3]
                        val pv = p[p3]
                        sA += w * av
                        sA2 += w * av * av
                        sP += w * pv
                        sP2 += w * pv * pv
                        sAP += w * av * pv
                        py++
                    }
                    tA[x] = sA
                    tA2[x] = sA2
                    tP[x] = sP
                    tP2[x] = sP2
                    tAP[x] = sAP
                }
                for (ix in 0 until gridX) {
                    val qx = ix * stride
                    val xLo = max(0, qx - kernelR)
                    val xHi = min(width - 1, qx + kernelR)
                    var sA = 0f
                    var sA2 = 0f
                    var sP = 0f
                    var sP2 = 0f
                    var sAP = 0f
                    var px = xLo
                    while (px <= xHi) {
                        val w = kernel[kernelR + (px - qx)]
                        sA += w * tA[px]
                        sA2 += w * tA2[px]
                        sP += w * tP[px]
                        sP2 += w * tP2[px]
                        sAP += w * tAP[px]
                        px++
                    }
                    val q = iy * gridX + ix
                    val inv = invNorm[q]
                    val qi = q * 3 + ch
                    val ma = sA * inv
                    val mp = sP * inv
                    muA[qi] = ma
                    varA[qi] = max(0f, sA2 * inv - ma * ma)
                    muP[qi] = mp
                    muP2[qi] = max(sP2 * inv, mp * mp)
                    muAP[qi] = sAP * inv
                }
            }
        }
        return Moments(muA, varA, muP, muP2, muAP)
    }

    private fun runSweep(
        order: IntArray,
        colorsIdx: IntArray,
        p: FloatArray,
        moments: Moments,
        z: FloatArray
    ): Int {
        val muA = moments.muA
        val varA = moments.varA
        val muP = moments.muP
        val muP2 = moments.muP2
        val muAP = moments.muAP
        var changes = 0
        val eps = 1e-4

        for (oi in order.indices) {
            val i = order[oi]
            val p0 = pixOff[i]
            val p1 = pixOff[i + 1]
            val q0 = qOff[i]
            val q1 = qOff[i + 1]
            if (q1 <= q0) continue
            val cur = colorsIdx[i]
            val curR = candR[cur]
            val curG = candG[cur]
            val curB = candB[cur]
            val m = q1 - q0
            val m3 = m * 3
            var zi = 0
            while (zi < m3) {
                z[zi] = 0f
                zi++
            }

            // Z(l, ch) = sum_p G(q - p) * coef_i(p) * P(p, ch)
            var l = q0
            while (l < q1) {
                val q = qIdx[l]
                val qx = qX[q]
                val qy = qY[q]
                val inv = invNorm[q]
                var zr = 0f
                var zg = 0f
                var zb = 0f
                var a = p0
                while (a < p1) {
                    val dx = qx - pixX[a]
                    if (dx >= -kernelR && dx <= kernelR) {
                        val dy = qy - pixY[a]
                        if (dy >= -kernelR && dy <= kernelR) {
                            val gv = kernel[kernelR + dx] * kernel[kernelR + dy] * inv * pixCoef[a]
                            val p3 = pixIdx[a] * 3
                            zr += gv * p[p3]
                            zg += gv * p[p3 + 1]
                            zb += gv * p[p3 + 2]
                        }
                    }
                    a++
                }
                val k3 = (l - q0) * 3
                z[k3] = zr
                z[k3 + 1] = zg
                z[k3 + 2] = zb
                l++
            }

            // SSIM actual sumado en los puntos afectados
            var oldSum = 0.0
            l = q0
            while (l < q1) {
                val q = qIdx[l]
                val q3 = q * 3
                var ma = muA[q3]
                var mp = muP[q3]
                oldSum += ssim(ma, varA[q3], mp, muP2[q3] - mp * mp, muAP[q3] - ma * mp)
                    .toDouble()
                ma = muA[q3 + 1]
                mp = muP[q3 + 1]
                oldSum += ssim(ma, varA[q3 + 1], mp, muP2[q3 + 1] - mp * mp, muAP[q3 + 1] - ma * mp)
                    .toDouble()
                ma = muA[q3 + 2]
                mp = muP[q3 + 2]
                oldSum += ssim(ma, varA[q3 + 2], mp, muP2[q3 + 2] - mp * mp, muAP[q3 + 2] - ma * mp)
                    .toDouble()
                l++
            }

            var bestIdx = cur
            var bestSum = oldSum
            for (cand in 0 until kCount) {
                if (cand == cur) continue
                val dR = candR[cand] - curR
                val dG = candG[cand] - curG
                val dB = candB[cand] - curB
                val dR2 = dR * dR
                val dG2 = dG * dG
                val dB2 = dB * dB
                var newSum = 0.0
                l = q0
                while (l < q1) {
                    val q = qIdx[l]
                    val q3 = q * 3
                    val l3 = l * 3
                    val k3 = (l - q0) * 3
                    val wl = wArr[l]
                    val vl = vArr[l]

                    var ma = muA[q3]
                    var mp = muP[q3] + dR * wl
                    var mp2 = muP2[q3] + 2f * dR * z[k3] + dR2 * vl
                    var map = muAP[q3] + dR * yArr[l3]
                    newSum += ssim(ma, varA[q3], mp, mp2 - mp * mp, map - ma * mp).toDouble()

                    ma = muA[q3 + 1]
                    mp = muP[q3 + 1] + dG * wl
                    mp2 = muP2[q3 + 1] + 2f * dG * z[k3 + 1] + dG2 * vl
                    map = muAP[q3 + 1] + dG * yArr[l3 + 1]
                    newSum += ssim(ma, varA[q3 + 1], mp, mp2 - mp * mp, map - ma * mp).toDouble()

                    ma = muA[q3 + 2]
                    mp = muP[q3 + 2] + dB * wl
                    mp2 = muP2[q3 + 2] + 2f * dB * z[k3 + 2] + dB2 * vl
                    map = muAP[q3 + 2] + dB * yArr[l3 + 2]
                    newSum += ssim(ma, varA[q3 + 2], mp, mp2 - mp * mp, map - ma * mp).toDouble()

                    l++
                }
                if (newSum > bestSum + eps) {
                    bestSum = newSum
                    bestIdx = cand
                }
            }

            if (bestIdx != cur) {
                changes++
                val dR = candR[bestIdx] - curR
                val dG = candG[bestIdx] - curG
                val dB = candB[bestIdx] - curB
                val dR2 = dR * dR
                val dG2 = dG * dG
                val dB2 = dB * dB
                var a = p0
                while (a < p1) {
                    val cp = pixCoef[a]
                    val p3 = pixIdx[a] * 3
                    p[p3] += dR * cp
                    p[p3 + 1] += dG * cp
                    p[p3 + 2] += dB * cp
                    a++
                }
                l = q0
                while (l < q1) {
                    val q = qIdx[l]
                    val q3 = q * 3
                    val l3 = l * 3
                    val k3 = (l - q0) * 3
                    val wl = wArr[l]
                    val vl = vArr[l]

                    muP[q3] += dR * wl
                    muP2[q3] += 2f * dR * z[k3] + dR2 * vl
                    muAP[q3] += dR * yArr[l3]

                    muP[q3 + 1] += dG * wl
                    muP2[q3 + 1] += 2f * dG * z[k3 + 1] + dG2 * vl
                    muAP[q3 + 1] += dG * yArr[l3 + 1]

                    muP[q3 + 2] += dB * wl
                    muP2[q3 + 2] += 2f * dB * z[k3 + 2] + dB2 * vl
                    muAP[q3 + 2] += dB * yArr[l3 + 2]

                    l++
                }
                colorsIdx[i] = bestIdx
            }
        }
        return changes
    }

    private fun qFirst(target: Int): Int {
        if (target <= 0) return 0
        return (target + stride - 1) / stride
    }

    private fun qEnd(target: Int, gridSize: Int): Int {
        if (target < 0) return 0
        val last = target / stride
        return min(gridSize, last + 1)
    }

    private fun ssim(ma: Float, va: Float, mp: Float, vp: Float, cov: Float): Float {
        val num = (2f * ma * mp + c1) * (2f * cov + c2)
        val den = (ma * ma + mp * mp + c1) * (va + vp + c2)
        return num / den
    }

    companion object {
        private const val WHITE = -0x1 // 0xFFFFFFFF ARGB
    }
}
