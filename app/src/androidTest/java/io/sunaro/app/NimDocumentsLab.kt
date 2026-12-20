// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import androidx.core.content.FileProvider
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.core.graphics.createBitmap
import io.sunaro.app.core.letters.ReportFormat
import io.sunaro.app.core.letters.VisualMaterial
import java.io.File

internal fun verifyNimDocuments(context: Context) {
    if (Build.VERSION.SDK_INT >= 35) verifyMixedPdf(context)
    val file = File.createTempFile("nim-fixture", ".pdf", context.cacheDir)
    try {
        val text = (1..82).joinToString("\n") { "Row $it 示例资料" }
        for (chart in listOf(false, true)) {
            val bytes = if (chart) ReportFormat.CHART.encode("$text\nA\t12\nB\t36")
                else ReportFormat.PDF.encode(text)
            file.writeBytes(bytes)
            check(file.readBytes().contentEquals(bytes))
            val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            PdfRenderer(descriptor).use { pdf ->
                check(pdf.pageCount == if (chart) 4 else 3)
                val bitmap = createBitmap(595, 842, Bitmap.Config.ARGB_8888)
                try {
                    repeat(pdf.pageCount) { i ->
                        pdf.openPage(i).use { page ->
                            bitmap.eraseColor(Color.WHITE)
                            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            check((30..140).any { y -> (40..560).any { x -> bitmap.getPixel(x, y) != Color.WHITE } })
                            if (Build.VERSION.SDK_INT >= 35 && i < 3) {
                                val extracted = page.textContents.joinToString("") { it.text }.filterNot(Char::isWhitespace)
                                check(extracted.isNotEmpty())
                                check(extracted.contains("Row"))
                                val readable = VisualMaterial.readingText(extracted)
                                for (n in (i * 40 + 1)..minOf(82, (i + 1) * 40)) {
                                    check("Row${n}示例资料" in readable)
                                }
                            }
                        }
                    }
                } finally { bitmap.recycle() }
            }
        }
    } finally { file.delete() }
}

private fun verifyMixedPdf(context: Context) {
    val folder = File(context.cacheDir, "exports").apply { mkdirs() }
    val file = File.createTempFile("mixed", ".pdf", folder)
    try {
        val pdf = PdfDocument()
        try {
            val paint = Paint().apply { textSize = 22f }
            for (i in 1..3) {
                val page = pdf.startPage(PdfDocument.PageInfo.Builder(320, 200, i).create())
                if (i == 2) page.canvas.drawRect(10f, 10f, 60f, 60f, paint)
                else page.canvas.drawText("Row$i", 20f, 60f, paint)
                pdf.finishPage(page)
            }
            file.outputStream().use(pdf::writeTo)
        } finally { pdf.close() }
        val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
        val doc = VisualMaterial.pdfDocument(context.contentResolver, uri, "")
        check(doc.missingTextPages == listOf(2))
        val text = checkNotNull(doc.confirm("", 0, 0, 0))
        check("[PDF 1]" in text && "[PDF 3]" in text && "[PDF 2]" !in text)
    } finally { file.delete() }
}
