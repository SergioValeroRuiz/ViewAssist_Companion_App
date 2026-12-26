package com.msp1974.vacompanion.device

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.edit
import androidx.preference.PreferenceManager

/**
 * Whether this device is used only as a screen for the app.
 *
 * On, the app takes over the device: it can be the home screen, shows over the lock screen, controls
 * brightness, alarm and notification volume, Do Not Disturb and Wi-Fi, and comes back by itself.
 * Off (the default), it behaves like any other app, so it can be tried on a phone in daily use.
 */
object FixedScreen {
    const val KEY = "fixed_screen"

    fun isOn(context: Context): Boolean =
        PreferenceManager.getDefaultSharedPreferences(context.applicationContext).getBoolean(KEY, false)

    fun set(context: Context, on: Boolean) =
        PreferenceManager.getDefaultSharedPreferences(context.applicationContext).edit { putBoolean(KEY, on) }

    /** Android only offers the app as the home screen while this alias is enabled. */
    fun applyHomeScreen(context: Context) {
        context.packageManager.setComponentEnabledSetting(
            ComponentName(context.packageName, "com.msp1974.vacompanion.HomeScreen"),
            if (isOn(context)) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP
        )
    }
}
