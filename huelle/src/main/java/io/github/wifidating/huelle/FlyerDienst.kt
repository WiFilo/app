package io.github.wifidating.huelle

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper

/** Vordergrunddienst für den Server-Modus: hält Wi-Fi-Direct-Gruppe und HTTP-Server am Laufen,
 *  solange du es gestartet hast. Benachrichtigung zeigt Netzwerkname und Downloads, mit "Beenden". */
class FlyerDienst : Service() {
    companion object {
        private const val KANAL = "flyer"
        fun an(c: Context) { try { c.startForegroundService(Intent(c, FlyerDienst::class.java)) } catch (e: Exception) { } }
        fun aus(c: Context) { try { c.stopService(Intent(c, FlyerDienst::class.java)) } catch (e: Exception) { } }
    }

    private val handler = Handler(Looper.getMainLooper())
    private val updater = object : Runnable {
        override fun run() {
            val flyer = (application as HuelleApp).flyer
            if (flyer.zustand == "laeuft") {
                getSystemService(NotificationManager::class.java).notify(1, bauen())
                handler.postDelayed(this, 3000)
            }
        }
    }

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int {
        val flyer = (application as HuelleApp).flyer
        if (i?.getBooleanExtra("beenden", false) == true) { flyer.stop(); stopSelf(); return START_NOT_STICKY }
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(KANAL, "Server-Modus", NotificationManager.IMPORTANCE_LOW))
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, bauen(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE) else startForeground(1, bauen())
        handler.post(updater)
        return START_NOT_STICKY
    }

    private fun bauen(): Notification {
        val flyer = (application as HuelleApp).flyer
        val offen = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        val ende = PendingIntent.getService(this, 1, Intent(this, FlyerDienst::class.java).putExtra("beenden", true), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, KANAL)
            .setSmallIcon(android.R.drawable.ic_menu_share)
            .setContentTitle("WiFilo-Zone läuft")
            .setContentText("${Flyer.SSID} · Aufrufe: ${flyer.hits} · Downloads: ${flyer.apkDownloads}")
            .setContentIntent(offen).setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Beenden", ende).build())
            .build()
    }

    override fun onDestroy() { handler.removeCallbacks(updater); super.onDestroy() }
}
