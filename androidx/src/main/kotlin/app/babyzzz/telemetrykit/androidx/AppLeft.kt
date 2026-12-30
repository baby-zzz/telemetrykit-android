package app.babyzzz.telemetrykit.androidx

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import android.os.PowerManager
import app.babyzzz.telemetrykit.Telemetry

/**
 * `app_left` when the app's last Activity leaves the screen, with `reason` `screen_off` (power, or the display's timeout) or
 * `left` (Home, back, another app): the system does not tell an app which button did it.
 */
internal class AppLeft : Application.ActivityLifecycleCallbacks {
    private var started = 0

    override fun onActivityStarted(activity: Activity) {
        started++
    }

    override fun onActivityStopped(activity: Activity) {
        started = (started - 1).coerceAtLeast(0)
        if (started > 0 || activity.isChangingConfigurations) return
        try {
            val power = activity.getSystemService(Context.POWER_SERVICE) as? PowerManager
            Telemetry.event("app_left", mapOf("reason" to if (power?.isInteractive == false) "screen_off" else "left"))
        } catch (_: Throwable) {
            // telemetry never throws into the app
        }
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit

    override fun onActivityResumed(activity: Activity) = Unit

    override fun onActivityPaused(activity: Activity) = Unit

    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

    override fun onActivityDestroyed(activity: Activity) = Unit
}
