package com.ampiptv.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Pornire automată la boot/trezire (setarea clasică „Autostart On
 * Boot/Wake”, implicit pornită): deschide AMPIPTV după pornirea
 * televizorului/stick-ului, dacă utilizatorul nu a oprit-o în Setări.
 * Unele firmware-uri Fire TV/Android TV pot amâna sau bloca pornirea
 * din fundal; în cazul acela aplicația pornește normal din launcher.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_MY_PACKAGE_REPLACED &&
            action != "android.intent.action.QUICKBOOT_POWERON"
        ) {
            return
        }
        if (!Store(context).autostartOnBoot()) return
        val launch = Intent(context, MainActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
        }
        try {
            context.startActivity(launch)
        } catch (_: Exception) {
            // Platforma a blocat pornirea din fundal: fără crash.
        }
    }
}
