package dev.deepseek.mobile

import android.os.Build
import android.view.View
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class LiveGlassWindowTest {
    @get:Rule val ui = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    @Test
    fun stationaryPopupTracksLowerLayerMovingInAndOutAfterOpening() {
        assumeTrue(Build.VERSION.SDK_INT >= 34)
        val move = mutableFloatStateOf(0f)
        val shown = mutableStateOf(true)
        val prior = ExperienceSettings.liquidGlassEnabled
        lateinit var lower: ChatBackdrop
        lateinit var popup: View
        try {
            ui.runOnUiThread {
                ExperienceSettings.liquidGlassEnabled = true
                ui.activity.setContent {
                    GlassWindowContent {
                        lower = LocalGlassWindows.current.single()
                        Box(Modifier.fillMaxSize().background(Color.White)) {
                            Box(Modifier.size(96.dp).graphicsLayer {
                                translationX = move.floatValue * size.width
                            }.background(Color.Blue))
                            if (shown.value) Popup(alignment = Alignment.TopStart) {
                                popup = LocalView.current
                                LiquidGlass(Modifier.size(96.dp), lower, tint = Color.Transparent)
                            }
                        }
                    }
                }
            }
            fun blueAtCenter(): Int {
                val bmp = TestSnapshots.copyPopup(ui, popup.rootView)
                val pixel = bmp.getPixel(bmp.width / 2, bmp.height / 2)
                bmp.recycle()
                return android.graphics.Color.blue(pixel) - android.graphics.Color.red(pixel)
            }
            for ((offset, expectedBlue) in listOf(0f to true, 2f to false, 0f to true)) {
                ui.runOnUiThread { move.floatValue = offset }
                ui.waitForIdle()
                ui.waitUntil(5000) { if (expectedBlue) blueAtCenter() > 70 else blueAtCenter() < 25 }
            }
            ui.runOnUiThread { shown.value = false }
            ui.waitForIdle()
            ui.runOnIdle { assertEquals(0, lower.windowReaders) }
        } finally {
            ui.runOnUiThread { ExperienceSettings.liquidGlassEnabled = prior }
        }
    }
}
