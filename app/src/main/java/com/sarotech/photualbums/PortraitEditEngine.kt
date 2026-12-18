package com.sarotech.photualbums

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.FloatBuffer
import java.util.Collections
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

class PortraitEditEngine(private val context: Context) {

    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()

    suspend fun renderEditedPhoto(
        source: Bitmap,
        state: EditState
    ): Bitmap = withContext(Dispatchers.Default) {
        val rotated = rotateBitmap(source, state.rotationDeg)
        val w = max(1, rotated.width)
        val h = max(1, rotated.height)

        val basicAdjusted = applyBasicAdjustments(rotated, state)

        if (!state.portraitEnabled || state.blurStrength <= 0.01f) {
            if (rotated !== source) try { rotated.recycle() } catch (_: Exception) {}
            return@withContext basicAdjusted
        }

        val mapSize = 384
        val maskGrid = runBestSegmentation(basicAdjusted, mapSize, state)
        val depthGrid = runBestDepth(basicAdjusted, mapSize, maskGrid, state)
        val focusWeightGrid = buildFocusMap(maskGrid, depthGrid, mapSize, state)

        val result = applyBokehPipeline(
            source = basicAdjusted,
            focusKeepGrid = focusWeightGrid,
            depthGrid = depthGrid,
            gridSize = mapSize,
            state = state,
            width = w,
            height = h
        )

        if (basicAdjusted !== rotated) try { basicAdjusted.recycle() } catch (_: Exception) {}
        if (rotated !== source) try { rotated.recycle() } catch (_: Exception) {}
        result
    }

    private fun runBestSegmentation(
        bitmap: Bitmap,
        size: Int,
        state: EditState
    ): FloatArray {
        val assetName = listOf("birefnet_lite_fp16.onnx", "modnet_fp16.onnx")
            .firstOrNull { assetExists(it) }

        val modelMask = if (assetName != null) {
            runOnnxSingleChannel(assetName, bitmap, size, applySigmoid = true)
        } else {
            null
        }

        val total = size * size
        val out = FloatArray(total)
        val fx = state.focusX.coerceIn(0.05f, 0.95f) * size
        val fy = state.focusY.coerceIn(0.05f, 0.95f) * size

        for (y in 0 until size) {
            for (x in 0 until size) {
                val idx = y * size + x
                val aiVal = if (modelMask != null && idx < modelMask.size) {
                    modelMask[idx].coerceIn(0f, 1f)
                } else {
                    null
                }

                if (aiVal != null && state.autoDetection) {
                    out[idx] = aiVal
                } else {
                    val dx = (x - fx) / max(1f, size * 0.28f)
                    val dy = (y - fy) / max(1f, size * 0.36f)
                    val dist = sqrt(dx * dx + dy * dy)
                    val fallbackOval = 1f - ((dist - 0.58f) / 0.42f).coerceIn(0f, 1f)
                    out[idx] = if (aiVal != null) {
                        max(aiVal * 0.8f, fallbackOval * 0.5f).coerceIn(0f, 1f)
                    } else {
                        fallbackOval
                    }
                }
            }
        }
        return out
    }

    private fun runBestDepth(
        bitmap: Bitmap,
        size: Int,
        maskGrid: FloatArray,
        state: EditState
    ): FloatArray {
        val assetName = listOf("da3_small_fp16.onnx", "depth_anything_v2_small_fp16.onnx")
            .firstOrNull { assetExists(it) }

        val rawDepth = if (assetName != null) {
            runOnnxSingleChannel(assetName, bitmap, size, applySigmoid = false)
        } else {
            null
        }

        val total = size * size
        val out = FloatArray(total)
        val fx = (state.focusX.coerceIn(0.05f, 0.95f) * size).toInt().coerceIn(0, size - 1)
        val fy = (state.focusY.coerceIn(0.05f, 0.95f) * size).toInt().coerceIn(0, size - 1)
        val focusIdx = fy * size + fx

        val minV = rawDepth?.minOrNull() ?: 0f
        val maxV = rawDepth?.maxOrNull() ?: 1f
        val span = (maxV - minV).takeIf { it > 1e-6f } ?: 1f
        val focusDepthVal = if (rawDepth != null && focusIdx < rawDepth.size) {
            ((rawDepth[focusIdx] - minV) / span).coerceIn(0f, 1f)
        } else {
            0.35f
        }

        val maxR = max(1f, sqrt((size * size * 0.5).toDouble()).toFloat())
        for (y in 0 until size) {
            for (x in 0 until size) {
                val idx = y * size + x
                val radial = (sqrt(((x - fx) * (x - fx) + (y - fy) * (y - fy)).toDouble()).toFloat() / maxR)
                    .coerceIn(0f, 1f)

                val d = if (rawDepth != null && idx < rawDepth.size) {
                    val normD = ((rawDepth[idx] - minV) / span).coerceIn(0f, 1f)
                    val delta = abs(normD - focusDepthVal)
                    (delta * 0.72f + radial * 0.28f).coerceIn(0f, 1f)
                } else {
                    radial
                }

                val bgBoost = 1f - (maskGrid[idx] * 0.7f)
                out[idx] = (d * bgBoost).coerceIn(0f, 1f)
            }
        }
        return out
    }

    private fun buildFocusMap(
        maskGrid: FloatArray,
        depthGrid: FloatArray,
        size: Int,
        state: EditState
    ): FloatArray {
        val total = size * size
        val out = FloatArray(total)
        val fx = state.focusX.coerceIn(0.02f, 0.98f) * size
        val fy = state.focusY.coerceIn(0.02f, 0.98f) * size
        val tapRadius = max(12f, size * (0.14f + state.bokehShapeSize * 0.12f))

        for (i in 0 until total) {
            val x = (i % size).toFloat()
            val y = (i / size).toFloat()
            val dTap = sqrt(((x - fx) * (x - fx) + (y - fy) * (y - fy)).toDouble()).toFloat()
            val tapKeep = (1f - (dTap / (tapRadius * 2.2f))).coerceIn(0f, 1f)
            val smoothTap = tapKeep * tapKeep * (3f - 2f * tapKeep)

            val segKeep = if (state.autoDetection) maskGrid[i] else 0f
            val depthKeep = (1f - depthGrid[i]).coerceIn(0f, 1f)

            val combined = if (state.autoDetection) {
                max(segKeep, smoothTap * 0.85f) * (0.55f + 0.45f * depthKeep)
            } else {
                max(smoothTap, depthKeep * 0.55f)
            }
            out[i] = combined.coerceIn(0f, 1f)
        }
        return out
    }

    private fun applyBokehPipeline(
        source: Bitmap,
        focusKeepGrid: FloatArray,
        depthGrid: FloatArray,
        gridSize: Int,
        state: EditState,
        width: Int,
        height: Int
    ): Bitmap {
        val blurAmt = state.blurStrength.coerceIn(0f, 1f)
        val bokehAmt = state.bokehStrength.coerceIn(0f, 1f)
        val shapeSize = state.bokehShapeSize.coerceIn(0.1f, 1f)

        val scale = (0.28f - blurAmt * 0.18f - shapeSize * 0.04f).coerceIn(0.05f, 0.28f)
        val sw = max(24, (width * scale).toInt())
        val sh = max(24, (height * scale).toInt())

        val pass1 = Bitmap.createScaledBitmap(source, sw, sh, true)
        val pass2 = Bitmap.createScaledBitmap(
            pass1,
            max(20, (sw * (1f - shapeSize * 0.4f)).toInt()),
            max(20, (sh * (1f - shapeSize * 0.4f)).toInt()),
            true
        )

        val bokehPass = applyBokehHighlights(
            small = pass2,
            bokehStrength = bokehAmt,
            shapeSize = shapeSize,
            shape = state.bokehShape
        )
        val fullBlur = Bitmap.createScaledBitmap(bokehPass, width, height, true)

        val blurAlphaGrid = FloatArray(gridSize * gridSize) { idx ->
            val bg = 1f - focusKeepGrid[idx]
            val d = depthGrid.getOrElse(idx) { 0.5f }
            (bg * blurAmt * (0.4f + 0.6f * d) * 1.25f).coerceIn(0f, 1f)
        }

        val blurMaskBitmap = gridToAlphaBitmap(blurAlphaGrid, gridSize, width, height)

        val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawBitmap(source, 0f, 0f, null)

        val maskedBlur = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val bCanvas = Canvas(maskedBlur)
        bCanvas.drawBitmap(fullBlur, 0f, 0f, null)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
        }
        bCanvas.drawBitmap(blurMaskBitmap, 0f, 0f, paint)
        canvas.drawBitmap(maskedBlur, 0f, 0f, null)

        if (pass1 !== source) try { pass1.recycle() } catch (_: Exception) {}
        if (pass2 !== source) try { pass2.recycle() } catch (_: Exception) {}
        try { bokehPass.recycle() } catch (_: Exception) {}
        try { fullBlur.recycle() } catch (_: Exception) {}
        try { blurMaskBitmap.recycle() } catch (_: Exception) {}
        try { maskedBlur.recycle() } catch (_: Exception) {}

        return out
    }

    private fun applyBokehHighlights(
        small: Bitmap,
        bokehStrength: Float,
        shapeSize: Float,
        shape: BokehShape
    ): Bitmap {
        val out = small.copy(Bitmap.Config.ARGB_8888, true)
        val w = out.width
        val h = out.height
        val pixels = IntArray(w * h)
        out.getPixels(pixels, 0, w, 0, 0, w, h)

        val shapeGain = when (shape) {
            BokehShape.SONNAR_CIRCLE -> 1.0f
            BokehShape.BIOTAR_SWIRL -> 1.3f
            BokehShape.HEXAGON_LENS -> 1.15f
        }
        val threshold = (0.76f - shapeSize * 0.16f).coerceIn(0.55f, 0.85f)

        for (i in pixels.indices) {
            val c = pixels[i]
            val r = Color.red(c) / 255f
            val g = Color.green(c) / 255f
            val b = Color.blue(c) / 255f
            val luma = 0.299f * r + 0.587f * g + 0.114f * b

            val boost = if (luma > threshold) {
                val t = ((luma - threshold) / max(0.05f, 1f - threshold)).coerceIn(0f, 1f)
                1f + (t * t * bokehStrength * (0.45f + shapeSize * 0.55f) * shapeGain)
            } else {
                1f
            }

            pixels[i] = Color.argb(
                255,
                min(255, (r * boost * 255f).toInt()),
                min(255, (g * boost * 255f).toInt()),
                min(255, (b * boost * 255f).toInt())
            )
        }
        out.setPixels(pixels, 0, w, 0, 0, w, h)
        return out
    }

    private fun applyBasicAdjustments(source: Bitmap, state: EditState): Bitmap {
        val w = max(1, source.width)
        val h = max(1, source.height)
        val out = source.copy(Bitmap.Config.ARGB_8888, true)
        val pixels = IntArray(w * h)
        out.getPixels(pixels, 0, w, 0, 0, w, h)

        val brightOffset = state.brightness * 120f
        val contrast = state.contrast
        val sat = state.saturation
        val warmR = state.warmth * 24f
        val warmB = -state.warmth * 22f

        for (i in pixels.indices) {
            val c = pixels[i]
            var r = ((Color.red(c) - 128f) * contrast + 128f + brightOffset + warmR)
            var g = ((Color.green(c) - 128f) * contrast + 128f + brightOffset)
            var b = ((Color.blue(c) - 128f) * contrast + 128f + brightOffset + warmB)

            val gray = 0.299f * r + 0.587f * g + 0.114f * b
            r = (gray + (r - gray) * sat).coerceIn(0f, 255f)
            g = (gray + (g - gray) * sat).coerceIn(0f, 255f)
            b = (gray + (b - gray) * sat).coerceIn(0f, 255f)

            pixels[i] = Color.argb(255, r.toInt(), g.toInt(), b.toInt())
        }
        out.setPixels(pixels, 0, w, 0, 0, w, h)
        return out
    }

    private fun gridToAlphaBitmap(
        values: FloatArray,
        gridSize: Int,
        width: Int,
        height: Int
    ): Bitmap {
        val g = max(1, gridSize)
        val arr = IntArray(g * g)
        for (i in arr.indices) {
            val v = values.getOrElse(i) { 0f }.coerceIn(0f, 1f)
            arr[i] = Color.argb((v * 255f).toInt(), 255, 255, 255)
        }
        val small = Bitmap.createBitmap(g, g, Bitmap.Config.ARGB_8888)
        small.setPixels(arr, 0, g, 0, 0, g, g)
        val full = Bitmap.createScaledBitmap(small, max(1, width), max(1, height), true)
        try { small.recycle() } catch (_: Exception) {}
        return full
    }

    private fun runOnnxSingleChannel(
        assetName: String,
        bitmap: Bitmap,
        size: Int,
        applySigmoid: Boolean
    ): FloatArray? {
        val bytes = try {
            context.assets.open(assetName).use { it.readBytes() }
        } catch (_: IOException) {
            return null
        }

        var session: OrtSession? = null
        var options: OrtSession.SessionOptions? = null
        var scaled: Bitmap? = null
        var tensor: OnnxTensor? = null
        return try {
            options = OrtSession.SessionOptions().apply { setIntraOpNumThreads(4) }
            session = env.createSession(bytes, options)
            scaled = Bitmap.createScaledBitmap(bitmap, size, size, true)
            val buffer = bitmapToFloatBuffer(scaled, size)
            tensor = OnnxTensor.createTensor(
                env, buffer, longArrayOf(1, 3, size.toLong(), size.toLong())
            )
            val inputName = session.inputNames.firstOrNull() ?: return null
            session.run(Collections.singletonMap(inputName, tensor)).use { outputs ->
                val outTensor = outputs.firstOrNull()?.value as? OnnxTensor ?: return null
                val fb = outTensor.floatBuffer
                val raw = FloatArray(fb.remaining())
                fb.get(raw)
                if (raw.isEmpty()) return null
                val targetLen = size * size
                FloatArray(targetLen) { idx ->
                    val v = raw[idx % raw.size]
                    if (applySigmoid) {
                        1f / (1f + exp(-v.coerceIn(-12f, 12f)))
                    } else {
                        v
                    }
                }
            }
        } catch (_: Exception) {
            null
        } finally {
            try { tensor?.close() } catch (_: Exception) {}
            try {
                if (scaled != null && scaled !== bitmap) scaled.recycle()
            } catch (_: Exception) {}
            try { session?.close() } catch (_: Exception) {}
            try { options?.close() } catch (_: Exception) {}
        }
    }

    private fun bitmapToFloatBuffer(bitmap: Bitmap, size: Int): FloatBuffer {
        val buffer = FloatBuffer.allocate(3 * size * size)
        val pixels = IntArray(size * size)
        bitmap.getPixels(pixels, 0, size, 0, 0, size, size)

        val mean = floatArrayOf(0.485f, 0.456f, 0.406f)
        val std = floatArrayOf(0.229f, 0.224f, 0.225f)
        val channelSize = size * size

        for (i in 0 until channelSize) {
            val p = pixels[i]
            buffer.put(i, ((Color.red(p) / 255.0f) - mean[0]) / std[0])
            buffer.put(channelSize + i, ((Color.green(p) / 255.0f) - mean[1]) / std[1])
            buffer.put(2 * channelSize + i, ((Color.blue(p) / 255.0f) - mean[2]) / std[2])
        }
        buffer.rewind()
        return buffer
    }

    private fun assetExists(name: String): Boolean {
        return try {
            context.assets.open(name).use { true }
        } catch (_: Exception) {
            false
        }
    }

    fun rotateBitmap(bitmap: Bitmap, degrees: Int): Bitmap {
        val deg = ((degrees % 360) + 360) % 360
        if (deg == 0) return bitmap
        val matrix = Matrix().apply { postRotate(deg.toFloat()) }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }

    suspend fun saveEditedToGallery(bitmap: Bitmap, baseName: String): Boolean = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val cleanName = baseName.substringBeforeLast(".") + "_PhotuEdit_${System.currentTimeMillis()}"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "$cleanName.jpg")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(
                    MediaStore.Images.Media.RELATIVE_PATH,
                    "${Environment.DIRECTORY_PICTURES}/Photu albums"
                )
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: return@withContext false

        return@withContext try {
            resolver.openOutputStream(uri)?.use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)
            } ?: run {
                resolver.delete(uri, null, null)
                return@withContext false
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            }
            true
        } catch (_: Exception) {
            resolver.delete(uri, null, null)
            false
        }
    }
}
