package com.hexapinta.app

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import com.hexapinta.app.databinding.ActivityAddsetBinding

class AddColorSetActivity : AppCompatActivity() {
    private lateinit var binding: ActivityAddsetBinding
    private val pickImage = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { loadSource(it) }
    }
    private var sourceUri: Uri? = null
    private var sourceBitmap: Bitmap? = null
    private val detectedCircles = mutableListOf<CircleDetector.Circle>()
    private val manualCircles = mutableListOf<CircleDetector.Circle>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityAddsetBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val uriStr = intent.getStringExtra("image_uri")
        if (uriStr != null) sourceUri = Uri.parse(uriStr)

        binding.btnPickCircles.setOnClickListener { pickImage.launch(arrayOf("image/*")) }
        binding.btnDetect.setOnClickListener { onDetect() }
        binding.btnSaveSet.setOnClickListener { onSaveSet() }
        binding.btnAddCircle.setOnClickListener { showAddCircleDialog() }
        setupSliders()
        if (sourceUri != null) loadSource(sourceUri!!)
    }

    override fun onResume() {
        super.onResume()
        if (sourceUri != null && sourceBitmap == null) loadSource(sourceUri!!)
    }

    private fun setupSliders() {
        fun row(sb: SeekBar, tv: TextView, max: Int, default: Int, label: (Int) -> String) {
            sb.max = max
            sb.progress = default
            tv.text = label(default)
            sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                    tv.text = label(progress)
                }
                override fun onStartTrackingTouch(seekBar: SeekBar) {}
                override fun onStopTrackingTouch(seekBar: SeekBar) {}
            })
        }
        row(binding.sbTol, binding.tvTolVal, 100, 28) { it.toString() }
        row(binding.sbCirc, binding.tvCircVal, 90, 40) { "%.2f".format(it / 100f) }
        row(binding.sbMinpix, binding.tvMinpixVal, 300, 50) { it.toString() }
        row(binding.sbDisted, binding.tvDistedVal, 120, 25) { it.toString() }
        row(binding.sbMaxc, binding.tvMaxcVal, 64, 32) { it.toString() }
    }

    private fun params(): CircleDetector.DetectionParams = CircleDetector.DetectionParams(
        maxWorkSize = 400,
        bucketMinCount = 15,
        maxBuckets = binding.sbMaxc.progress,
        colorDedupeDist = binding.sbDisted.progress,
        floodTolerance = binding.sbTol.progress,
        minPixels = binding.sbMinpix.progress,
        circMin = binding.sbCirc.progress / 100f
    )

    private fun loadSource(uri: Uri) {
        sourceBitmap = ImageUtils.decodeBitmapFromUri(this, uri, 900)
        if (sourceBitmap == null) {
            binding.tvCirclesInfo.text = getString(R.string.msg_error, "No se pudo leer la imagen")
        } else {
            binding.ivDetectPreview.setImageBitmap(sourceBitmap)
            binding.tvCirclesInfo.text = "Imagen cargada. Pulsa detectar."
            clearCircles()
        }
    }

    private fun clearCircles() {
        detectedCircles.clear()
        manualCircles.clear()
        refreshCirclesList()
    }

    private fun onDetect() {
        val bmp = sourceBitmap ?: return
        binding.tvCirclesInfo.text = "Detectando circulos..."
        binding.btnDetect.isEnabled = false
        Thread {
            val circles = CircleDetector.detectColors(bmp, params())
            detectedCircles.clear()
            detectedCircles.addAll(circles)
            Handler(Looper.getMainLooper()).post {
                binding.btnDetect.isEnabled = true
                redraw()
                if (circles.isEmpty()) {
                    binding.tvCirclesInfo.text = getString(R.string.msg_no_circles) + "\n" + getString(R.string.msg_circles_tips)
                } else {
                    binding.tvCirclesInfo.text = getString(R.string.msg_circles_found, circles.size)
                }
            }
        }.start()
    }

    private fun showAddCircleDialog() {
        val bmp = sourceBitmap ?: return
        val container = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(16, 16, 16, 16) }
        val etX = EditText(this).apply { inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL; hint = getString(R.string.dialog_add_x) }
        val etY = EditText(this).apply { inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL; hint = getString(R.string.dialog_add_y) }
        val etR = EditText(this).apply { inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL; hint = getString(R.string.dialog_add_r) }
        container.addView(etX); container.addView(etY); container.addView(etR)
        AlertDialog.Builder(this).setTitle(R.string.dialog_add_title).setView(container)
            .setPositiveButton("Agregar") { _, _ ->
                val x = etX.text.toString().toDoubleOrNull() ?: run { Toast.makeText(this@AddColorSetActivity, R.string.msg_invalid_circle, Toast.LENGTH_SHORT).show(); return@setPositiveButton }
                val y = etY.text.toString().toDoubleOrNull() ?: run { Toast.makeText(this@AddColorSetActivity, R.string.msg_invalid_circle, Toast.LENGTH_SHORT).show(); return@setPositiveButton }
                val r = etR.text.toString().toDoubleOrNull() ?: run { Toast.makeText(this@AddColorSetActivity, R.string.msg_invalid_circle, Toast.LENGTH_SHORT).show(); return@setPositiveButton }
                val xi = x.toInt(); val yi = y.toInt(); val ri = r.toInt().coerceIn(1, maxOf(bmp.width, bmp.height))
                if (xi !in 0 until bmp.width || yi !in 0 until bmp.height) {
                    Toast.makeText(this@AddColorSetActivity, R.string.msg_invalid_circle, Toast.LENGTH_SHORT).show(); return@setPositiveButton
                }
                val color = sampleColor(bmp, xi, yi, ri)
                manualCircles.add(CircleDetector.Circle(xi, yi, ri, color))
                redraw()
                Toast.makeText(this@AddColorSetActivity, R.string.msg_manual_added, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun sampleColor(bmp: Bitmap, cx: Int, cy: Int, radius: Int): Int {
        val w = bmp.width; val h = bmp.height
        val r2 = radius * radius
        var rr = 0; var gg = 0; var bb = 0; var n = 0
        for (y in Math.max(0, cy - radius)..Math.min(h - 1, cy + radius)) {
            for (x in Math.max(0, cx - radius)..Math.min(w - 1, cx + radius)) {
                val dx = x - cx; val dy = y - cy
                if (dx * dx + dy * dy <= r2) {
                    val c = bmp.getPixel(x, y)
                    rr += Color.red(c); gg += Color.green(c); bb += Color.blue(c); n++
                }
            }
        }
        return if (n == 0) Color.BLACK else Color.rgb(rr / n, gg / n, bb / n)
    }

    private fun redraw() {
        val bmp = sourceBitmap ?: return
        binding.ivDetectPreview.setImageBitmap(drawCircles(bmp))
        binding.tvCirclesInfo.text = "Detectados: ${detectedCircles.size}  Manuales: ${manualCircles.size}"
        refreshCirclesList()
    }

    private fun drawCircles(bmp: Bitmap): Bitmap {
        val copy = bmp.copy(Bitmap.Config.ARGB_8888, true)
        val c = Canvas(copy)
        val ringDet = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.RED; style = Paint.Style.STROKE; strokeWidth = 4f }
        val ringMan = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#2196F3"); style = Paint.Style.STROKE; strokeWidth = 4f }
        val dotDet = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.RED }
        val dotMan = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#2196F3") }
        for (ci in detectedCircles) {
            c.drawCircle(ci.x.toFloat(), ci.y.toFloat(), ci.r.toFloat(), ringDet)
            c.drawCircle(ci.x.toFloat(), ci.y.toFloat(), 6f, dotDet)
        }
        for (ci in manualCircles) {
            c.drawCircle(ci.x.toFloat(), ci.y.toFloat(), ci.r.toFloat(), ringMan)
            c.drawCircle(ci.x.toFloat(), ci.y.toFloat(), 6f, dotMan)
        }
        return copy
    }

    private fun refreshCirclesList() {
        binding.llCircles.removeAllViews()
        val all = detectedCircles + manualCircles
        for ((i, ci) in all.withIndex()) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                setPadding(6, 6, 6, 6)
            }
            val swatch = View(this).apply {
                layoutParams = LinearLayout.LayoutParams(24, 24)
                setBackgroundColor(ci.color)
            }
            val txt = TextView(this).apply {
                text = "(${ci.x},${ci.y}) r=${ci.r}  #${colorHex(ci.color)}"
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                setPadding(8, 0, 8, 0)
            }
            val del = MaterialButton(this).apply {
                text = getString(R.string.action_delete)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            del.setOnClickListener { removeCircle(i) }
            row.addView(swatch); row.addView(txt); row.addView(del)
            binding.llCircles.addView(row)
        }
    }

    private fun removeCircle(index: Int) {
        if (index < detectedCircles.size) detectedCircles.removeAt(index)
        else manualCircles.removeAt(index - detectedCircles.size)
        redraw()
    }

    private fun colorHex(c: Int): String = "%06X".format(0xFFFFFF and c)

    private fun onSaveSet() {
        val name = binding.etSetName.text.toString().trim()
        if (name.isEmpty()) { binding.etSetName.error = getString(R.string.hint_set_name); return }
        val all = detectedCircles + manualCircles
        if (all.isEmpty()) { Toast.makeText(this, R.string.msg_no_circles, Toast.LENGTH_SHORT).show(); return }
        ColorLibrary.add(this, ColorSet(name, all.map { it.color }))
        Toast.makeText(this, "Set '$name' guardado", Toast.LENGTH_SHORT).show()
        setResult(RESULT_OK)
        finish()
    }

    override fun onDestroy() {
        sourceBitmap?.recycle()
        super.onDestroy()
    }
}
