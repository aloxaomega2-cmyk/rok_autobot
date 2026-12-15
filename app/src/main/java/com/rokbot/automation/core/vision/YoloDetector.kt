package com.rokbot.automation.core.vision

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class YoloDetection(
    val classId: Int,
    val label: String,
    val confidence: Float,
    val bounds: RectF
)

class YoloDetector(modelFile: File) : AutoCloseable {
    companion object {
        const val INPUT_SIZE = 1280
        val CLASS_NAMES = listOf(
            "barb", "city-btn", "find-btn", "gem-z-out", "gem-zoom",
            "mstt_attacking", "mstt_farming", "mstt_iddle",
            "mstt_marching", "mstt_returning", "sbor"
        )
    }

    private val environment = OrtEnvironment.getEnvironment()
    private val session: OrtSession
    private val sessionOptions: OrtSession.SessionOptions
    private val inputName: String
    private val outputName: String

    init {
        require(modelFile.exists() && modelFile.length() > 0L) {
            "Файл модели не найден или пустой"
        }
        val options = OrtSession.SessionOptions()
        options.setIntraOpNumThreads(4)
        options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        try {
            session = environment.createSession(modelFile.absolutePath, options)
            sessionOptions = options
        } catch (e: Exception) {
            options.close()
            throw e
        }
        inputName = session.inputNames.first()
        outputName = session.outputNames.first()
    }

    @Synchronized
    fun detect(
        bitmap: Bitmap,
        confidenceThreshold: Float = 0.25f,
        iouThreshold: Float = 0.45f
    ): List<YoloDetection> {
        val scale = min(INPUT_SIZE.toFloat() / bitmap.width, INPUT_SIZE.toFloat() / bitmap.height)
        val resizedWidth = max(1, (bitmap.width * scale).roundToInt())
        val resizedHeight = max(1, (bitmap.height * scale).roundToInt())
        val padLeft = (INPUT_SIZE - resizedWidth) / 2
        val padTop = (INPUT_SIZE - resizedHeight) / 2

        val resized = Bitmap.createScaledBitmap(bitmap, resizedWidth, resizedHeight, true)
        val inputBitmap = Bitmap.createBitmap(INPUT_SIZE, INPUT_SIZE, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(inputBitmap)
            canvas.drawColor(Color.rgb(114, 114, 114))
            canvas.drawBitmap(resized, padLeft.toFloat(), padTop.toFloat(), null)
        } finally {
            if (resized !== bitmap) resized.recycle()
        }

        val pixels = IntArray(INPUT_SIZE * INPUT_SIZE)
        inputBitmap.getPixels(pixels, 0, INPUT_SIZE, 0, 0, INPUT_SIZE, INPUT_SIZE)
        inputBitmap.recycle()

        val inputBuffer = ByteBuffer
            .allocateDirect(1 * 3 * INPUT_SIZE * INPUT_SIZE * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()

        val planeSize = INPUT_SIZE * INPUT_SIZE
        for (i in pixels.indices) {
            val pixel = pixels[i]
            inputBuffer.put(i, ((pixel shr 16) and 0xFF) / 255f)
            inputBuffer.put(planeSize + i, ((pixel shr 8) and 0xFF) / 255f)
            inputBuffer.put(planeSize * 2 + i, (pixel and 0xFF) / 255f)
        }
        inputBuffer.position(0)

        val shape = longArrayOf(1, 3, INPUT_SIZE.toLong(), INPUT_SIZE.toLong())
        val tensor = OnnxTensor.createTensor(environment, inputBuffer, shape)
        try {
            session.run(mapOf(inputName to tensor)).use { result ->
                val output = result.get(outputName).orElseThrow() as OnnxTensor
                val outputShape = output.info.shape
                require(outputShape.size == 3) {
                    "Неподдерживаемая форма выхода модели: ${outputShape.contentToString()}"
                }

                val channelsFirst = outputShape[1] <= 256
                val featureCount = if (channelsFirst) outputShape[1].toInt() else outputShape[2].toInt()
                val candidateCount = if (channelsFirst) outputShape[2].toInt() else outputShape[1].toInt()
                require(featureCount >= 5 && candidateCount > 0) {
                    "Некорректный выход YOLO: ${outputShape.contentToString()}"
                }
                val classCount = featureCount - 4
                require(classCount == CLASS_NAMES.size) {
                    "Модель вернула $classCount классов, приложение ожидает ${CLASS_NAMES.size}"
                }
                val data = output.floatBuffer
                val detections = ArrayList<YoloDetection>()

                fun value(feature: Int, candidate: Int): Float {
                    val index = if (channelsFirst) {
                        feature * candidateCount + candidate
                    } else {
                        candidate * featureCount + feature
                    }
                    return data.get(index)
                }

                for (candidate in 0 until candidateCount) {
                    var bestClass = -1
                    var bestScore = 0f
                    for (classIndex in 0 until min(classCount, CLASS_NAMES.size)) {
                        val score = value(4 + classIndex, candidate)
                        if (score > bestScore) {
                            bestScore = score
                            bestClass = classIndex
                        }
                    }
                    if (bestClass < 0 || bestScore < confidenceThreshold) continue

                    val centerX = value(0, candidate)
                    val centerY = value(1, candidate)
                    val width = value(2, candidate)
                    val height = value(3, candidate)

                    val left = ((centerX - width / 2f - padLeft) / scale).coerceIn(0f, bitmap.width.toFloat())
                    val top = ((centerY - height / 2f - padTop) / scale).coerceIn(0f, bitmap.height.toFloat())
                    val right = ((centerX + width / 2f - padLeft) / scale).coerceIn(0f, bitmap.width.toFloat())
                    val bottom = ((centerY + height / 2f - padTop) / scale).coerceIn(0f, bitmap.height.toFloat())
                    if (right <= left || bottom <= top) continue

                    detections += YoloDetection(
                        classId = bestClass,
                        label = CLASS_NAMES[bestClass],
                        confidence = bestScore,
                        bounds = RectF(left, top, right, bottom)
                    )
                }
                return nonMaximumSuppression(detections, iouThreshold).take(200)
            }
        } finally {
            tensor.close()
        }
    }

    private fun nonMaximumSuppression(
        source: List<YoloDetection>,
        threshold: Float
    ): List<YoloDetection> {
        // Class-wise pre-cap prevents a dense false-positive frame from making
        // greedy NMS quadratic over all 33,600 candidates.
        val pendingByClass = source.groupBy { it.classId }.values.flatMap { group ->
            group.sortedByDescending { it.confidence }.take(500)
        }
        val pending = pendingByClass.sortedByDescending { it.confidence }.toMutableList()
        val kept = ArrayList<YoloDetection>()
        while (pending.isNotEmpty()) {
            val best = pending.removeAt(0)
            kept += best
            val iterator = pending.iterator()
            while (iterator.hasNext()) {
                val candidate = iterator.next()
                if (candidate.classId == best.classId &&
                    intersectionOverUnion(best.bounds, candidate.bounds) > threshold
                ) {
                    iterator.remove()
                }
            }
        }
        return kept.sortedByDescending { it.confidence }.take(200)
    }

    private fun intersectionOverUnion(a: RectF, b: RectF): Float {
        val left = max(a.left, b.left)
        val top = max(a.top, b.top)
        val right = min(a.right, b.right)
        val bottom = min(a.bottom, b.bottom)
        val intersection = max(0f, right - left) * max(0f, bottom - top)
        val union = a.width() * a.height() + b.width() * b.height() - intersection
        return if (union <= 0f) 0f else intersection / union
    }

    fun annotate(bitmap: Bitmap, detections: List<YoloDetection>): Bitmap {
        val output = bitmap.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(output)
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.GREEN
            style = Paint.Style.STROKE
            strokeWidth = max(3f, bitmap.width / 500f)
        }
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = max(24f, bitmap.width / 45f)
            style = Paint.Style.FILL
        }
        val background = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(210, 0, 0, 0)
            style = Paint.Style.FILL
        }
        detections.forEach { detection ->
            canvas.drawRect(detection.bounds, stroke)
            val caption = "${detection.label} ${"%.2f".format(java.util.Locale.US, detection.confidence)}"
            val labelTop = max(text.textSize, detection.bounds.top)
            val labelWidth = text.measureText(caption) + 16f
            canvas.drawRect(
                detection.bounds.left,
                labelTop - text.textSize - 10f,
                detection.bounds.left + labelWidth,
                labelTop + 5f,
                background
            )
            canvas.drawText(caption, detection.bounds.left + 8f, labelTop - 4f, text)
        }
        return output
    }

    override fun close() {
        session.close()
        sessionOptions.close()
    }
}


object YoloModelRegistry {
    @Volatile
    private var sharedDetector: YoloDetector? = null

    @Synchronized
    fun load(modelFile: File): YoloDetector {
        val replacement = YoloDetector(modelFile)
        sharedDetector?.close()
        sharedDetector = replacement
        return replacement
    }

    fun get(): YoloDetector? = sharedDetector
}
