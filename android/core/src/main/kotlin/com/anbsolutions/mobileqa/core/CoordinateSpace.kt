package com.anbsolutions.mobileqa.core

import kotlin.math.roundToInt

/** A point in real screen pixels. */
data class ScreenPoint(val x: Int, val y: Int)

/**
 * The coordinates agents see: the screen with the status bar and navigation bar cut off, scaled down
 * to at most [maxWidth] pixels wide. Screenshots, element bounds and tap coordinates all use this
 * space, so an agent can tap a point it saw in a screenshot.
 *
 * Because the bars are cut off, no agent coordinate can land on the status bar (notifications,
 * quick settings) or the navigation bar (home, recent apps).
 */
data class CoordinateSpace(
    val screenWidth: Int,
    val screenHeight: Int,
    val cropTop: Int,
    val cropBottom: Int,
    val maxWidth: Int = 720,
) {
    init {
        require(screenWidth > 0 && screenHeight > 0) { "Screen size must be positive." }
        require(cropTop >= 0 && cropBottom >= 0 && cropTop + cropBottom < screenHeight) { "Invalid crop." }
    }

    val visibleHeight: Int get() = screenHeight - cropTop - cropBottom

    val scale: Double get() = if (screenWidth > maxWidth) maxWidth.toDouble() / screenWidth else 1.0

    val agentWidth: Int get() = (screenWidth * scale).roundToInt()

    val agentHeight: Int get() = (visibleHeight * scale).roundToInt()

    fun toAgentX(screenX: Int): Int = (screenX * scale).roundToInt()

    fun toAgentY(screenY: Int): Int = ((screenY - cropTop) * scale).roundToInt()

    /** Maps an agent point to the screen, or returns null if it is outside the visible app area. */
    fun toScreen(agentX: Int, agentY: Int): ScreenPoint? {
        if (agentX !in 0 until agentWidth || agentY !in 0 until agentHeight) return null
        val x = (agentX / scale).roundToInt().coerceIn(0, screenWidth - 1)
        val y = (agentY / scale).roundToInt() + cropTop
        return ScreenPoint(x, y.coerceIn(cropTop, screenHeight - cropBottom - 1))
    }

    /** True if a real screen point is inside the visible app area. */
    fun isInAppArea(p: ScreenPoint): Boolean =
        p.x in 0 until screenWidth && p.y in cropTop until (screenHeight - cropBottom)
}
