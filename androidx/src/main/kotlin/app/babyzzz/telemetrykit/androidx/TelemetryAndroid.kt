package app.babyzzz.telemetrykit.androidx

import android.app.Application
import app.babyzzz.telemetrykit.replay.TelemetryReplay
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One call that wires everything an Android app needs no code for. Call it once in `Application.onCreate`, after
 * `Telemetry.start`. Idempotent; every part is optional ([AutoInstrumentation]) and none can throw into the app.
 *
 * ```kotlin
 * Telemetry.start(...)
 * TelemetryAndroid.install(this)
 * ```
 */
public object TelemetryAndroid {
    private val installed = AtomicBoolean(false)
    private var registeredApp: Application? = null
    private val callbacks = mutableListOf<Application.ActivityLifecycleCallbacks>()
    private var replayController: ReplayActivityController? = null

    public fun install(application: Application, options: AutoInstrumentation = AutoInstrumentation()) {
        if (!installed.compareAndSet(false, true)) return
        registeredApp = application
        step { if (options.uncaughtExceptions) TelemetryCrashes.install() }
        step { if (options.lifecycle) TelemetryLifecycle.install() }
        step { if (options.activityViews) registerCallback(application, ActivityViewNamer()) }
        var replay: ReplayActivityController? = null
        step {
            if (options.sessionReplay) {
                replay = ReplayActivityController().also { controller ->
                    replayController = controller
                    TelemetryReplay.addCaptureListener(controller.captureListener)
                    registerCallback(application, controller)
                }
            }
        }
        step {
            val trackTaps = options.taps && ComposeSupport.present
            if (trackTaps || replay != null || options.buttons) {
                registerCallback(application, ActivityTapInstaller(options.tapIds, trackTaps, replay, options.buttons))
            }
        }
        step { if (options.buttons) registerCallback(application, AppLeft()) }
        step {
            if (options.exitReasons) {
                val store = options.store ?: SharedPreferencesTelemetryStore(application)
                Thread({ ExitReasons.report(application, store) }, "telemetrykit-exit").also { it.isDaemon = true }.start()
            }
        }
    }

    private fun registerCallback(application: Application, callback: Application.ActivityLifecycleCallbacks) {
        callbacks.add(callback)
        application.registerActivityLifecycleCallbacks(callback)
    }

    private inline fun step(block: () -> Unit) {
        try {
            block()
        } catch (_: Throwable) {
            // telemetry never throws into the app
        }
    }

    internal fun resetForTest() {
        val app = registeredApp
        for (callback in callbacks) {
            runCatching { app?.unregisterActivityLifecycleCallbacks(callback) }
        }
        callbacks.clear()
        registeredApp = null
        replayController?.let { controller ->
            TelemetryReplay.removeCaptureListener(controller.captureListener)
            controller.reset()
        }
        replayController = null
        installed.set(false)
    }
}
