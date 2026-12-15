package ru.pavellysov.carplaywelcome

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if ((intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) &&
            preferences(context).getBoolean(KEY_CONFIGURED, false)
        ) {
            WelcomeService.start(context, WelcomeService.ACTION_BOOT)
        }
    }
}
