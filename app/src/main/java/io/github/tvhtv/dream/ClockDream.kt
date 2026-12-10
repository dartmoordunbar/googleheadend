package io.github.tvhtv.dream

import android.graphics.Color
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.service.dreams.DreamService
import android.text.format.DateFormat
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextClock
import java.util.Locale
import kotlin.random.Random

/**
 * A minimal clock screensaver: time and date on black, moving every minute so nothing
 * burns into the panel. Plain views, no images, no network: cheap on a 2 GB device.
 */
class ClockDream : DreamService() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var root: FrameLayout
    private lateinit var block: LinearLayout

    private val mover = object : Runnable {
        override fun run() {
            moveBlock()
            handler.postDelayed(this, 60_000)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isInteractive = false
        isFullscreen = true
        isScreenBright = false // dims the screen while the clock shows

        val is24h = DateFormat.is24HourFormat(this)
        val time = TextClock(this).apply {
            format12Hour = "h:mm"
            format24Hour = "HH:mm"
            textSize = 120f
            setTextColor(Color.argb(220, 255, 255, 255))
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            gravity = Gravity.CENTER
            if (!is24h) format12Hour = "h:mm"
        }
        val date = TextClock(this).apply {
            val pattern = DateFormat.getBestDateTimePattern(Locale.getDefault(), "EEEEdMMMM")
            format12Hour = pattern
            format24Hour = pattern
            textSize = 30f
            setTextColor(Color.argb(160, 255, 255, 255))
            gravity = Gravity.CENTER
        }
        block = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            addView(time)
            addView(date)
        }
        root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(block, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        }
        setContentView(root)
    }

    override fun onDreamingStarted() {
        super.onDreamingStarted()
        root.post { moveBlock() }
        handler.postDelayed(mover, 60_000)
    }

    override fun onDreamingStopped() {
        handler.removeCallbacks(mover)
        super.onDreamingStopped()
    }

    private fun moveBlock() {
        val maxX = (root.width - block.width).coerceAtLeast(0)
        val maxY = (root.height - block.height).coerceAtLeast(0)
        if (maxX == 0 && maxY == 0) return
        block.animate()
            .x(Random.nextInt(maxX + 1).toFloat())
            .y(Random.nextInt(maxY + 1).toFloat())
            .setDuration(1500)
            .start()
        block.visibility = View.VISIBLE
    }
}
