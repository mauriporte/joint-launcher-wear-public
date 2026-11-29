package com.mau.hub.wear

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Movie
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.WindowManager

/**
 * The screensavers on the SW3, rendered square by Flux Music (a projectM player) and looping on black: projectM preset #7
 * "witchcraft" (the face's top-right icon) or Flux (top left), picked by [LOOP]. AW 1.5 (API 23) has no AnimatedImageDrawable, so the GIF plays through Movie.
 * Screen stays on until a tap, Back, or 10 minutes.
 */
class ScreensaverActivity : Activity() {
    private lateinit var view: LoopView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        @Suppress("DEPRECATION")
        view = LoopView(this, assets.open(intent.getStringExtra(LOOP) ?: WITCHCRAFT).use { Movie.decodeStream(it) })
        view.setOnClickListener { finish() }
        setContentView(view)
        // shortcut: a fixed 10-minute cap so a forgotten screensaver can't drain the battery; make it a setting if you want longer
        view.postDelayed(::finish, 10 * 60_000L)
    }

    companion object {
        const val LOOP = "loop"
        const val WITCHCRAFT = "witchcraft.gif"
        const val FLUX = "flux.gif"
    }

    override fun onStop() {
        super.onStop()
        finish() // dimmed or left: don't come back to a stale, screen-on loop
    }
}

@Suppress("DEPRECATION")
private class LoopView(ctx: Context, private val movie: Movie?) : View(ctx) {
    private val start = SystemClock.uptimeMillis()

    init { setLayerType(LAYER_TYPE_SOFTWARE, null) } // Movie only draws on a software canvas

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(Color.BLACK)
        val m = movie ?: return
        val dur = m.duration().takeIf { it > 0 } ?: 1000
        m.setTime(((SystemClock.uptimeMillis() - start) % dur).toInt())
        val s = minOf(width.toFloat() / m.width(), height.toFloat() / m.height())
        canvas.save()
        canvas.translate((width - m.width() * s) / 2, (height - m.height() * s) / 2)
        canvas.scale(s, s)
        m.draw(canvas, 0f, 0f)
        canvas.restore()
        postInvalidateOnAnimation()
    }
}
