package com.example.docscanner

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.widget.Toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max

object PdfMaker {
    /** Long edge of the picture inside the PDF. 1754 px = A4 at 150 dpi. Lower = smaller file. */
    private const val PDF_EDGE_PX = 1754
    private const val PAGE_LONG_PT = 842f

    /** Returns true if the PDF was saved. */
    suspend fun export(
        context: Context,
        pages: List<Page>,
        fileName: String? = null
    ): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            Toast.makeText(context, "PDF export needs Android 10+", Toast.LENGTH_LONG).show()
            return false
        }
        val doc = PdfDocument()
        try {
            for ((i, pg) in pages.withIndex()) {
                val bmp = BitmapFactory.decodeByteArray(pg.jpeg, 0, pg.jpeg.size)
                val sc = PAGE_LONG_PT / max(bmp.width, bmp.height).toFloat()
                val small = withContext(Dispatchers.Default) { shrinkForPdf(bmp) }
                addPage(doc, i + 1, bmp.width, bmp.height, small, sc)
                small.recycle()
                bmp.recycle()
            }

            return write(context, doc, fileName) >= 0
        } catch (e: Exception) {
            Toast.makeText(context, "PDF failed: ${e.message}", Toast.LENGTH_LONG).show()
            return false
        } finally {
            doc.close()
        }
    }

    /** Safe ".pdf" file name; blank gives NPC_Scan_<date>. */
    fun cleanName(raw: String?): String {
        var n = (raw ?: "").trim().replace(Regex("[\\\\/:*?\"<>|\\n\\t]"), "_").trim('.', ' ')
        if (n.endsWith(".pdf", true)) n = n.dropLast(4).trim()
        if (n.isEmpty()) n = "NPC_Scan_" + SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(Date())
        return "$n.pdf"
    }

    /** Saves the PDF to Downloads/NPC Docs. Returns file size in bytes, or -1 on failure. */
    suspend fun write(context: Context, doc: PdfDocument, fileName: String?): Long {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, cleanName(fileName))
            put(MediaStore.Downloads.MIME_TYPE, "application/pdf")
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/NPC Docs")
        }
        val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        if (uri == null) {
            Toast.makeText(context, "Could not save PDF", Toast.LENGTH_LONG).show()
            return -1
        }
        return withContext(Dispatchers.IO) {
            context.contentResolver.openOutputStream(uri)?.use { doc.writeTo(it) }
            var size = 0L
            context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.SIZE), null, null, null)?.use {
                if (it.moveToFirst()) size = it.getLong(0)
            }
            size
        }
    }

    /** Shrink to PDF_EDGE_PX, snap near-white to pure white, drop low colour bits: much smaller PDF. */
    fun shrinkForPdf(src: Bitmap, edge: Int = PDF_EDGE_PX, mask: Int = 0xF8): Bitmap {
        val long = max(src.width, src.height)
        val k = if (long > edge) edge.toFloat() / long else 1f
        val w = (src.width * k).toInt().coerceAtLeast(1)
        val h = (src.height * k).toInt().coerceAtLeast(1)
        val img = if (k < 1f) Bitmap.createScaledBitmap(src, w, h, true)
        else src.copy(Bitmap.Config.ARGB_8888, true)
        val px = IntArray(w * h)
        img.getPixels(px, 0, w, 0, 0, w, h)
        for (i in px.indices) {
            val v = px[i]
            val r = (v shr 16) and 0xFF
            val g = (v shr 8) and 0xFF
            val b = v and 0xFF
            px[i] = if (r > 238 && g > 238 && b > 238) -1
            else (0xFF shl 24) or ((r and mask) shl 16) or ((g and mask) shl 8) or (b and mask)
        }
        img.setPixels(px, 0, w, 0, 0, w, h)
        return img
    }

    private fun addPage(
        doc: PdfDocument, number: Int, bw: Int, bh: Int, img: Bitmap,
        sc: Float
    ) {
        val wPt = (bw * sc).toInt().coerceAtLeast(1)
        val hPt = (bh * sc).toInt().coerceAtLeast(1)
        val page = doc.startPage(PdfDocument.PageInfo.Builder(wPt, hPt, number).create())
        val c = page.canvas
        c.drawBitmap(img, null, RectF(0f, 0f, wPt.toFloat(), hPt.toFloat()), Paint(Paint.FILTER_BITMAP_FLAG))

        doc.finishPage(page)
    }
}