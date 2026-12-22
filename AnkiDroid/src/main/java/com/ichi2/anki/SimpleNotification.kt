// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2015 Timothy Rae <perceptualchaos2@gmail.com>

package com.ichi2.anki

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Color
import androidx.core.app.NotificationCompat
import androidx.core.app.PendingIntentCompat
import com.ichi2.anki.common.annotations.LegacyNotifications
import com.ichi2.anki.preferences.sharedPrefs
import com.ichi2.anki.settings.Prefs

/** ID of the notification shown by [showSimpleNotification] */
internal const val SIMPLE_NOTIFICATION_ID = 0

/**
 * Shows a notification which opens the [DeckPicker] when tapped.
 *
 * Replaces any previous notification with the same [notificationId]. Notifications using
 * [SIMPLE_NOTIFICATION_ID] are also dismissed when an [AnkiActivity] is resumed.
 */
fun Context.showSimpleNotification(
    title: String,
    message: String?,
    channel: Channel,
    notificationId: Int = SIMPLE_NOTIFICATION_ID,
) {
    // Use the title as the ticker unless the title is simply "AnkiDroid"
    val ticker: String? =
        if (title == resources.getString(R.string.app_name)) {
            message
        } else {
            title
        }
    // Build basic notification
    val builder =
        NotificationCompat
            .Builder(
                this,
                channel.id,
            ).setSmallIcon(R.drawable.ic_star_notify)
            .setContentTitle(title)
            .setContentText(message)
            .setColor(getColor(R.color.material_light_blue_500))
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setTicker(ticker)
            .setAutoCancel(true)
    configureLegacyNotificationSettings(builder)
    // Creates an explicit intent for an Activity in your app
    val resultIntent = Intent(this, DeckPicker::class.java)
    resultIntent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
    val resultPendingIntent =
        PendingIntentCompat.getActivity(
            this,
            0,
            resultIntent,
            PendingIntent.FLAG_UPDATE_CURRENT,
            false,
        )
    builder.setContentIntent(resultPendingIntent)
    val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    // mId allows you to update the notification later on.
    notificationManager.notify(notificationId, builder.build())
}

@LegacyNotifications("Delete once review reminders are stable, these are configurable from OS settings")
private fun Context.configureLegacyNotificationSettings(builder: NotificationCompat.Builder) {
    if (!Prefs.newReviewRemindersEnabled) {
        // Enable vibrate and blink if set in preferences
        // In the new review reminders system, the user sets these by going to the OS settings themselves
        val prefs = this.sharedPrefs()
        if (prefs.getBoolean("widgetVibrate", false)) {
            builder.setVibrate(longArrayOf(1000, 1000, 1000))
        }
        if (prefs.getBoolean("widgetBlink", false)) {
            builder.setLights(Color.BLUE, 1000, 1000)
        }
    }
}
