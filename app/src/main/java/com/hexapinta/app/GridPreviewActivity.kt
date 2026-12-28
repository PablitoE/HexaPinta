package com.hexapinta.app

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.AdapterView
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
    private val saveBLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { uri ->
        uri?.let { onSaveBToUri(it) }
    }
    private val savePaintedLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { uri ->
        uri?.let { onSavePaintedToUri(it) }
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

        // Selector de método de generación
        val methods = arrayOf(
            getString(R.string.method_nearest),
            getString(R.string.method_ssim_local),
            getString(R.string.method_ssim_global),
            getString(R.string.method_ssim_rapido),
            getString(R.string.method_ssim_optimo)
        )
        binding.spGenerationMethod.adapter = ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, methods)
            .also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        binding.spGenerationMethod.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val isNewMethod = position >= 3
                // Los métodos nuevos siempre consideran blanco como candidato.
                binding.cbUnpainted.isEnabled = !isNewMethod
                if (isNewMethod) binding.cbUnpainted.isChecked = false
            }

            override fun onNothingSelected(parent: AdapterView<*>?) { }
        }

        binding.btnManageLibrary.setOnClickListener {
            startActivity(Intent(this@GridPreviewActivity, ColorLibraryActivity::class.java))
        }

        binding.btnGenerate.setOnClickListener { onGenerate() }
        binding.btnSave.setOnClickListener { onSave() }
        binding.btnSavePainted.setOnClickListener { onSavePainted() }
        binding.btnSave.isEnabled = false
        binding.btnSavePainted.isEnabled = false

        binding.pbProgress.progress = 0
        binding.pbProgress.isIndeterminate = false
        binding.pbProgress.visibility = android.view.View.GONE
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

    private fun selectedMethod(): HexGridGenerator.GenerationMethod {
        return when (binding.spGenerationMethod.selectedItemPosition) {
            1 -> HexGridGenerator.GenerationMethod.SSIM_LOCAL
            2 -> HexGridGenerator.GenerationMethod.SSIM_GLOBAL
            3 -> HexGridGenerator.GenerationMethod.SSIM_RAPIDO
            4 -> HexGridGenerator.GenerationMethod.SSIM_OPTIMO
            else -> HexGridGenerator.GenerationMethod.NEAREST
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

        val method = selectedMethod()
        val isNewMethod = method == HexGridGenerator.GenerationMethod.SSIM_RAPIDO ||
                method == HexGridGenerator.GenerationMethod.SSIM_OPTIMO
        val params = HexGridGenerator.GenerationParams(
            method = method,
            paintUnpainted = !isNewMethod && binding.cbUnpainted.isChecked,
            unpaintedThreshold = 0.95f,
            drawBlackSymbols = binding.cbBlackSymbols.isChecked
        )

        binding.tvStatus.text = getString(R.string.msg_generating)
        binding.btnGenerate.isEnabled = false
        binding.btnSave.isEnabled = false
        binding.btnSavePainted.isEnabled = false
        binding.pbProgress.visibility = android.view.View.VISIBLE
        binding.pbProgress.progress = 0

        val src = sourceBitmap ?: return
        Thread {
            val images = HexGridGenerator.generateBoth(src, w, h, dotPx, selected.colors, params) { p ->
                Handler(Looper.getMainLooper()).post {
                    binding.pbProgress.progress = (p * 100).toInt()
                }
            }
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
                binding.pbProgress.visibility = android.view.View.GONE
                binding.tvStatus.text = "Listo: ${w}x$h px (A4 @ $dpi DPI), punto $dotPx px, método: ${binding.spGenerationMethod.selectedItem}"
            }
        }.start()
    }

    private fun showPreview(bmp: Bitmap, imageView: ImageView) {
        imageView.setImageBitmap(bmp)
    }

    private fun onSave() {
        currentB ?: return
        saveBLauncher.launch("HexaPinta_A4.png")
    }

    private fun onSavePainted() {
        currentPainted ?: return
        savePaintedLauncher.launch("HexaPinta_A4_pintada.png")
    }

    private fun onSaveBToUri(uri: Uri) {
        val b = currentB ?: return
        if (ImageUtils.saveBitmapPngToUri(this, b, uri)) {
            binding.tvStatus.text = getString(R.string.msg_saved) + " $uri"
        } else {
            binding.tvStatus.text = getString(R.string.msg_error, "No se pudo guardar")
        }
    }

    private fun onSavePaintedToUri(uri: Uri) {
        val b = currentPainted ?: return
        if (ImageUtils.saveBitmapPngToUri(this, b, uri)) {
            binding.tvStatus.text = getString(R.string.msg_saved_painted) + " $uri"
        } else {
            binding.tvStatus.text = getString(R.string.msg_error, "No se pudo guardar")
        }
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
