package com.hexapinta.app

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.ArrayAdapter
import android.widget.ImageView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.hexapinta.app.databinding.ActivityGridBinding

class GridPreviewActivity : AppCompatActivity() {
    private lateinit var binding: ActivityGridBinding
    private val pickImage = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { loadSource(it) }
    }
    private var sourceUri: Uri? = null
    private var sourceBitmap: Bitmap? = null
    private var currentB: Bitmap? = null
    private var currentPainted: Bitmap? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityGridBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        val uriStr = intent.getStringExtra("image_uri")
        if (uriStr != null) sourceUri = Uri.parse(uriStr)

        binding.spColorSet.adapter = ArrayAdapter<ColorSet>(this, android.R.layout.simple_spinner_item, mutableListOf())
            .also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        refreshColorSets()

        binding.btnManageLibrary.setOnClickListener {
            startActivity(Intent(this@GridPreviewActivity, ColorLibraryActivity::class.java))
        }

        binding.btnGenerate.setOnClickListener { onGenerate() }
        binding.btnSave.setOnClickListener { onSave() }
        binding.btnSavePainted.setOnClickListener { onSavePainted() }
        binding.btnSave.isEnabled = false
        binding.btnSavePainted.isEnabled = false
    }

    override fun onResume() {
        super.onResume()
        refreshColorSets()
        if (sourceUri != null && sourceBitmap == null) loadSource(sourceUri!!)
    }

    private fun refreshColorSets() {
        val sets = ColorLibrary.load(this)
        val adapter = binding.spColorSet.adapter as ArrayAdapter<ColorSet>
        adapter.clear()
        if (sets.isEmpty()) adapter.add(ColorSet("(agrega un set)", emptyList()))
        else adapter.addAll(sets)
        adapter.notifyDataSetChanged()
        binding.btnGenerate.isEnabled = sets.isNotEmpty()
        if (sets.isEmpty()) binding.tvStatus.text = getString(R.string.msg_select_set)
    }

    private fun loadSource(uri: Uri) {
        sourceBitmap = ImageUtils.decodeBitmapFromUri(this, uri, 1200)
        if (sourceBitmap == null) {
            binding.tvStatus.text = getString(R.string.msg_error, "No se pudo leer la imagen")
        }
    }

    private fun onGenerate() {
        val sets = ColorLibrary.load(this)
        if (sets.isEmpty()) { binding.tvStatus.text = getString(R.string.msg_select_set); return }
        val selected = binding.spColorSet.selectedItem as ColorSet
        if (selected.colors.isEmpty()) { binding.tvStatus.text = getString(R.string.msg_select_set); return }

        val mm = try { binding.etDotMm.text.toString().toFloat() } catch (e: Exception) { 5f }
        val dpi = try { binding.etDpi.text.toString().toInt() } catch (e: Exception) { 300 }
        val (w, h) = ImageUtils.a4SizePx(dpi)
        val dotPx = ImageUtils.mmToPx(mm, dpi)

        binding.tvStatus.text = getString(R.string.msg_generating)
        binding.btnGenerate.isEnabled = false

        val src = sourceBitmap ?: return
        Thread {
            val images = HexGridGenerator.generateBoth(src, w, h, dotPx, selected.colors)
            Handler(Looper.getMainLooper()).post {
                val oldB = currentB
                val oldPainted = currentPainted
                currentB = images.guide
                currentPainted = images.painted
                showPreview(images.guide, binding.ivPreviewB)
                showPreview(images.painted, binding.ivPreviewPainted)
                oldB?.recycle()
                oldPainted?.recycle()
                binding.btnGenerate.isEnabled = true
                binding.btnSave.isEnabled = true
                binding.btnSavePainted.isEnabled = true
                binding.tvStatus.text = "Listo: ${w}x$h px (A4 @ $dpi DPI), punto $dotPx px"
            }
        }.start()
    }

    private fun showPreview(bmp: Bitmap, imageView: ImageView) {
        imageView.setImageBitmap(bmp)
    }

    private fun onSave() {
        val b = currentB ?: return
        val file = ImageUtils.saveBitmapPng(this, b, "HexaPinta_A4") ?: run {
            binding.tvStatus.text = getString(R.string.msg_error, "No se pudo guardar")
            return
        }
        binding.tvStatus.text = getString(R.string.msg_saved) + " ${file.absolutePath}"
        val intent = ImageUtils.shareFile(this, file)
        startActivity(intent)
    }

    private fun onSavePainted() {
        val b = currentPainted ?: return
        val file = ImageUtils.saveBitmapPng(this, b, "HexaPinta_A4_pintada") ?: run {
            binding.tvStatus.text = getString(R.string.msg_error, "No se pudo guardar")
            return
        }
        binding.tvStatus.text = getString(R.string.msg_saved_painted) + " ${file.absolutePath}"
        val intent = ImageUtils.shareFile(this, file, "Compartir imagen pintada")
        startActivity(intent)
    }

    override fun onOptionsItemSelected(item: android.view.MenuItem): Boolean {
        if (item.itemId == android.R.id.home) { finish(); return true }
        return super.onOptionsItemSelected(item)
    }

    override fun onDestroy() {
        sourceBitmap?.recycle()
        currentB?.recycle()
        currentPainted?.recycle()
        super.onDestroy()
    }
}
