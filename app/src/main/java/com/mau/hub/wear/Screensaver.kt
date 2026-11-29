package com.mau.hub.wear

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import android.widget.ImageView
import androidx.activity.ComponentActivity
import androidx.concurrent.futures.CallbackToFutureAdapter
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.DimensionBuilders.expand
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import androidx.wear.tiles.TileService
import com.google.common.util.concurrent.ListenableFuture


/**
 * The screensavers, rendered by Flux Music (a projectM player) and already masked to a circle on black, full screen: projectM preset
 * #7 "witchcraft" (the face's icon right of the logo, and the Salvapantallas tile) or Flux (left of the logo), picked by [LOOP].
 * It keeps the screen on (the point of a screensaver) until a tap, Back, or 10 minutes.
 */
class ScreensaverActivity : ComponentActivity() {
    private val main = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val loop = ImageDecoder.decodeDrawable(ImageDecoder.createSource(assets, intent.getStringExtra(LOOP) ?: WITCHCRAFT)) as AnimatedImageDrawable
        loop.repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
        setContentView(ImageView(this).apply {
            setBackgroundColor(android.graphics.Color.BLACK)
            scaleType = ImageView.ScaleType.FIT_CENTER
            setImageDrawable(loop)
            setOnClickListener { finish() }
        })
        loop.start()
        // shortcut: a fixed 10-minute cap so a forgotten screensaver can't drain the battery; make it a setting if you want longer
        main.postDelayed(::finish, 10 * 60_000L)
    }

    override fun onStop() {
        super.onStop()
        finish() // dimmed or left: don't come back to a stale, screen-on loop
    }

    companion object {
        const val LOOP = "loop"
        const val WITCHCRAFT = "witchcraft.webp"
        const val FLUX = "flux.webp"
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}

/** A tile with the witchcraft loop's first frame; a tap opens the screensaver (tiles can't animate it). */
class ScreensaverTile : TileService() {
    override fun onTileRequest(requestParams: RequestBuilders.TileRequest): ListenableFuture<TileBuilders.Tile> {
        val open = ModifiersBuilders.Clickable.Builder().setId("screensaver").setOnClick(
            ActionBuilders.LaunchAction.Builder().setAndroidActivity(
                ActionBuilders.AndroidActivity.Builder().setPackageName(packageName).setClassName(ScreensaverActivity::class.java.name).build()
            ).build()
        ).build()
        val image = LayoutElementBuilders.Image.Builder().setResourceId("frame").setWidth(expand()).setHeight(expand())
            .setContentScaleMode(LayoutElementBuilders.CONTENT_SCALE_MODE_FIT)
            .setModifiers(ModifiersBuilders.Modifiers.Builder().setClickable(open).build()).build()
        return now(TileBuilders.Tile.Builder().setResourcesVersion(VERSION).setTileTimeline(TimelineBuilders.Timeline.fromLayoutElement(image)).build())
    }

    override fun onTileResourcesRequest(requestParams: RequestBuilders.ResourcesRequest): ListenableFuture<ResourceBuilders.Resources> {
        val frame = ImageDecoder.decodeBitmap(ImageDecoder.createSource(assets, ScreensaverActivity.WITCHCRAFT)) { d, _, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            d.setTargetSize(320, 320)
        }.copy(Bitmap.Config.ARGB_8888, false)
        return now(ResourceBuilders.Resources.Builder().setVersion(VERSION).addIdToImageMapping("frame", ShortcutsTile.png(frame)).build())
    }

    private fun <T> now(v: T): ListenableFuture<T> = CallbackToFutureAdapter.getFuture { it.set(v); "screensaver-tile" }

    private companion object {
        const val VERSION = "screensaver-1"
    }
}
