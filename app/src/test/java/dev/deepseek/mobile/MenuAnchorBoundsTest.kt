package dev.deepseek.mobile

import android.app.Application
import android.content.Context
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MenuAnchorBoundsTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    private class LocatedRoot(
        context: Context,
        private val screen: IntArray = intArrayOf(0, 0),
        private val window: IntArray = intArrayOf(0, 0),
    ) : View(context) {
        var locationReads = 0

        override fun getLocationOnScreen(outLocation: IntArray) {
            locationReads++
            screen.copyInto(outLocation)
        }

        override fun getLocationInWindow(outLocation: IntArray) {
            locationReads++
            window.copyInto(outLocation)
        }
    }

    @Test
    fun sameWindowKeepsLiveTransformedBoundsWithoutRootLocationQueries() {
        val moved = mutableStateOf(false)
        lateinit var coordinates: LayoutCoordinates
        val root = LocatedRoot(ui.activity)
        ui.setContent {
            Box(Modifier.fillMaxSize()) {
                Box(
                    Modifier.offset(24.dp, 36.dp).graphicsLayer {
                        translationX = if (moved.value) 60f else 0f
                        scaleX = if (moved.value) 1.5f else 1f
                        transformOrigin = TransformOrigin(0f, 0f)
                    },
                ) {
                    Box(Modifier.size(40.dp, 28.dp).onGloballyPositioned { coordinates = it })
                }
            }
        }
        var initial = androidx.compose.ui.geometry.Rect.Zero
        ui.runOnIdle {
            initial = menuAnchorBoundsInWindow(coordinates, root, root)
            assertEquals(coordinates.boundsInWindow(), initial)
            assertEquals(0, root.locationReads)
            moved.value = true
        }
        ui.runOnIdle {
            val current = menuAnchorBoundsInWindow(coordinates, root, root)
            assertEquals(coordinates.boundsInWindow(), current)
            assertEquals(initial.left + 60f, current.left, .01f)
            assertEquals(initial.width * 1.5f, current.width, .01f)
            assertEquals(0, root.locationReads)
        }
    }

    @Test
    fun differentWindowsKeepTheScreenToWindowCorrection() {
        lateinit var coordinates: LayoutCoordinates
        ui.setContent {
            Box(Modifier.fillMaxSize()) {
                Box(
                    Modifier.offset(24.dp, 36.dp).size(40.dp, 28.dp).onGloballyPositioned {
                        coordinates = it
                    },
                )
            }
        }
        val owner = LocatedRoot(ui.activity, intArrayOf(100, 300), intArrayOf(10, 20))
        val root = LocatedRoot(ui.activity, intArrayOf(20, 40), intArrayOf(5, 7))
        ui.runOnIdle {
            assertEquals(
                coordinates.boundsInWindow().translate(Offset(75f, 247f)),
                menuAnchorBoundsInWindow(coordinates, owner, root),
            )
            assertEquals(2, owner.locationReads)
            assertEquals(2, root.locationReads)
        }
    }
}
