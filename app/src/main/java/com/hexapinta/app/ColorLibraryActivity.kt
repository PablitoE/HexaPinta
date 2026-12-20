package com.hexapinta.app

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.hexapinta.app.databinding.ActivityLibraryBinding
import com.hexapinta.app.databinding.ItemColorSetBinding
import com.yalantis.ucrop.UCrop
import com.yalantis.ucrop.UCropActivity
import java.io.File

class ColorLibraryActivity : AppCompatActivity() {
    private lateinit var binding: ActivityLibraryBinding
    private val pickImage = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let {
            val intent = Intent(this@ColorLibraryActivity, AddColorSetActivity::class.java).apply {
                putExtra("image_uri", it.toString())
            }
            startActivity(intent)
        }
    }
    private val takePicture = registerForActivityResult(ActivityResultContracts.TakePicture()) { success ->
        if (success) photoOutputUri?.let { uri ->
            val destFile = File(externalCacheDir, "crop_${System.currentTimeMillis()}.jpg")
            val destUri = FileProvider.getUriForFile(this@ColorLibraryActivity, "${packageName}.fileprovider", destFile)
            val options = UCrop.Options().apply {
                setFreeStyleCropEnabled(true)
                setShowCropFrame(false)
                setShowCropGrid(false)
            }
            val cropIntent = UCrop.of(uri, destUri)
                .withOptions(options)
                .getIntent(this@ColorLibraryActivity)
            cropImage.launch(cropIntent)
        } else {
            Toast.makeText(this@ColorLibraryActivity, "No se pudo tomar la foto", Toast.LENGTH_SHORT).show()
        }
    }
    private val cropImage = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) {
            result.data?.let { data ->
                val cropUri = UCrop.getOutput(data)
                cropUri?.let { uri ->
                    val intent = Intent(this@ColorLibraryActivity, AddColorSetActivity::class.java).apply {
                        putExtra("image_uri", uri.toString())
                    }
                    startActivity(intent)
                }
            }
        } else {
            result.data?.let { data ->
                val error = UCrop.getError(data)
                if (error != null) {
                    Toast.makeText(this@ColorLibraryActivity, "Error al recortar: ${error.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
    private val requestCameraPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) takePhoto() else Toast.makeText(this, "Se necesita permiso de cámara", Toast.LENGTH_SHORT).show()
    }
    private var photoOutputUri: Uri? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        photoOutputUri = savedInstanceState?.getParcelable("photo_output_uri")
        binding = ActivityLibraryBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        binding.rvSets.layoutManager = LinearLayoutManager(this)
        binding.rvSets.adapter = SetsAdapter(this, ColorLibrary.load(this)) { pos ->
            AlertDialog.Builder(this)
                .setTitle("Eliminar set")
                .setMessage("¿Eliminar este set de colores?")
                .setPositiveButton("Eliminar") { _, _ ->
                    ColorLibrary.remove(this@ColorLibraryActivity, pos)
                    reload()
                }
                .setNegativeButton("Cancelar", null)
                .show()
        }
        reload()

        binding.btnAddSet.setOnClickListener {
            val items = arrayOf(getString(R.string.btn_pick_file), getString(R.string.btn_take_photo))
            AlertDialog.Builder(this)
                .setTitle(getString(R.string.msg_photo_source))
                .setItems(items) { _, which ->
                    when (which) {
                        0 -> pickImage.launch(arrayOf("image/*"))
                        1 -> {
                            if (ContextCompat.checkSelfPermission(this, android.Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                                takePhoto()
                            } else {
                                requestCameraPermission.launch(android.Manifest.permission.CAMERA)
                            }
                        }
                    }
                }
                .show()
        }
    }

    private fun takePhoto() {
        val file = File(externalCacheDir, "camera_${System.currentTimeMillis()}.jpg")
        photoOutputUri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", file)
        takePicture.launch(photoOutputUri)
    }

    override fun onResume() {
        super.onResume()
        reload()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        photoOutputUri?.let { outState.putParcelable("photo_output_uri", it) }
    }

    private fun reload() {
        val sets = ColorLibrary.load(this)
        (binding.rvSets.adapter as SetsAdapter).setSets(sets)
        binding.tvEmpty.visibility = if (sets.isEmpty()) View.VISIBLE else View.GONE
    }

    override fun onOptionsItemSelected(item: android.view.MenuItem): Boolean {
        if (item.itemId == android.R.id.home) { finish(); return true }
        return super.onOptionsItemSelected(item)
    }

    private class SetsAdapter(
        private val ctx: Context,
        sets: List<ColorSet>,
        private val onDelete: (Int) -> Unit
    ) : RecyclerView.Adapter<SetsAdapter.ViewHolder>() {
        private var sets = sets
        fun setSets(s: List<ColorSet>) { sets = s; notifyDataSetChanged() }
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val b = ItemColorSetBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            return ViewHolder(b)
        }
        override fun onBindViewHolder(holder: ViewHolder, pos: Int) {
            val set = sets[pos]
            holder.bind(set, pos)
        }
        override fun getItemCount(): Int = sets.size

        inner class ViewHolder(private val b: ItemColorSetBinding) : RecyclerView.ViewHolder(b.root) {
            fun bind(set: ColorSet, pos: Int) {
                b.tvSetName.text = set.name
                b.tvSetCount.text = "${set.colors.size} colores"
                b.ivSetStrip.setImageBitmap(makeStrip(set.colors))
                b.btnDeleteSet.setOnClickListener { onDelete(pos) }
            }
        }

        private fun makeStrip(colors: List<Int>): Bitmap {
            val w = 140; val h = 24
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            c.drawColor(Color.WHITE)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            val sw = w / maxOf(1, colors.size)
            for (i in colors.indices) {
                paint.color = colors[i]
                c.drawRect(i * sw.toFloat(), 0f, ((i + 1) * sw).toFloat(), h.toFloat(), paint)
            }
            return bmp
        }
    }
}
