package dev.deepseek.mobile

import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Test

class ContinuousShapeTest {
    @Test
    fun equivalentInstancesKeepThemeAndModifierKeysEqual() {
        val first = ContinuousShape(14.dp)
        val second = ContinuousShape(14.dp, 14.dp, 14.dp, 14.dp)

        assertNotSame(first, second)
        assertEquals(first, second)
        assertEquals(first.hashCode(), second.hashCode())
        assertEquals(first, first.copy())
        assertEquals(1, setOf(first, second, first.copy()).size)
        assertEquals(Shapes(small = first), Shapes(small = second))
        assertEquals(
            Modifier.background(Color.Blue, first),
            Modifier.background(Color.Blue, second),
        )
    }

    @Test
    fun everyCornerAndTheCurveTypeRemainPartOfTheKey() {
        val shape = ContinuousShape(4.dp, 8.dp, 12.dp, 16.dp)

        assertNotEquals(shape, shape.copy(topStart = CornerSize(5.dp)))
        assertNotEquals(shape, shape.copy(topEnd = CornerSize(9.dp)))
        assertNotEquals(shape, shape.copy(bottomEnd = CornerSize(13.dp)))
        assertNotEquals(shape, shape.copy(bottomStart = CornerSize(17.dp)))
        assertNotEquals(shape, RoundedCornerShape(4.dp, 8.dp, 12.dp, 16.dp))
        assertNotEquals(shape, null)
    }

    @Test
    fun cornerUnitsDoNotCollapseAtOneDensityOrSize() {
        val shape =
            ContinuousShape(CornerSize(12.dp), CornerSize(10f), CornerSize(25), CornerSize(4.dp))
        val equal =
            ContinuousShape(CornerSize(12.dp), CornerSize(10f), CornerSize(25), CornerSize(4.dp))

        assertEquals(shape, equal)
        assertEquals(shape.hashCode(), equal.hashCode())
        assertNotEquals(shape, shape.copy(topStart = CornerSize(12f)))
        assertNotEquals(shape, shape.copy(topStart = CornerSize(12)))
    }
}
