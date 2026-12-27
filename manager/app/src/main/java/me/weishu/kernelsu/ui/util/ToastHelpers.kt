package me.weishu.kernelsu.ui.util

import android.content.Context
import android.widget.Toast
import androidx.annotation.StringRes

/**
 * Ordinary toast helpers used across the manager.
 *
 * The old "silent toast" preference and the privacy page's control over it were
 * removed. The function name is kept for call-site compatibility, but these
 * helpers always post a normal toast and never read suppression settings.
 */
fun stealthToast(
    context: Context,
    text: CharSequence,
    duration: Int = Toast.LENGTH_SHORT,
): Toast = Toast.makeText(context, text, duration)

fun stealthToast(
    context: Context,
    @StringRes resId: Int,
    duration: Int = Toast.LENGTH_SHORT,
): Toast = Toast.makeText(context, context.getString(resId), duration)
