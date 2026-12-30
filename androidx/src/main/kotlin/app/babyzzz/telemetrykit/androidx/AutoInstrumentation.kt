package app.babyzzz.telemetrykit.androidx

import app.babyzzz.telemetrykit.TelemetryStore

/**
 * What [TelemetryAndroid.install] turns on; each part has its own switch, all on by default except [sessionReplay].
 *
 * @property lifecycle process lifecycle to `Telemetry.onStart` / `onStop` ([TelemetryLifecycle])
 * @property exitReasons `app_exit` events for how the process died last time, API 30+ ([ExitReasons], on a background thread)
 * @property taps `click` events for taps on the Compose content of every Activity, without `Modifier.trackTaps`
 * @property activityViews screen views named after the resumed Activity ([TelemetryViews]); coarse for a single-Activity app
 * @property uncaughtExceptions crashes recorded and chained to the previous handler ([TelemetryCrashes])
 * @property tapIds what is sent as a tap's `element_id`: [TapIds.Automatic], or a strict list
 * @property store where the exit-reason watermark is kept; null = SharedPreferences `telemetrykit` ([SharedPreferencesTelemetryStore])
 * @property sessionReplay capture wireframe snapshots and touch interactions for [app.babyzzz.telemetrykit.replay.TelemetryReplay] (default `false`)
 * @property buttons `device_button` events for presses and long presses of the volume keys and a watch's multifunction buttons, and
 *   turns of its crown, while the app has the focus (not Home or power, which the system keeps), and `app_left` when
 *   it leaves the screen, with `reason` `screen_off` or `left`
 */
public data class AutoInstrumentation(
    val lifecycle: Boolean = true,
    val exitReasons: Boolean = true,
    val taps: Boolean = true,
    val activityViews: Boolean = true,
    val uncaughtExceptions: Boolean = true,
    val tapIds: TapIds = TapIds.Automatic,
    val store: TelemetryStore? = null,
    val sessionReplay: Boolean = false,
    val buttons: Boolean = true,
)
