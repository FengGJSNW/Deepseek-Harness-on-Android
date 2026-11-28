/* Adapted from HyperCeiler, commit 79ddb292acc29007705d0e08bb047443c49ca66f.
 * Copyright HyperCeiler contributors. SPDX-License-Identifier: AGPL-3.0-only
 * See assets/licenses/HyperCeiler-AGPL-3.0.txt and docs/LIQUID-GLASS-090.md.
 */
package dev.deepseek.mobile

import kotlin.math.PI
import kotlin.math.floor

/**
 * BgEffectController's 120-second ping-pong and BgEffectPainter's palette/speed sequence. Folme
 * spring(damping,response) is evaluated analytically, preserving its seconds-based response.
 */
internal class HyperCeilerClock(val data: HyperCeilerPalette.BgEffectData) {
    var animationTime = 0f
        private set

    var direction = 1f
        private set

    var cycle = 0
        private set

    val colors = data.gradientColors2.clone()
    private var pingPongTime = 0f
    private var elapsed = 0f
    private var halfCycle = 0f
    private var changedAt = -100f
    private var speedAt = 0f
    private var speed = data.gradientSpeedRest
    private var speedSpring: PrismSpring? = null
    private var settling = true
    private var startColors = data.gradientColors2
    private var endColors = data.gradientColors2
    private val colorSpring = spring(1.3f, 0f, 1f, 0f)

    private fun spring(response: Float, from: Float, to: Float, velocity: Float) =
        PrismSpring(((2 * PI / response) * (2 * PI / response)).toFloat(), .9f, from, to, velocity)

    fun advance(delta: Float) {
        if (!delta.isFinite() || delta <= 0f) return
        elapsed += delta
        pingPongTime += delta * direction
        if (direction > 0f && pingPongTime >= 120f) direction = -1f
        else if (direction < 0f && pingPongTime <= 0f) direction = 1f
        speed = speedSpring?.value(elapsed - speedAt) ?: data.gradientSpeedRest
        if (!settling && elapsed - changedAt >= .3f) {
            val velocity = speedSpring?.velocity(elapsed - speedAt) ?: 0f
            speedSpring = spring(.6f, speed, data.gradientSpeedRest, velocity)
            speedAt = elapsed
            settling = true
        }
        animationTime += delta * direction * speed
        val period = animationTime / data.colorInterpPeriod
        val nextHalf = floor((period - floor(period)) * 2)
        if (kotlin.math.abs(halfCycle - nextHalf) > .5f) {
            val sequence =
                arrayOf(
                    data.gradientColors2,
                    data.gradientColors1,
                    data.gradientColors2,
                    data.gradientColors3,
                )
            startColors = sequence[cycle % 4]
            endColors = sequence[(cycle + 1) % 4]
            cycle++
            changedAt = elapsed
            val velocity = speedSpring?.velocity(elapsed - speedAt) ?: 0f
            speedSpring = spring(1.3f, speed, data.gradientSpeedChange, velocity)
            speedAt = elapsed
            settling = false
        }
        halfCycle = nextHalf
        val fraction = colorSpring.value(elapsed - changedAt)
        for (i in colors.indices) colors[i] =
            startColors[i] + (endColors[i] - startColors[i]) * fraction
    }
}

internal fun settingsHeaderOpacity(scroll: Float, height: Float): Float =
    (scroll.coerceAtLeast(0f) / height.coerceAtLeast(1f)).coerceIn(0f, 1f)
