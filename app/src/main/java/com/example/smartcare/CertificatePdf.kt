package com.example.smartcare

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.content.ContextCompat
import java.io.File
import java.io.OutputStream
import java.time.LocalDate
import java.time.temporal.ChronoUnit

internal object CertificatePdf {
    private val navy = Color.rgb(11, 42, 91)
    private val muted = Color.rgb(80, 96, 119)
    private const val CLINIC = "SmartCare Clinic"

    fun writeSample(context: Context, mc: SampleMedicalCertificate, output: OutputStream) =
        write(context, PageData(mc.reference, mc.patient, mc.doctor, mc.issue, mc.start, mc.end), output)

    fun previewSample(context: Context, mc: SampleMedicalCertificate): Bitmap =
        preview(context.cacheDir) { writeSample(context, mc, it) }

    private fun write(context: Context, data: PageData, output: OutputStream) {
        val document = PdfDocument()
        try {
            val page = document.startPage(PdfDocument.PageInfo.Builder(595, 842, 1).create())
            try {
                draw(context, page.canvas, data)
            } finally {
                document.finishPage(page)
            }
            document.writeTo(output)
        } finally {
            document.close()
        }
    }

    private fun preview(cache: File, write: (OutputStream) -> Unit): Bitmap {
        val file = File.createTempFile("smartcare-mc-", ".pdf", cache)
        try {
            file.outputStream().use(write)
            val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            val renderer = try {
                PdfRenderer(descriptor)
            } catch (error: Exception) {
                descriptor.close()
                throw error
            }
            return renderer.use { pdf ->
                pdf.openPage(0).use { page ->
                    Bitmap.createBitmap(page.width * 2, page.height * 2, Bitmap.Config.ARGB_8888).apply {
                        eraseColor(Color.WHITE)
                        page.render(this, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    }
                }
            }
        } finally {
            file.delete()
        }
    }

    private fun draw(context: Context, canvas: Canvas, mc: PageData) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        fun text(value: String, x: Float, y: Float, size: Float, bold: Boolean = false, color: Int = navy) {
            paint.color = color
            paint.textSize = size
            paint.typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            canvas.drawText(value, x, y, paint)
        }
        fun field(label: String, value: String, x: Float, y: Float, width: Int = 495) {
            text(label, x, y, 10f, true, muted)
            fittedText(canvas, value, x, y + 7f, width, 45, 15f)
        }

        paint.color = navy
        canvas.drawRoundRect(48f, 49f, 96f, 97f, 11f, 11f, paint)
        logo(context, canvas, 56, 57, 32, Color.WHITE)
        text(CLINIC, 109f, 79f, 25f, true)
        paint.strokeWidth = 1f
        canvas.drawLine(48f, 113f, 547f, 113f, paint)

        text("Medical Certificate", 48f, 157f, 29f, true)
        text("Reference  ${mc.reference}", 48f, 185f, 12f, color = muted)
        field("PATIENT FULL NAME", mc.patient, 48f, 230f)
        field("ATTENDING DOCTOR", mc.doctor, 48f, 302f)

        val format = SampleMedicalCertificate.dateFormat
        field("ISSUE DATE", mc.issue.format(format), 48f, 385f, 235)
        field("MEDICAL LEAVE DAYS", (ChronoUnit.DAYS.between(mc.start, mc.end) + 1).toString(), 307f, 385f, 235)
        field("LEAVE START DATE", mc.start.format(format), 48f, 449f, 235)
        field("LEAVE END DATE", mc.end.format(format), 307f, 449f, 235)
        field("EXPECTED RETURN TO WORK", mc.end.plusDays(1).format(format), 48f, 513f)

        paint.color = Color.rgb(210, 222, 237)
        canvas.drawLine(48f, 579f, 547f, 579f, paint)

        sampleSignature(canvas, paint)
        stamp(context, canvas, 457f, 673f)
        text("Fictional signature", 48f, 667f, 10f, color = muted)

        paint.color = navy
        canvas.drawLine(48f, 674f, 282f, 674f, paint)
        fittedText(canvas, mc.doctor, 48f, 682f, 234, 39, 13f)

        text("Fictional certificate for preview only.", 48f, 785f, 11f, color = muted)
        canvas.save()
        canvas.rotate(-29f, 297f, 420f)
        paint.color = Color.argb(49, 145, 31, 31)
        paint.textSize = 48f
        paint.typeface = Typeface.DEFAULT_BOLD
        paint.textAlign = Paint.Align.CENTER
        canvas.drawText("SAMPLE / NOT VALID", 297f, 435f, paint)
        canvas.restore()
    }

    private fun fittedText(
        canvas: Canvas,
        text: String,
        x: Float,
        y: Float,
        width: Int,
        height: Int,
        size: Float,
    ) {
        val value = text.lineSequence().joinToString(" ")
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = navy }
        var currentSize = size
        while (true) {
            paint.textSize = currentSize
            val layout = StaticLayout.Builder.obtain(value, 0, value.length, paint, width)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL).setIncludePad(false).build()
            if (layout.height <= height || currentSize <= 6f) {
                canvas.save()
                canvas.translate(x, y)
                canvas.clipRect(0, 0, width, height)
                layout.draw(canvas)
                canvas.restore()
                return
            }
            currentSize -= 1f
        }
    }

    private fun logo(context: Context, canvas: Canvas, left: Int, top: Int, size: Int, tint: Int) {
        val mark = requireNotNull(ContextCompat.getDrawable(context, R.drawable.ic_sc_pulse)).mutate()
        mark.setTint(tint)
        mark.setBounds(left, top, left + size, top + size)
        mark.draw(canvas)
    }

    private fun stamp(context: Context, canvas: Canvas, x: Float, y: Float) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = navy
            style = Paint.Style.STROKE
            strokeWidth = 1.6f
        }
        canvas.drawCircle(x, y, 51f, paint)
        canvas.drawCircle(x, y, 46f, paint)
        val arc = Path().apply {
            addArc(RectF(x - 36, y - 36, x + 36, y + 36), 191f, 158f)
        }
        paint.style = Paint.Style.FILL
        paint.typeface = Typeface.DEFAULT_BOLD
        paint.textSize = 8.5f
        val label = "SMARTCARE CLINIC"
        val arcLength = (Math.PI * 36 * 158 / 180).toFloat()
        canvas.drawTextOnPath(label, arc, (arcLength - paint.measureText(label)) / 2, 0f, paint)
        logo(context, canvas, (x - 16).toInt(), (y - 11).toInt(), 32, navy)
    }

    private fun sampleSignature(canvas: Canvas, paint: Paint) {
        val strokes = Path().apply {
            moveTo(56f, 649f)
            cubicTo(85f, 606f, 101f, 602f, 90f, 634f)
            cubicTo(75f, 668f, 125f, 612f, 120f, 644f)
            cubicTo(119f, 657f, 140f, 620f, 143f, 636f)
            cubicTo(146f, 652f, 166f, 623f, 194f, 634f)
            moveTo(67f, 651f)
            quadTo(130f, 656f, 187f, 644f)
        }
        paint.color = navy
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.7f
        canvas.drawPath(strokes, paint)
        paint.style = Paint.Style.FILL
    }

    private data class PageData(
        val reference: String, val patient: String, val doctor: String,
        val issue: LocalDate, val start: LocalDate, val end: LocalDate,
    )
}
