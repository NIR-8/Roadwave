package com.signalfinder.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.Looper

/**
 * Runs only while the radio is on air, a route is active or screen-off mode is on.
 * It asks the GPS for a fix every two seconds and passes each one to the page, so the
 * phone can announce roads, places and turns with the screen locked.
 */
class DriveService : Service() {
    private var lm: LocationManager? = null
    private var started = false
    companion object { @Volatile var running = false; @Volatile var startError = "" }

    private val ll = object : LocationListener {
        override fun onLocationChanged(l: Location) {
            lastFix = System.currentTimeMillis()
            MainActivity.feed(l)
            if (slow && (!l.hasSpeed() || l.speed > 1.5f)) setRate(false)
        }
        override fun onProviderEnabled(provider: String) { }
        override fun onProviderDisabled(provider: String) { }
        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) { }
    }

    private val h = android.os.Handler(Looper.getMainLooper())
    private var lastFix = 0L
    private var slow = false
    private val chk = object : Runnable {
        override fun run() {
            if (!slow && System.currentTimeMillis() - lastFix > 30000L) setRate(true)
            h.postDelayed(this, 20000L)
        }
    }
    /** Standing still: ask the GPS far less often. Moving again: back to a fix every two seconds. */
    private fun setRate(s: Boolean) {
        slow = s
        try {
            lm?.removeUpdates(ll)
            lm?.requestLocationUpdates(LocationManager.GPS_PROVIDER, if (s) 8000L else 2000L, if (s) 12f else 5f, ll, Looper.getMainLooper())
        } catch (e: Exception) { }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (started && running) return START_NOT_STICKY
        startError = ""
        try {
            val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(NotificationChannel("rw_drive", "Drive mode", NotificationManager.IMPORTANCE_LOW))
            val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
            val n = Notification.Builder(this, "rw_drive")
                .setContentTitle("RoadWave is running")
                .setContentText("Announcing with the screen off. Tap to open.")
                .setSmallIcon(android.R.drawable.ic_menu_mylocation)
                .setContentIntent(open)
                .setOngoing(true)
                .build()
            if (Build.VERSION.SDK_INT >= 29) startForeground(42, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
            else startForeground(42, n)

            val manager = getSystemService(LOCATION_SERVICE) as LocationManager
            if (!manager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                throw IllegalStateException("Turn on Location/GPS to use screen-off driving mode")
            }
            manager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 2000L, 5f, ll, Looper.getMainLooper())
            lm = manager
            lastFix = System.currentTimeMillis()
            started = true
            running = true
            h.postDelayed(chk, 20000L)
        } catch (e: Exception) {
            running = false
            started = false
            startError = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
            try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (_: Exception) { }
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        running = false
        h.removeCallbacksAndMessages(null)
        try { lm?.removeUpdates(ll) } catch (e: Exception) { }
        super.onDestroy()
    }
}
