package com.hexapinta.app

import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.hexapinta.app.databinding.ActivityAddsetBinding

class AddColorSetActivity : AppCompatActivity() {
    private lateinit var binding: ActivityAddsetBinding
    private val pickImage = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { loadSource(it) }
    }
    private var sourceUri: Uri? = null
    private var sourceBitmap: Bitmap? = null
    private var detectedColors: List<Int> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityAddsetBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val uriStr = intent.getStringExtra("image_uri")
        if (uriStr != null) sourceUri = Uri.parse(uriStr)

        binding.btnPickCircles.setOnClickListener { pickImage.launch(arrayOf("image/*")) }
        binding.btnDetect.setOnClickListener { onDetect() }
        binding.btnSaveSet.setOnClickListener { onSaveSet() }
        if (sourceUri != null) loadSource(sourceUri!!)
    }

    override fun onResume() {
        super.onResume()
        if (sourceUri != null && sourceBitmap == null) loadSource(sourceUri!!)
    }

    private fun loadSource(uri: Uri) {
        sourceBitmap = ImageUtils.decodeBitmapFromUri(this, uri, 900)
        if (sourceBitmap == null) {
            binding.tvCirclesInfo.text = getString(R.string.msg_error, "No se pudo leer la imagen")
        } else {
            binding.ivDetectPreview.setImageBitmap(sourceBitmap)
            binding.tvCirclesInfo.text = "Imagen cargada. Pulsa detectar."
        }
    }

    private fun onDetect() {
        val bmp = sourceBitmap ?: return
        binding.tvCirclesInfo.text = "Detectando circulos..."
        binding.btnDetect.isEnabled = false
        Thread {
            val circles = CircleDetector.detectColors(bmp)
            detectedColors = circles.map { it.color }
            val preview = drawCircles(bmp, circles)
            Handler(Looper.getMainLooper()).post {
                binding.ivDetectPreview.setImageBitmap(preview)
                binding.btnDetect.isEnabled = true
                if (circles.isEmpty()) {
                    binding.tvCirclesInfo.text = getString(R.string.msg_no_circles) + "\n" + getString(R.string.msg_circles_tips)
                } else {
                    binding.tvCirclesInfo.text = getString(R.string.msg_circles_found, circles.size)
                }
            }
        }.start()
    }

    private fun drawCircles(bmp: Bitmap, circles: List<CircleDetector.Circle>): Bitmap {
        val copy = bmp.copy(Bitmap.Config.ARGB_8888, true)
        val c = Canvas(copy)
        val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.RED; style = Paint.Style.STROKE; strokeWidth = 4f }
        val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.RED }
        for (ci in circles) {
            c.drawCircle(ci.x.toFloat(), ci.y.toFloat(), ci.r.toFloat(), ring)
            c.drawCircle(ci.x.toFloat(), ci.y.toFloat(), 6f, dot)
        }
        return copy
    }

    private fun onSaveSet() {
        val name = binding.etSetName.text.toString().trim()
        if (name.isEmpty()) { binding.etSetName.error = getString(R.string.hint_set_name); return }
        if (detectedColors.isEmpty()) { Toast.makeText(this, R.string.msg_no_circles, Toast.LENGTH_SHORT).show(); return }
        ColorLibrary.add(this, ColorSet(name, detectedColors))
        Toast.makeText(this, "Set '$name' guardado", Toast.LENGTH_SHORT).show()
        setResult(RESULT_OK)
        finish()
    }

    override fun onDestroy() {
        sourceBitmap?.recycle()
        super.onDestroy()
    }
}
