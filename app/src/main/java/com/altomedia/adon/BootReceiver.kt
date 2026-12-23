package com.altomedia.adon

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Restores the background link to the panel after a reboot or an app update. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent?) {
        when (intent?.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> {
                SyncService.start(ctx)
                if (A11y.enabled(ctx)) A11yWatch.arm(ctx)
            }
        }
    }
}
