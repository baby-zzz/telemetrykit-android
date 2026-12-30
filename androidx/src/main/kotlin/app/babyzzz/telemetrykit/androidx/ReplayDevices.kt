package app.babyzzz.telemetrykit.androidx

import android.content.Context
import android.content.res.Configuration
import app.babyzzz.telemetrykit.replay.ReplayDevice

/** Reads the [ReplayDevice] for `ReplayConfiguration.device` from the device's configuration. */
public object ReplayDevices {
    private const val TABLET_MIN_WIDTH_DP = 600

    /** A Wear OS watch with its screen's shape, a tablet (smallest width 600 dp or more) or a phone. */
    public fun of(context: Context): ReplayDevice {
        val configuration = context.resources.configuration
        val watch = configuration.uiMode and Configuration.UI_MODE_TYPE_MASK == Configuration.UI_MODE_TYPE_WATCH
        return when {
            watch -> ReplayDevice(ReplayDevice.FORM_WATCH, if (configuration.isScreenRound) ReplayDevice.SHAPE_ROUND else ReplayDevice.SHAPE_SQUARE)
            configuration.smallestScreenWidthDp >= TABLET_MIN_WIDTH_DP -> ReplayDevice(ReplayDevice.FORM_TABLET)
            else -> ReplayDevice(ReplayDevice.FORM_PHONE)
        }
    }
}
