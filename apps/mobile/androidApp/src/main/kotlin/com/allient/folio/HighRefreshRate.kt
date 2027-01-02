package com.allient.folio

import android.app.Activity
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import androidx.activity.ComponentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner

internal data class DisplayModeCandidate(
    val modeId: Int,
    val physicalWidth: Int,
    val physicalHeight: Int,
    val refreshRate: Float,
)

internal object HighRefreshRatePolicy {
    /**
     * Selects the highest refresh-rate display mode matching [current]'s physical resolution.
     * Safely falls back to [current] when the display only exposes a single mode or 60Hz.
     */
    fun pickBestMode(
        current: DisplayModeCandidate,
        supported: List<DisplayModeCandidate>,
    ): DisplayModeCandidate {
        val matching = supported.filter {
            it.physicalWidth == current.physicalWidth &&
                it.physicalHeight == current.physicalHeight &&
                it.refreshRate.isFinite() &&
                it.refreshRate > 0f
        }
        return matching.maxByOrNull { it.refreshRate } ?: current
    }
}

/**
 * Unlocks 120Hz / 144Hz across Window, DisplayManager changes, SurfaceView front-buffered layers,
 * and Android 14/15 touch/view frame-rate boosting so sideloaded builds never stall at 60Hz.
 */
internal object HighRefreshRate {
    fun attach(activity: ComponentActivity) {
        val displayManager = activity.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = applyTo(activity)
            override fun onDisplayRemoved(displayId: Int) {}
            override fun onDisplayChanged(displayId: Int) = applyTo(activity)
        }
        activity.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onCreate(owner: LifecycleOwner) {
                applyTo(activity)
                runCatching { displayManager?.registerDisplayListener(listener, Handler(Looper.getMainLooper())) }
            }

            override fun onResume(owner: LifecycleOwner) {
                applyTo(activity)
            }

            override fun onDestroy(owner: LifecycleOwner) {
                runCatching { displayManager?.unregisterDisplayListener(listener) }
            }
        })
        applyTo(activity)
    }

    fun applyTo(activity: Activity) {
        val window = activity.window ?: return
        val display = resolveDisplay(activity)
        val attrs = window.attributes
        var attrsChanged = false
        if (display != null) {
            val best = bestModeFor(display)
            if (best != null) {
                if (attrs.preferredDisplayModeId != best.modeId || attrs.preferredRefreshRate != best.refreshRate) {
                    attrs.preferredDisplayModeId = best.modeId
                    attrs.preferredRefreshRate = best.refreshRate
                    attrsChanged = true
                }
            }
        }
        if (Build.VERSION.SDK_INT >= 35) {
            runCatching {
                window.setFrameRateBoostOnTouchEnabled(true)
                window.setFrameRatePowerSavingsBalanced(false)
                attrs.setFrameRateBoostOnTouchEnabled(true)
                attrs.setFrameRatePowerSavingsBalanced(false)
                attrsChanged = true
            }
        } else if (Build.VERSION.SDK_INT >= 34) {
            runCatching {
                window.javaClass.getMethod("setFrameRateBoostOnTouchEnabled", Boolean::class.javaPrimitiveType)
                    .invoke(window, true)
            }
        }
        if (attrsChanged) {
            runCatching { window.attributes = attrs }
        }
        voteView(window.decorView)
    }

    fun voteView(view: View?) {
        if (view == null) return
        if (Build.VERSION.SDK_INT >= 35) {
            runCatching { view.requestedFrameRate = View.REQUESTED_FRAME_RATE_CATEGORY_HIGH }
        }
    }

    fun voteSurfaceView(surfaceView: SurfaceView) {
        voteView(surfaceView)
        voteSurface(surfaceView.holder?.surface, surfaceView)
        surfaceView.holder?.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                voteSurface(holder.surface, surfaceView)
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                voteSurface(holder.surface, surfaceView)
            }

            override fun surfaceDestroyed(holder: SurfaceHolder) {}
        })
    }

    fun voteSurface(surface: Surface?, view: View) {
        if (surface == null || !surface.isValid) return
        val targetHz = maxRefreshRateFor(view)
        if (targetHz <= 0f) return
        when {
            Build.VERSION.SDK_INT >= 31 -> runCatching {
                surface.setFrameRate(
                    targetHz,
                    Surface.FRAME_RATE_COMPATIBILITY_DEFAULT,
                    Surface.CHANGE_FRAME_RATE_ALWAYS,
                )
            }
            Build.VERSION.SDK_INT >= 30 -> runCatching {
                surface.setFrameRate(targetHz, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT)
            }
        }
    }

    private fun maxRefreshRateFor(view: View): Float {
        val display = view.display ?: resolveDisplay(view.context)
        if (display != null) {
            bestModeFor(display)?.refreshRate?.takeIf { it.isFinite() && it > 0f }?.let { return it }
            display.refreshRate.takeIf { it.isFinite() && it > 0f }?.let { return it }
        }
        return 120f
    }

    private fun bestModeFor(display: Display): DisplayModeCandidate? = runCatching {
        val active = display.mode ?: return null
        val current = DisplayModeCandidate(
            modeId = active.modeId,
            physicalWidth = active.physicalWidth,
            physicalHeight = active.physicalHeight,
            refreshRate = active.refreshRate,
        )
        val supported = display.supportedModes.orEmpty().map { mode ->
            DisplayModeCandidate(
                modeId = mode.modeId,
                physicalWidth = mode.physicalWidth,
                physicalHeight = mode.physicalHeight,
                refreshRate = mode.refreshRate,
            )
        }
        HighRefreshRatePolicy.pickBestMode(current, supported)
    }.getOrNull()

    private fun resolveDisplay(context: Context): Display? = runCatching {
        if (Build.VERSION.SDK_INT >= 30 && context is Activity) {
            context.display
        } else {
            val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
            dm?.getDisplay(Display.DEFAULT_DISPLAY)
        }
    }.getOrNull()
}
