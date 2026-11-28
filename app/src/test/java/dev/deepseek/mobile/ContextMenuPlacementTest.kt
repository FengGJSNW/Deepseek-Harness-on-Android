package dev.deepseek.mobile

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.*
import org.junit.Test

class ContextMenuPlacementTest {
    @Test
    fun selectionAboveKeyboardDoesNotSubtractImeTwice() {
        val bottom = menuViewportBottom(560, 900, 340)
        assertEquals(560, bottom)
        val selection = Rect(35f, 450f, 110f, 478f)
        val position = editMenuPosition(selection, IntSize(180, 44), 400, 24, bottom, 16, 15)
        assertEquals(391, position.y)
        assertTrue(position.y + 44 < selection.top)
        assertEquals(
            position,
            editMenuPosition(
                selection,
                IntSize(180, 44),
                400,
                24,
                menuViewportBottom(900, 900, 340),
                16,
                15,
            ),
        )
    }

    @Test
    fun selectionPrefersAboveEvenInTheTopHalfAndFallsBelowOnlyWhenNecessary() {
        assertEquals(
            71,
            editMenuPosition(
                    Rect(50f, 130f, 100f, 150f),
                    IntSize(180, 44),
                    400,
                    24,
                    900,
                    16,
                    15,
                )
                .y,
        )
        assertEquals(
            65,
            editMenuPosition(
                    Rect(50f, 30f, 100f, 50f),
                    IntSize(180, 44),
                    400,
                    24,
                    900,
                    16,
                    15,
                )
                .y,
        )
    }

    @Test
    fun heldMenuUsesTouchPointAndFitsAtBothWindowEdges() {
        assertEquals(
            308,
            heldMenuPosition(
                    Offset(275f, 300f),
                    IntSize(210, 120),
                    400,
                    24,
                    800,
                    12,
                    8,
                )
                .y,
        )
        val bottom =
            heldMenuPosition(
                Offset(395f, 780f),
                IntSize(210, 120),
                400,
                24,
                800,
                12,
                8,
            )
        assertEquals(652, bottom.y)
        assertTrue(bottom.x + 210 <= 388)
        assertEquals(
            12,
            heldMenuPosition(
                    Offset(5f, 300f),
                    IntSize(210, 120),
                    400,
                    24,
                    800,
                    12,
                    8,
                )
                .x,
        )
    }
}
