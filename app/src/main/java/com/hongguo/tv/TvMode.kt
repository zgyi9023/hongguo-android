package com.hongguo.tv

import android.app.Activity
import android.app.UiModeManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import androidx.core.content.edit
import com.hongguo.android.MainActivity
import com.hongguo.android.ReservationReminder
import com.hongguo.android.ThemePreferences

/** User-selectable UI form factor. Keys are persisted in SharedPreferences; never rename existing keys. */
enum class DisplayMode(val key: String, val label: String) {
    AUTO("auto", "自动"),
    PHONE("phone", "手机"),
    TV("tv", "电视"),
    CAR("car", "车机");

    companion object {
        fun fromKey(key: String?): DisplayMode = entries.firstOrNull { it.key == key } ?: AUTO
    }
}

internal data class DeviceCapabilities(
    val uiModeTelevision: Boolean,
    val hasLeanback: Boolean,
    val hasTelevisionFeature: Boolean,
    val hasTouchscreen: Boolean,
    val hasPcFeature: Boolean,
    val uiModeCar: Boolean = false,
    val hasAutomotiveFeature: Boolean = false,
    val screenWidthDp: Int = 0,
    val screenHeightDp: Int = 0,
) {
    /**
     * Standard Android TV / Google TV reports UI_MODE_TYPE_TELEVISION or FEATURE_LEANBACK.
     * Domestic TV boxes and projectors sometimes omit Leanback but have neither touchscreen nor PC mode.
     */
    val isTelevision: Boolean
        get() = !uiModeCar && !hasAutomotiveFeature &&
            (uiModeTelevision || hasLeanback || hasTelevisionFeature || (!hasTouchscreen && !hasPcFeature))

    /**
     * Car head units are landscape touch displays. The size gate deliberately
     * excludes phones in landscape (short height) while accepting 1920x1080
     * ECARX units at common densities (1920x1080dp or 1280x720dp). Explicit
     * automotive signals win even if a vendor reports unusual density.
     */
    val isCar: Boolean
        get() = !isTelevision && hasTouchscreen && (
            uiModeCar || hasAutomotiveFeature ||
                (screenWidthDp >= 960 && screenHeightDp >= 540 &&
                    screenWidthDp.toFloat() / screenHeightDp.coerceAtLeast(1) >= 1.5f)
            )
}

/** Car home layout: vertical swipe feed (default) or the poster-rail home. Keys persisted; never rename. */
enum class CarHomeMode(val key: String, val label: String) {
    FEED("feed", "轮播"),
    POSTER("poster", "海报");

    companion object {
        fun fromKey(key: String?): CarHomeMode = entries.firstOrNull { it.key == key } ?: FEED
    }
}

internal enum class ActivityRoute { PHONE, TV, CAR }

internal fun resolveRouteForPhoneEntry(mode: DisplayMode, capabilities: DeviceCapabilities): ActivityRoute =
    when (mode) {
        DisplayMode.TV -> ActivityRoute.TV
        DisplayMode.CAR -> ActivityRoute.CAR
        DisplayMode.PHONE -> ActivityRoute.PHONE
        DisplayMode.AUTO -> when {
            capabilities.isTelevision -> ActivityRoute.TV
            capabilities.isCar -> ActivityRoute.CAR
            else -> ActivityRoute.PHONE
        }
    }

internal fun resolveRouteForTvEntry(mode: DisplayMode, capabilities: DeviceCapabilities? = null): ActivityRoute =
    when (mode) {
        DisplayMode.PHONE -> ActivityRoute.PHONE
        DisplayMode.CAR -> ActivityRoute.CAR
        DisplayMode.TV -> ActivityRoute.TV
        DisplayMode.AUTO -> if (capabilities?.isCar == true) ActivityRoute.CAR else ActivityRoute.TV
    }

internal fun modeForSwitchToPhone(capabilities: DeviceCapabilities): DisplayMode =
    if (capabilities.isTelevision || capabilities.isCar) DisplayMode.PHONE else DisplayMode.AUTO

internal tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

internal object TvMode {
    private const val PREF_KEY = "display_mode"
    private const val CAR_SAFETY_ACK_KEY = "car_safety_acknowledged"
    private const val CAR_HOME_MODE_KEY = "car_home_mode"
    private const val TV_HOME_MODE_KEY = "tv_home_mode"

    fun readCarHomeMode(context: Context): CarHomeMode = readHomeMode(context, CAR_HOME_MODE_KEY)

    fun writeCarHomeMode(context: Context, mode: CarHomeMode) = writeHomeMode(context, CAR_HOME_MODE_KEY, mode)

    fun readTvHomeMode(context: Context): CarHomeMode = readHomeMode(context, TV_HOME_MODE_KEY)

    fun writeTvHomeMode(context: Context, mode: CarHomeMode) = writeHomeMode(context, TV_HOME_MODE_KEY, mode)

    private fun readHomeMode(context: Context, key: String): CarHomeMode =
        CarHomeMode.fromKey(
            context.getSharedPreferences(ThemePreferences.FILE, Context.MODE_PRIVATE)
                .getString(key, null),
        )

    private fun writeHomeMode(context: Context, key: String, mode: CarHomeMode) {
        context.getSharedPreferences(ThemePreferences.FILE, Context.MODE_PRIVATE)
            .edit { putString(key, mode.key) }
    }
    private const val FEATURE_PC = "android.hardware.type.pc"
    private const val FEATURE_AUTOMOTIVE = "android.hardware.type.automotive"

    fun read(context: Context): DisplayMode {
        val prefs = context.getSharedPreferences(ThemePreferences.FILE, Context.MODE_PRIVATE)
        return DisplayMode.fromKey(prefs.getString(PREF_KEY, null))
    }

    fun write(context: Context, mode: DisplayMode) {
        val prefs = context.getSharedPreferences(ThemePreferences.FILE, Context.MODE_PRIVATE)
        prefs.edit { putString(PREF_KEY, mode.key) }
    }

    fun capabilities(context: Context): DeviceCapabilities {
        val uiModeManager = context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
        val config = context.resources.configuration
        val configTelevision =
            (config.uiMode and Configuration.UI_MODE_TYPE_MASK) == Configuration.UI_MODE_TYPE_TELEVISION
        val configCar =
            (config.uiMode and Configuration.UI_MODE_TYPE_MASK) == Configuration.UI_MODE_TYPE_CAR
        val uiModeTelevision =
            uiModeManager?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION || configTelevision
        val pm = context.packageManager
        @Suppress("DEPRECATION")
        val televisionFeature = pm.hasSystemFeature(PackageManager.FEATURE_TELEVISION)
        return DeviceCapabilities(
            uiModeTelevision = uiModeTelevision,
            hasLeanback = pm.hasSystemFeature(PackageManager.FEATURE_LEANBACK),
            hasTelevisionFeature = televisionFeature,
            hasTouchscreen = pm.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN),
            hasPcFeature = pm.hasSystemFeature(FEATURE_PC),
            uiModeCar = uiModeManager?.currentModeType == Configuration.UI_MODE_TYPE_CAR || configCar,
            hasAutomotiveFeature = pm.hasSystemFeature(FEATURE_AUTOMOTIVE),
            screenWidthDp = config.screenWidthDp,
            screenHeightDp = config.screenHeightDp,
        )
    }

    /** Called in MainActivity.onCreate before setContent so TV boxes enter TvActivity seamlessly. */
    fun redirectFromPhoneIfNeeded(activity: Activity): Boolean {
        val route = resolveRouteForPhoneEntry(read(activity), capabilities(activity))
        if (route == ActivityRoute.PHONE) return false
        activity.startActivity(
            Intent(activity, TvActivity::class.java)
                .setAction(activity.intent?.action?.takeIf { it == ReservationReminder.ACTION_OPEN })
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NO_ANIMATION),
        )
        activity.finish()
        return true
    }

    /** Called in TvActivity.onCreate before setContent if the user explicitly locked phone mode. */
    fun isCarSurface(context: Context): Boolean =
        resolveRouteForTvEntry(read(context), capabilities(context)) == ActivityRoute.CAR

    fun carSafetyAcknowledged(context: Context): Boolean =
        context.getSharedPreferences(ThemePreferences.FILE, Context.MODE_PRIVATE)
            .getBoolean(CAR_SAFETY_ACK_KEY, false)

    fun acknowledgeCarSafety(context: Context) {
        context.getSharedPreferences(ThemePreferences.FILE, Context.MODE_PRIVATE)
            .edit { putBoolean(CAR_SAFETY_ACK_KEY, true) }
    }

    fun redirectFromTvIfNeeded(activity: Activity): Boolean {
        if (resolveRouteForTvEntry(read(activity), capabilities(activity)) != ActivityRoute.PHONE) return false
        activity.startActivity(
            Intent(activity, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NO_ANIMATION),
        )
        activity.finish()
        return true
    }

    fun applySelectionFromPhone(activity: Activity, mode: DisplayMode) {
        write(activity, mode)
        if (resolveRouteForPhoneEntry(mode, capabilities(activity)) != ActivityRoute.PHONE) {
            activity.startActivity(Intent(activity, TvActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
            activity.finish()
        }
    }

    fun switchToPhone(activity: Activity) {
        write(activity, modeForSwitchToPhone(capabilities(activity)))
        activity.startActivity(Intent(activity, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
        activity.finish()
    }
}
