package com.xnotes.platform

import com.xnotes.core.FakeRenderer
import com.xnotes.core.model.Rgba
import com.xnotes.core.model.Stroke
import com.xnotes.core.stroke.Sample
import com.xnotes.core.tools.Tool
import com.xnotes.core.tools.ToolConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ballpoint is plain opaque ink, so the PDF export must keep it on the vector ribbon path. */
class BallpointPdfTest {

    private fun stroke(color: Rgba = Rgba(20, 40, 200, 255)) = Stroke(
        Tool.BALLPOINT,
        ToolConfig(baseWidth = 3.0, pressureEnabled = true, pressureMinFactor = 0.5, rgba = color),
        mutableListOf(Sample(0.0, 0.0, 0.4), Sample(8.0, 2.0, 0.9), Sample(16.0, 0.0, 0.7)),
    )

    @Test
    fun ballpointStaysVectorInPdfExport() {
        assertFalse("round, opaque ink needs no raster", PdfItemRaster.needsRaster(stroke()))
    }

    @Test
    fun ballpointPaintsTheVectorCapsuleRibbon() {
        val r = FakeRenderer()
        stroke().paint(r)
        assertTrue("the PDF backend receives capsules/circles", r.polygonFills + r.circleFills > 0)
        assertTrue("no bitmap fallback is used", r.rasterDests.isEmpty() && r.exactRasterDests.isEmpty())
    }

    @Test
    fun theExportedColourIsTheStrokeColour() {
        val color = Rgba(9, 8, 7, 255)
        assertEquals(color, stroke(color).renderColor)
    }
}
