package com.youki.engine.livewallpaper.ui.editor

/**
 * ProMath — converts between the editor's internal Free-mode values and the
 * plain pixel numbers shown in "Pro controls".
 *
 * Internal model (see TransformMatrix): the video quad is first scaled to
 * COVER the screen (baseX/baseY), then multiplied by the user's freeScaleX/Y.
 *   shownWidthPx  = baseX * freeScaleX * screenWidth
 *   shownHeightPx = baseY * freeScaleY * screenHeight
 *   translateX/Y  = fraction of the screen width/height (1.0 = one full screen)
 * So typing "1080" for Width simply solves freeScaleX = 1080 / (baseX * screenWidth).
 */
object ProMath {

    class Frame(val screenW: Int, val screenH: Int, val baseX: Float, val baseY: Float)

    /** Same COVER base that TransformMatrix.build() uses for FREE mode. */
    fun frame(screenW: Int, screenH: Int, videoW: Int, videoH: Int): Frame {
        if (screenW <= 0 || screenH <= 0) return Frame(1, 1, 1f, 1f)
        if (videoW <= 0 || videoH <= 0) return Frame(screenW, screenH, 1f, 1f)
        val videoAspect = videoW.toFloat() / videoH
        val screenAspect = screenW.toFloat() / screenH
        return if (videoAspect > screenAspect)
            Frame(screenW, screenH, videoAspect / screenAspect, 1f)
        else
            Frame(screenW, screenH, 1f, screenAspect / videoAspect)
    }

    const val MIN_SCALE = 0.05f
    const val MAX_SCALE = 20f

    fun widthPx(f: Frame, scaleX: Float) = f.baseX * scaleX * f.screenW
    fun heightPx(f: Frame, scaleY: Float) = f.baseY * scaleY * f.screenH
    fun scaleXFromWidth(f: Frame, px: Float) = (px / (f.baseX * f.screenW)).coerceIn(MIN_SCALE, MAX_SCALE)
    fun scaleYFromHeight(f: Frame, px: Float) = (px / (f.baseY * f.screenH)).coerceIn(MIN_SCALE, MAX_SCALE)

    fun xPx(f: Frame, translateX: Float) = translateX * f.screenW
    fun yPx(f: Frame, translateY: Float) = translateY * f.screenH
    fun translateXFromPx(f: Frame, px: Float) = (px / f.screenW).coerceIn(-1f, 1f)
    fun translateYFromPx(f: Frame, px: Float) = (px / f.screenH).coerceIn(-1f, 1f)

    fun normalizeDegrees(deg: Float): Float {
        var d = deg % 360f
        if (d < 0f) d += 360f
        return d
    }
}
