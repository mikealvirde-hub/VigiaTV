package com.mike.vigiatv

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != "android.intent.action.QUICKBOOT_POWERON" &&
            action != "com.htc.intent.action.QUICKBOOT_POWERON" &&
            action != Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            return
        }

        val prefs = PrefsStore(context)
        val settings = prefs.loadSettings()
        if (!settings.serviceEnabled) {
            prefs.addLog("BOOT", "Encendido detectado, pero el servicio estaba en pausa.")
            return
        }

        val serviceIntent = Intent(context, VigiatvService::class.java).apply {
            putExtra(VigiaActions.EXTRA_FROM_BOOT, true)
            putExtra(VigiaActions.EXTRA_REASON, if (action == Intent.ACTION_MY_PACKAGE_REPLACED) "Actualización" else "Inicio TV")
        }

        try {
            if (Build.VERSION.SDK_INT >= 26) {
                context.startForegroundService(serviceIntent)
            } else {
                context.startService(serviceIntent)
            }
        } catch (_: Exception) {
        }
    }
}
