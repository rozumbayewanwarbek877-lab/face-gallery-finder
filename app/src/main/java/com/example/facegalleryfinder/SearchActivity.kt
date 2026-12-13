package com.example.facegalleryfinder

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.example.facegalleryfinder.databinding.ActivitySearchBinding
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

class SearchActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySearchBinding
    private var searchJob: Job? = null
    private var targetBitmap: Bitmap? = null

    private val detector by lazy {
        val options = FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
            .build()
        FaceDetection.getClient(options)
    }

    private val pickTargetImage =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
            if (uri != null) {
                val bmp = decodeBitmap(uri)
                if (bmp != null) {
                    targetBitmap = bmp
                    binding.ivTargetFace.setImageBitmap(bmp)
                    binding.tvResults.text = "Rasm tanlandi. 'Galereyadan qidirish' tugmasini bosing."
                }
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySearchBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnPickPhoto.setOnClickListener {
            pickTargetImage.launch("image/*")
        }

        binding.btnSearchGallery.setOnClickListener {
            val target = targetBitmap
            if (target == null) {
                Toast.makeText(this, "Avval yuz rasmini tanlang", Toast.LENGTH_SHORT).show()
            } else {
                searchInGallery(target)
            }
        }
    }

    private fun searchInGallery(targetBmp: Bitmap) {
        searchJob?.cancel()
        binding.tvResults.text = "Galereya tekshirilmoqda..."

        searchJob = CoroutineScope(Dispatchers.Main).launch {
            val targetSignature = withContext(Dispatchers.Default) {
                extractFaceSignature(targetBmp)
            }
            if (targetSignature == null) {
                binding.tvResults.text = "Tanlangan rasmda yuz topilmadi. Boshqa rasm tanlang."
                return@launch
            }

            val uris = withContext(Dispatchers.IO) { getGalleryImageUris() }
            val matches = mutableListOf<Pair<String, Int>>()

            for (item in uris.take(120)) {
                val bmp = withContext(Dispatchers.IO) { decodeBitmap(item.second, 640) } ?: continue
                val sig = withContext(Dispatchers.Default) { extractFaceSignature(bmp) } ?: continue
                val score = calculateSimilarityPercent(targetSignature, sig)
                matches.add(item.first to score)
            }

            matches.sortByDescending { it.second }
            if (matches.isEmpty()) {
                binding.tvResults.text = "Galereyada yuzli rasmlar topilmadi."
            } else {
                val sb = StringBuilder()
                matches.take(15).forEach { (name, pct) ->
                    sb.append("• $name — $pct%\n")
                }
                binding.tvResults.text = sb.toString()
            }
        }
    }

    private suspend fun extractFaceSignature(bitmap: Bitmap): FloatArray? {
        return try {
            val image = InputImage.fromBitmap(bitmap, 0)
            val faces = detector.process(image).await()
            val box: Rect = faces.maxByOrNull { it.boundingBox.width() * it.boundingBox.height() }?.boundingBox
                ?: return null

            val left = max(0, box.left)
            val top = max(0, box.top)
            val right = min(bitmap.width, box.right)
            val bottom = min(bitmap.height, box.bottom)
            if (right <= left || bottom <= top) return null

            val faceCrop = Bitmap.createBitmap(bitmap, left, top, right - left, bottom - top)
            val scaled = Bitmap.createScaledBitmap(faceCrop, 32, 32, true)
            val vec = FloatArray(32 * 32)
            var sum = 0f
            var idx = 0
            for (y in 0 until 32) {
                for (x in 0 until 32) {
                    val p = scaled.getPixel(x, y)
                    val r = (p shr 16) and 0xFF
                    val g = (p shr 8) and 0xFF
                    val b = p and 0xFF
                    val gray = 0.299f * r + 0.587f * g + 0.114f * b
                    vec[idx++] = gray
                    sum += gray
                }
            }
            val mean = sum / vec.size
            for (i in vec.indices) {
                vec[i] -= mean
            }
            vec
        } catch (_: Exception) {
            null
        }
    }

    private fun calculateSimilarityPercent(a: FloatArray, b: FloatArray): Int {
        var dot = 0.0
        var normA = 0.0
        var normB = 0.0
        for (i in a.indices) {
            dot += a[i] * b[i]
            normA += a[i] * a[i]
            normB += b[i] * b[i]
        }
        val denom = kotlin.math.sqrt(normA) * kotlin.math.sqrt(normB)
        if (denom == 0.0) return 0
        val cosine = (dot / denom).coerceIn(-1.0, 1.0)
        val mapped = ((cosine + 1.0) / 2.0) * 100.0
        return mapped.toInt().coerceIn(0, 100)
    }

    private fun getGalleryImageUris(): List<Pair<String, Uri>> {
        val result = mutableListOf<Pair<String, Uri>>()
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME
        )
        contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            projection,
            null,
            null,
            "${MediaStore.Images.Media.DATE_ADDED} DESC"
        )?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
            val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
            while (cursor.moveToNext()) {
                val id = cursor.getLong(idCol)
                val name = cursor.getString(nameCol) ?: "Rasm_$id.jpg"
                val uri = Uri.withAppendedPath(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id.toString())
                result.add(name to uri)
            }
        }
        return result
    }

    private fun decodeBitmap(uri: Uri, maxSide: Int = 1080): Bitmap? {
        return try {
            contentResolver.openInputStream(uri)?.use { stream ->
                val raw = BitmapFactory.decodeStream(stream) ?: return null
                val ratio = max(raw.width, raw.height).toFloat() / maxSide.toFloat()
                if (ratio > 1f) {
                    Bitmap.createScaledBitmap(
                        raw,
                        (raw.width / ratio).toInt().coerceAtLeast(1),
                        (raw.height / ratio).toInt().coerceAtLeast(1),
                        true
                    )
                } else {
                    raw
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        searchJob?.cancel()
        detector.close()
    }
}
