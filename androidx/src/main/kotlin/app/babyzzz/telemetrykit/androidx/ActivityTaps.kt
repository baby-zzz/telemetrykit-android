package app.babyzzz.telemetrykit.androidx

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.Window
import app.babyzzz.telemetrykit.replay.TouchAction
import java.util.Collections
import java.util.WeakHashMap

/**
 * Observes the touches of an Activity's window (a `Window.Callback` wrapper) and, for a tap, hits the semantics tree of
 * the Compose roots inside it (when [trackTaps] is true) and forwards touch interactions to [replayObserver] when
 * session replay is active; with [buttons] also the device's own buttons and crown. It sees the event before the UI does,
 * so the tree is still as the user saw it, and it passes every call on unchanged.
 */
internal class TapWindowCallback(
    private val delegate: Window.Callback,
    private val window: Window,
    private val ids: TapIds,
    slop: Float,
    longPressMillis: Long,
    private val trackTaps: Boolean = true,
    private val replayObserver: ReplayTouchObserver? = null,
    private val buttons: DeviceButtons? = null,
) : Window.Callback by delegate {
    private val recognizer = TapRecognizer(slop, longPressMillis)

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        try {
            observe(event)
        } catch (_: Throwable) {
            recognizer.cancel()
        }
        return delegate.dispatchTouchEvent(event)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        try {
            buttons?.onKey(event)
        } catch (_: Throwable) {
            // telemetry never throws into the app
        }
        return delegate.dispatchKeyEvent(event)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        try {
            buttons?.onGenericMotion(event)
        } catch (_: Throwable) {
            // telemetry never throws into the app
        }
        return delegate.dispatchGenericMotionEvent(event)
    }

    private fun observe(event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                recognizer.down(event.x, event.y, event.eventTime, event.pointerCount)
                if (event.pointerCount == 1) {
                    replayObserver?.onTouch(window, event, TouchAction.TOUCH_START)
                }
            }
            MotionEvent.ACTION_POINTER_DOWN -> recognizer.cancel()
            MotionEvent.ACTION_MOVE -> recognizer.move(event.x, event.y, event.pointerCount)
            MotionEvent.ACTION_UP -> {
                val isTap = recognizer.up(event.x, event.y, event.eventTime)
                if (isTap && trackTaps) tapped(event)
                replayObserver?.let { observer ->
                    observer.onTouch(window, event, TouchAction.TOUCH_END)
                    if (isTap) observer.onTouch(window, event, TouchAction.CLICK)
                    observer.onInteractionFinished(window)
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                recognizer.cancel()
                replayObserver?.onTouch(window, event, TouchAction.TOUCH_CANCEL)
            }
        }
    }

    private fun tapped(event: MotionEvent) {
        // Compose classes are touched only here, behind ComposeSupport.present (trackTaps is only true then)
        TapSemantics.tapAt(window.decorView, event.x, event.y, event.eventTime, "main", ids)
    }
}

/** Wraps the window callback of every Activity once */
internal class ActivityTapInstaller(
    private val ids: TapIds,
    private val trackTaps: Boolean = true,
    private val replayObserver: ReplayTouchObserver? = null,
    private val buttons: Boolean = false,
) : Application.ActivityLifecycleCallbacks {
    private val wrapped: MutableSet<Window> = Collections.synchronizedSet(Collections.newSetFromMap(WeakHashMap()))

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = wrap(activity)

    // An Activity created before the installer ran
    override fun onActivityStarted(activity: Activity) = wrap(activity)

    override fun onActivityResumed(activity: Activity) = wrap(activity)

    private fun wrap(activity: Activity) {
        try {
            val window = activity.window ?: return
            val current = window.callback ?: return
            if (!wrapped.add(window)) return
            val configuration = ViewConfiguration.get(activity)
            window.callback = TapWindowCallback(
                delegate = current,
                window = window,
                ids = ids,
                slop = configuration.scaledTouchSlop.toFloat(),
                longPressMillis = ViewConfiguration.getLongPressTimeout().toLong(),
                trackTaps = trackTaps,
                replayObserver = replayObserver,
                buttons = if (buttons) DeviceButtons(ViewConfiguration.getLongPressTimeout().toLong()) else null,
            )
        } catch (_: Throwable) {
            // telemetry never throws into the app
        }
    }

    override fun onActivityPaused(activity: Activity) = Unit

    override fun onActivityStopped(activity: Activity) = Unit

    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

    override fun onActivityDestroyed(activity: Activity) = Unit
}

/** Names the screen after the resumed Activity, until the app names its screens itself (`TelemetryViews.changed`) */
internal class ActivityViewNamer : Application.ActivityLifecycleCallbacks {
    override fun onActivityResumed(activity: Activity) {
        runCatching { TelemetryViews.changedAutomatically(activity::class.java.simpleName.ifEmpty { "Activity" }) }
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit

    override fun onActivityStarted(activity: Activity) = Unit

    override fun onActivityPaused(activity: Activity) = Unit

    override fun onActivityStopped(activity: Activity) = Unit

    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

    override fun onActivityDestroyed(activity: Activity) = Unit
}
