package dev.deepseek.mobile

import android.app.Application
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WhaleBubbleGeometryTest {
    @Test
    fun mirroredCloudAndStrokeRemainInsideTheSurfaceAtDifferentDensities() {
        for (scale in listOf(1f, 2f, 3.5f)) {
            for (right in listOf(false, true)) {
                for (height in listOf(66f, 120f, 240f)) {
                    val size = Size(174f * scale, height * scale)
                    val outline =
                        whaleThoughtShape(right, 2f * scale)
                            .createOutline(size, LayoutDirection.Ltr, Density(scale))
                            as Outline.Generic
                    val bounds = outline.path.getBounds()
                    val halfStroke = .85f * scale
                    assertTrue(bounds.left >= halfStroke)
                    assertTrue(bounds.top >= halfStroke)
                    assertTrue(bounds.right <= size.width - halfStroke)
                    assertTrue(bounds.bottom <= size.height - halfStroke)
                }
            }
        }
    }
}
