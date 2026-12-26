package me.weishu.kernelsu.ui.util

import android.content.Context
import android.widget.Toast
import androidx.annotation.StringRes

/**
 * Preferences that control "no trace" behaviour. Kept in the same private
 * SharedPreferences file as the privacy center settings so that stealth mode
 * is available without unlocking the encrypted vault.
 */
object StealthPrefs {
    const val PREFS = "nyx_stealth"
    const val KEY_SUPPRESS_TOAST = "suppress_toast"
    const val KEY_SUPPRESS_NOTIFICATIONS = "suppress_notifications"
    const val KEY_CLEAR_TIMELINE_ON_EXIT = "clear_timeline_on_exit"

    fun prefs(context: Context) = context.applicationContext
        .getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun suppressToast(context: Context): Boolean =
        prefs(context).getBoolean(KEY_SUPPRESS_TOAST, false)

    fun suppressNotifications(context: Context): Boolean =
        prefs(context).getBoolean(KEY_SUPPRESS_NOTIFICATIONS, false)

    fun clearTimelineOnExit(context: Context): Boolean =
        prefs(context).getBoolean(KEY_CLEAR_TIMELINE_ON_EXIT, false)
}

/** Toast replacement that respects the privacy center's "静默 Toast" switch. */
class StealthToast(
    private val context: Context,
    private val text: CharSequence,
    private val duration: Int,
) {
    fun show() {
        if (!StealthPrefs.suppressToast(context)) {
            Toast.makeText(context, text, duration).show()
        }
    }
}

fun stealthToast(
    context: Context,
    text: CharSequence,
    duration: Int = Toast.LENGTH_SHORT,
): StealthToast = StealthToast(context, text, duration)

fun stealthToast(
    context: Context,
    @StringRes resId: Int,
    duration: Int = Toast.LENGTH_SHORT,
): StealthToast = StealthToast(context, context.getString(resId), duration)
