package app.lanye.editor

import java.util.Locale

object Fixture {
    fun testPdf(): ByteArray {
        val objects = listOf(
            "<< /Type /Catalog /Pages 2 0 R >>",
            "<< /Type /Pages /Kids [3 0 R 4 0 R] /Count 2 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 300 500] /Resources << >> /Annots [5 0 R 6 0 R 7 0 R 8 0 R] >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 300 500] /Resources << >> >>",
            "<< /Type /Annot /Subtype /Link /Rect [10 360 100 400] /A << /S /URI /URI (https://example.org/) >> >>",
            "<< /Type /Annot /Subtype /Link /Rect [10 260 100 300] /Dest [4 0 R /Fit] >>",
            "<< /Type /Annot /Subtype /Link /Rect [10 160 100 200] /A << /S /GoTo /D [4 0 R /Fit] >> >>",
            "<< /Type /Annot /Subtype /Link /Rect [10 60 100 100] /Dest [4 0 R /XYZ 0 500 1] >>"
        )
        val doc = StringBuilder("%PDF-1.4\n")
        val offsets = objects.mapIndexed { i, body ->
            val offset = doc.length
            doc.append(i + 1).append(" 0 obj\n").append(body).append("\nendobj\n")
            offset
        }
        val xref = doc.length
        doc.append("xref\n0 9\n0000000000 65535 f \n")
        offsets.forEach { doc.append(String.format(Locale.ROOT, "%010d 00000 n \n", it)) }
        doc.append("trailer\n<< /Root 1 0 R /Size 9 >>\nstartxref\n$xref\n%%EOF\n")
        return doc.toString().toByteArray(Charsets.US_ASCII)
    }
}
