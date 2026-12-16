package com.rokbot.automation.core.vision

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.util.Log
import com.googlecode.tesseract.android.TessBaseAPI
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

data class MatchResult(
    val found: Boolean,
    val centerX: Float = 0f,
    val centerY: Float = 0f,
    val confidence: Double = 0.0
)

class VisionEngine(private val context: Context) {

    companion object {
        private const val TAG = "VisionEngine"
        private const val DEFAULT_THRESHOLD = 0.82
        private val TEMPLATE_TO_YOLO = mapOf(
            // Exact aliases for the supplied 11-class gem model.
            "btn_city_home" to "city-btn",
            "btn_map_search_go" to "find-btn",
            "gem_z_out" to "gem-z-out",
            "gem_zoom" to "gem-zoom",
            "btn_gather" to "sbor",
            "btn_map_world" to "world",
            "building_academy" to "teach home",
            "building_scout_camp" to "scout home",
            "btn_upgrade_go" to "go build",
            "btn_research_start" to "go teach",
            "btn_train_confirm" to "train",
            "btn_profile_settings" to "setteing",
            "btn_settings_characters" to "go next accaunt",
            "btn_confirm_yes" to "start",
            "btn_level_plus" to "lvl up"
        )
    }

    private val templateCache = HashMap<String, Mat>()
    private var tessApi: TessBaseAPI? = null
    private var yoloDetector: YoloDetector? = null
    private val yoloCacheLock = Any()
    private var lastYoloBitmap: Bitmap? = null
    private var lastYoloDetections: List<YoloDetection> = emptyList()
    private val tessLock = Any()

    init {
        initTesseract()
        initYolo()
    }

    private fun initYolo() {
        val modelFile = File(context.filesDir, "models/rok_detector.onnx")
        if (!modelFile.exists()) {
            Log.i(TAG, "YOLO model not imported yet")
            return
        }
        runCatching { YoloModelRegistry.get() ?: YoloModelRegistry.load(modelFile) }
            .onSuccess { yoloDetector = it; Log.i(TAG, "YOLO detector ready") }
            .onFailure { Log.e(TAG, "YOLO model load failed", it) }
    }

    fun isYoloReady(): Boolean = yoloDetector != null

    fun detectObjects(
        screenshot: Bitmap,
        confidenceThreshold: Float = 0.25f
    ): List<YoloDetection> = synchronized(yoloCacheLock) {
        if (lastYoloBitmap === screenshot) {
            return@synchronized lastYoloDetections.filter { it.confidence >= confidenceThreshold }
        }
        val found = runCatching {
            yoloDetector?.detect(screenshot, confidenceThreshold) ?: emptyList()
        }.onFailure { Log.e(TAG, "YOLO detection failed", it) }.getOrDefault(emptyList())
        lastYoloBitmap = screenshot
        lastYoloDetections = found
        found
    }

    fun findObject(
        screenshot: Bitmap,
        label: String,
        confidenceThreshold: Float = 0.25f
    ): MatchResult {
        val detection = detectObjects(screenshot, confidenceThreshold)
            .filter { it.label.equals(label, ignoreCase = true) }
            .maxByOrNull { it.confidence } ?: return MatchResult(false)
        return MatchResult(
            found = true,
            centerX = detection.bounds.centerX() / screenshot.width * 2400f,
            centerY = detection.bounds.centerY() / screenshot.height * 1080f,
            confidence = detection.confidence.toDouble()
        )
    }

    private fun initTesseract() {
        try {
            val tessDir = File(context.filesDir, "tesseract")
            val dataDir = File(tessDir, "tessdata")
            if (!dataDir.exists()) dataDir.mkdirs()

            listOf("rus.traineddata", "eng.traineddata").forEach { fileName ->
                val outFile = File(dataDir, fileName)
                if (!outFile.exists()) {
                    context.assets.open("tessdata/$fileName").use { input ->
                        FileOutputStream(outFile).use { output -> input.copyTo(output) }
                    }
                }
            }

            tessApi = TessBaseAPI().apply {
                init(tessDir.absolutePath, "rus+eng")
                pageSegMode = TessBaseAPI.PageSegMode.PSM_SINGLE_BLOCK
            }
        } catch (e: Exception) {
            Log.e(TAG, "Tesseract init error", e)
        }
    }

    fun findTemplate(
        screenshot: Bitmap,
        templateKey: String,
        threshold: Double = DEFAULT_THRESHOLD,
        roiBase2400: Rect? = null
    ): MatchResult {
        val yoloLabel = TEMPLATE_TO_YOLO[templateKey]
        if (yoloLabel != null && yoloDetector != null) {
            val neuralMatch = findObject(screenshot, yoloLabel, 0.25f)
            if (neuralMatch.found) return neuralMatch
        }
        val templateMat = loadTemplateMat(templateKey) ?: return MatchResult(false)
        val fullMat = Mat()
        var workingMat: Mat? = null
        val resultMat = Mat()

        return try {
            Utils.bitmapToMat(screenshot, fullMat)
            Imgproc.cvtColor(fullMat, fullMat, Imgproc.COLOR_RGBA2BGR)

            var offsetX = 0
            var offsetY = 0
            workingMat = if (roiBase2400 != null) {
                val scaled = scaleRoi(roiBase2400, screenshot.width, screenshot.height)
                offsetX = scaled.left
                offsetY = scaled.top
                Mat(fullMat, org.opencv.core.Rect(scaled.left, scaled.top, scaled.width(), scaled.height()))
            } else {
                fullMat
            }

            if (workingMat.cols() < templateMat.cols() || workingMat.rows() < templateMat.rows()) {
                return MatchResult(false)
            }

            Imgproc.matchTemplate(workingMat, templateMat, resultMat, Imgproc.TM_CCOEFF_NORMED)
            val mmr = Core.minMaxLoc(resultMat)
            if (mmr.maxVal >= threshold) {
                val cx = offsetX + mmr.maxLoc.x + templateMat.cols() / 2.0
                val cy = offsetY + mmr.maxLoc.y + templateMat.rows() / 2.0
                val normX = (cx / screenshot.width * 2400.0).toFloat()
                val normY = (cy / screenshot.height * 1080.0).toFloat()
                MatchResult(true, normX, normY, mmr.maxVal)
            } else {
                MatchResult(false, confidence = mmr.maxVal)
            }
        } catch (e: Exception) {
            Log.e(TAG, "findTemplate error for $templateKey", e)
            MatchResult(false)
        } finally {
            if (workingMat !== fullMat) workingMat?.release()
            fullMat.release()
            resultMat.release()
        }
    }

    /**
     * Locate a visible UI label and return its center in the app's normalized
     * 2400x1080 coordinate space. Uses Tesseract hOCR word boxes rather than
     * a YOLO class, so rare labels such as "Сбор" do not depend on detector recall.
     */
    fun findTextMatch(
        screenshot: Bitmap,
        expectedText: String,
        roiBase2400: Rect? = null,
        minWordConfidence: Int = 45
    ): MatchResult {
        val api = tessApi ?: return MatchResult(false)
        val expected = normalizeOcrText(expectedText)
        if (expected.isBlank()) return MatchResult(false)

        val roi = roiBase2400?.let { scaleRoi(it, screenshot.width, screenshot.height) }
        if (roi != null && (roi.width() <= 4 || roi.height() <= 4)) {
            return MatchResult(false)
        }

        val input = if (roi == null) {
            screenshot
        } else {
            Bitmap.createBitmap(screenshot, roi.left, roi.top, roi.width(), roi.height())
        }
        val offsetX = roi?.left ?: 0
        val offsetY = roi?.top ?: 0

        return try {
            val hocr = synchronized(tessLock) {
                api.setVariable("tessedit_char_whitelist", "")
                api.setImage(input)
                api.getHOCRText(0).orEmpty()
            }

            val words = Regex("""(?is)<span\b(?=[^>]*\bocrx_word\b)([^>]*)>(.*?)</span>""")
                .findAll(hocr)
                .mapNotNull { match ->
                    val attributes = match.groupValues[1]
                    if (!attributes.contains("ocrx_word", ignoreCase = true)) return@mapNotNull null
                    val bbox = Regex("""bbox\s+(-?\d+)\s+(-?\d+)\s+(-?\d+)\s+(-?\d+)""")
                        .find(attributes) ?: return@mapNotNull null
                    val text = match.groupValues[2]
                        .replace(Regex("<[^>]+>"), "")
                        .replace("&amp;", "&")
                        .replace("&lt;", "<")
                        .replace("&gt;", ">")
                        .trim()
                    val confidence = Regex("""x_wconf\s+(\d+)""")
                        .find(attributes)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                    val normalized = normalizeOcrText(text)
                    if (normalized.isBlank() || confidence < minWordConfidence) return@mapNotNull null

                    OcrWordBox(
                        text = normalized,
                        left = bbox.groupValues[1].toInt(),
                        top = bbox.groupValues[2].toInt(),
                        right = bbox.groupValues[3].toInt(),
                        bottom = bbox.groupValues[4].toInt(),
                        confidence = confidence
                    )
                }
                .toList()

            if (words.isEmpty()) return MatchResult(false)

            val expectedWordCount = expectedText.trim().split(Regex("\\s+")).size.coerceAtLeast(1)
            val candidates = ArrayList<MatchResult>()
            for (start in 0..(words.size - expectedWordCount).coerceAtLeast(-1)) {
                if (start + expectedWordCount > words.size) continue
                val group = words.subList(start, start + expectedWordCount)
                val combined = group.joinToString("") { it.text }
                if (combined != expected) continue

                val left = offsetX + group.minOf { it.left }
                val top = offsetY + group.minOf { it.top }
                val right = offsetX + group.maxOf { it.right }
                val bottom = offsetY + group.maxOf { it.bottom }
                val averageConfidence = group.map { it.confidence }.average() / 100.0

                candidates += MatchResult(
                    found = true,
                    centerX = ((left + right) / 2f) / screenshot.width * 2400f,
                    centerY = ((top + bottom) / 2f) / screenshot.height * 1080f,
                    confidence = averageConfidence
                )
            }
            candidates.maxByOrNull { it.confidence } ?: MatchResult(false)
        } catch (e: Exception) {
            Log.e(TAG, "OCR text-location error for '$expectedText'", e)
            MatchResult(false)
        } finally {
            if (input !== screenshot) input.recycle()
        }
    }

    private data class OcrWordBox(
        val text: String,
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int,
        val confidence: Int
    )

    private fun normalizeOcrText(value: String): String =
        value.lowercase(Locale.ROOT).replace(Regex("[^\\p{L}\\p{N}]"), "")

    fun readTextInRoi(
        screenshot: Bitmap,
        roiBase2400: Rect,
        digitsOnly: Boolean = false
    ): String {
        val api = tessApi ?: return ""
        val scaled = scaleRoi(roiBase2400, screenshot.width, screenshot.height)
        if (scaled.width() <= 4 || scaled.height() <= 4) return ""

        val srcMat = Mat()
        val roiMat = Mat()
        val grayMat = Mat()
        val resizedMat = Mat()
        var processedBmp: Bitmap? = null

        return try {
            Utils.bitmapToMat(screenshot, srcMat)
            val cvRect = org.opencv.core.Rect(scaled.left, scaled.top, scaled.width(), scaled.height())
            Mat(srcMat, cvRect).copyTo(roiMat)

            Imgproc.cvtColor(roiMat, grayMat, Imgproc.COLOR_RGBA2GRAY)
            Imgproc.resize(grayMat, resizedMat, Size(), 2.0, 2.0, Imgproc.INTER_CUBIC)
            Imgproc.threshold(resizedMat, resizedMat, 0.0, 255.0, Imgproc.THRESH_BINARY or Imgproc.THRESH_OTSU)

            processedBmp = Bitmap.createBitmap(resizedMat.cols(), resizedMat.rows(), Bitmap.Config.ARGB_8888)
            Utils.matToBitmap(resizedMat, processedBmp)

            synchronized(tessLock) {
                api.setVariable(
                    "tessedit_char_whitelist",
                    if (digitsOnly) "0123456789:/" else ""
                )
                api.setImage(processedBmp)
                api.getUTF8Text()?.trim() ?: ""
            }
        } catch (e: Exception) {
            Log.e(TAG, "OCR error", e)
            ""
        } finally {
            srcMat.release()
            roiMat.release()
            grayMat.release()
            resizedMat.release()
            processedBmp?.recycle()
        }
    }

    fun hasText(screenshot: Bitmap, roiBase2400: Rect, expectedSubstring: String): Boolean {
        val text = readTextInRoi(screenshot, roiBase2400, digitsOnly = false)
        return text.contains(expectedSubstring, ignoreCase = true)
    }

    private fun loadTemplateMat(key: String): Mat? {
        templateCache[key]?.let { return it }
        return try {
            context.assets.open("templates/$key.png").use { stream ->
                val bmp = BitmapFactory.decodeStream(stream) ?: return null
                val mat = Mat()
                Utils.bitmapToMat(bmp, mat)
                Imgproc.cvtColor(mat, mat, Imgproc.COLOR_RGBA2BGR)
                bmp.recycle()
                templateCache[key] = mat
                mat
            }
        } catch (e: Exception) {
            Log.w(TAG, "Template not found: templates/$key.png")
            null
        }
    }

    private fun scaleRoi(roi: Rect, actualW: Int, actualH: Int): Rect {
        val sx = actualW / 2400f
        val sy = actualH / 1080f
        val l = (roi.left * sx).toInt().coerceIn(0, actualW - 1)
        val t = (roi.top * sy).toInt().coerceIn(0, actualH - 1)
        val r = (roi.right * sx).toInt().coerceIn(l + 1, actualW)
        val b = (roi.bottom * sy).toInt().coerceIn(t + 1, actualH)
        return Rect(l, t, r, b)
    }

    fun release() {
        templateCache.values.forEach { it.release() }
        templateCache.clear()
        synchronized(yoloCacheLock) {
            lastYoloBitmap = null
            lastYoloDetections = emptyList()
        }
        yoloDetector = null
        synchronized(tessLock) {
            tessApi?.recycle()
            tessApi = null
        }
    }
}
