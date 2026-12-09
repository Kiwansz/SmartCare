package com.example.smartcare

import android.graphics.Color
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MedicalCertificateInstrumentedTest {
    @Test
    fun sampleFormHasOneEditableField() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val context = ContextThemeWrapper(instrumentation.targetContext, R.style.Theme_SmartCare_Staff)
            val layout = LayoutInflater.from(context).inflate(R.layout.activity_medical_document, null)
            val form = layout.findViewById<View>(R.id.documentCertificateForm)
            assertEquals(1, editableFields(form))
        }
    }

    @Test
    fun samplePdfExportsAndRendersBrandAndStamp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val day = LocalDate.of(2026, 12, 31)
        val sample = SampleMedicalCertificate("SAMPLE-1", "Sample Patient", "Dr. Sample", day, day, 2)
        val output = ByteArrayOutputStream()
        CertificatePdf.writeSample(context, sample, output)
        assertTrue(output.toByteArray().decodeToString().startsWith("%PDF"))

        val preview = CertificatePdf.previewSample(context, sample)
        try {
            assertEquals(1190, preview.width)
            assertEquals(1684, preview.height)
            // The blue logo tile and the right edge of the proposed stamp border.
            assertTrue(Color.blue(preview.getPixel(101, 148)) > Color.red(preview.getPixel(101, 148)))
            assertTrue((1014..1017).any {
                val pixel = preview.getPixel(it, 1346)
                Color.blue(pixel) > Color.red(pixel) && Color.red(pixel) < 150
            })
        } finally {
            preview.recycle()
        }
    }

    private fun editableFields(view: View): Int = when (view) {
        is EditText -> 1
        is ViewGroup -> (0 until view.childCount).sumOf { editableFields(view.getChildAt(it)) }
        else -> 0
    }
}
