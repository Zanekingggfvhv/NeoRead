package app.neoread.android

import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.Log
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.max
import kotlin.math.min

/**
 * On-device OCR for scanned PDF pages. PdfRenderer and ML Kit run on the
 * caller's background thread; bitmaps and pages are released before return.
 */
object AndroidOCREngine {
    private const val TAG = "AndroidOCR"
    private const val TARGET_WIDTH = 1600
    private const val MAX_SIDE = 2048
    private val recognizerRef = AtomicReference<TextRecognizer?>()

    fun recognizePage(pdf: File, pageNumber: Int): JSONObject {
        val descriptor = ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY)
        val renderer = PdfRenderer(descriptor)
        try {
            if (pageNumber < 1 || pageNumber > renderer.pageCount) {
                throw IllegalArgumentException("page out of range")
            }
            val page = renderer.openPage(pageNumber - 1)
            var bitmap: Bitmap? = null
            try {
                val scale = renderScale(page.width, page.height)
                val width = max(1, (page.width * scale).toInt())
                val height = max(1, (page.height * scale).toInt())
                bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(android.graphics.Color.WHITE)
                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                val text = recognize(bitmap)
                return pageJSON(pageNumber, page.width, page.height, width, height, text)
            } finally {
                bitmap?.recycle()
                page.close()
            }
        } finally {
            renderer.close()
            descriptor.close()
        }
    }

    fun close() {
        recognizerRef.getAndSet(null)?.close()
    }

    private fun recognizer(): TextRecognizer {
        recognizerRef.get()?.let { return it }
        synchronized(this) {
            recognizerRef.get()?.let { return it }
            val created = TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
            recognizerRef.set(created)
            return created
        }
    }

    private fun recognize(bitmap: Bitmap): Text {
        val latch = CountDownLatch(1)
        val result = AtomicReference<Text?>()
        val error = AtomicReference<Exception?>()
        recognizer()
            .process(InputImage.fromBitmap(bitmap, 0))
            .addOnSuccessListener { value ->
                result.set(value)
                latch.countDown()
            }
            .addOnFailureListener { failure ->
                error.set(failure)
                latch.countDown()
            }
        if (!latch.await(90, TimeUnit.SECONDS)) {
            throw IllegalStateException("ocr timeout")
        }
        error.get()?.let { throw it }
        return result.get() ?: throw IllegalStateException("ocr returned no result")
    }

    private fun renderScale(pageWidth: Int, pageHeight: Int): Float {
        val longest = max(pageWidth, pageHeight).coerceAtLeast(1)
        val byWidth = TARGET_WIDTH.toFloat() / pageWidth.coerceAtLeast(1)
        val bySide = MAX_SIDE.toFloat() / longest
        return min(2.5f, min(byWidth, bySide)).coerceAtLeast(1f)
    }

    private fun pageJSON(
        pageNumber: Int,
        pageWidth: Int,
        pageHeight: Int,
        bitmapWidth: Int,
        bitmapHeight: Int,
        text: Text,
    ): JSONObject {
        val blocks = JSONArray()
        for (block in text.textBlocks) {
            val lines = JSONArray()
            for (line in block.lines) {
                val box = line.boundingBox ?: continue
                val value = line.text.trim()
                if (value.isEmpty()) continue
                lines.put(
                    JSONObject()
                        .put("text", value)
                        .put("bounds", boundsJSON(box.left, box.top, box.width(), box.height(), bitmapWidth, bitmapHeight)),
                )
            }
            val blockText = block.text.trim()
            if (blockText.isEmpty() && lines.length() == 0) continue
            val box = block.boundingBox
            val bounds = if (box != null) {
                boundsJSON(box.left, box.top, box.width(), box.height(), bitmapWidth, bitmapHeight)
            } else {
                JSONObject().put("x", 0.08).put("y", 0.08).put("width", 0.84).put("height", 0.84)
            }
            blocks.put(
                JSONObject()
                    .put("text", blockText)
                    .put("bounds", bounds)
                    .put("lines", lines),
            )
        }
        Log.i(TAG, "page=$pageNumber blocks=${blocks.length()}")
        return JSONObject()
            .put("page", pageNumber)
            .put("width", pageWidth)
            .put("height", pageHeight)
            .put("blocks", blocks)
    }

    private fun boundsJSON(
        left: Int,
        top: Int,
        width: Int,
        height: Int,
        bitmapWidth: Int,
        bitmapHeight: Int,
    ): JSONObject {
        val w = bitmapWidth.coerceAtLeast(1).toDouble()
        val h = bitmapHeight.coerceAtLeast(1).toDouble()
        return JSONObject()
            .put("x", (left / w).coerceIn(0.0, 1.0))
            .put("y", (top / h).coerceIn(0.0, 1.0))
            .put("width", (width / w).coerceIn(0.0, 1.0))
            .put("height", (height / h).coerceIn(0.0, 1.0))
    }
}
