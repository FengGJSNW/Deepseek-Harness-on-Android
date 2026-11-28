package dev.deepseek.mobile

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GlassOuterRimTest {
    @Test
    fun menuRimOnlyPaintsOutsideTheGlassContour() {
        val bitmap = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
        val outline =
            ContinuousShape(20.dp).createOutline(Size(80f, 80f), LayoutDirection.Ltr, Density(1f))
                as Outline.Generic
        CanvasDrawScope().draw(
            Density(1f),
            LayoutDirection.Ltr,
            Canvas(bitmap.asImageBitmap()),
            Size(100f, 100f),
        ) {
            translate(10f, 10f) {
                drawGlassOuterRim(
                    outline,
                    outline.path,
                    glassMenuRim(Size(80f, 80f), 20f, false, 1f),
                    2f,
                )
            }
        }
        assertTrue(android.graphics.Color.alpha(bitmap.getPixel(9, 50)) > 0)
        assertEquals(0, android.graphics.Color.alpha(bitmap.getPixel(12, 50)))
        assertEquals(0, android.graphics.Color.alpha(bitmap.getPixel(50, 50)))
        assertEquals(0, android.graphics.Color.alpha(bitmap.getPixel(50, 12)))
        bitmap.recycle()
    }
}
