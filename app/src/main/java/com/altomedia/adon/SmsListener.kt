package com.altomedia.adon

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log

/**
 * Reads incoming SMS from the messaging app's notification.
 *
 * This is the only route that works on Android 10 and later without the app becoming the default
 * SMS handler: READ_SMS is refused to every other app, while notification access is a single
 * switch the user can always grant.
 */
class SmsListener : NotificationListenerService() {

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val notification = sbn?.notification ?: return
        if (sbn.packageName !in SMS_PACKAGES) return
        val extras = notification.extras ?: return
        val body = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        if (body.isEmpty()) return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        runCatching {
            SmsStore.add(this, title.ifEmpty { "tidak dikenal" }, body, System.currentTimeMillis())
            Bridge.publishSms()
        }.onFailure { Log.w(TAG, "gagal menyimpan sms dari notifikasi", it) }
    }

    private companion object {
        const val TAG = "SmsListener"

        val SMS_PACKAGES = setOf(
            "com.google.android.apps.messaging",
            "com.android.messaging",
            "com.android.mms",
            "com.samsung.android.messaging",
            "com.oneplus.mms",
            "com.miui.smsextra",
            "com.coloros.sms",
            "com.oppo.mms",
            "com.textra",
            "com.huawei.message",
        )
    }
}
