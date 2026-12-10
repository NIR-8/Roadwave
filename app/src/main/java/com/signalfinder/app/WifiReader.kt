package com.signalfinder.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.wifi.ScanResult
import android.net.wifi.WifiManager
import android.os.Build
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Wi-Fi scanner for the Wi-Fi tab: the network you are connected to (live) and every network in range. Nothing leaves the phone. */
object WifiReader {

    fun safe(o: JSONObject): String = o.toString().replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")

    /** The connected network. Cheap and not rate-limited, so the page polls it about once a second to track a signal live. */
    fun info(ctx: Context): JSONObject {
        val r = JSONObject()
        try {
            val wm = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            r.put("enabled", wm.isWifiEnabled)
            @Suppress("DEPRECATION")
            val wi = wm.connectionInfo
            if (wi != null && wi.rssi > -127) {
                r.put("connected", true)
                var ssid = wi.ssid ?: ""
                if (ssid.length >= 2 && ssid.startsWith("\"") && ssid.endsWith("\"")) ssid = ssid.substring(1, ssid.length - 1)
                if (ssid == "<unknown ssid>") ssid = ""
                r.put("ssid", ssid)
                r.put("bssid", wi.bssid ?: "")
                r.put("rssi", wi.rssi)
                r.put("linkMbps", wi.linkSpeed)
                r.put("freq", wi.frequency)
                if (Build.VERSION.SDK_INT >= 29) {
                    r.put("txMbps", wi.txLinkSpeedMbps)
                    r.put("rxMbps", wi.rxLinkSpeedMbps)
                }
                if (Build.VERSION.SDK_INT >= 30) r.put("std", wi.wifiStandard)
            } else {
                r.put("connected", false)
            }
        } catch (e: Throwable) {
            r.put("connected", false)
        }
        return r
    }

    /** Asks Android for a fresh scan (it allows only a few per two minutes) and returns the newest results it has. */
    fun scan(ctx: Context): JSONObject {
        val r = JSONObject()
        val app = ctx.applicationContext
        val wm = app.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val on = wm.isWifiEnabled
        r.put("enabled", on)
        val arr = JSONArray()
        if (!on) {
            r.put("list", arr)
            return r
        }
        val latch = CountDownLatch(1)
        val rx = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, i: Intent?) { latch.countDown() }
        }
        var registered = false
        var started = false
        try {
            val f = IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION)
            if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(rx, f, Context.RECEIVER_NOT_EXPORTED)
            else app.registerReceiver(rx, f)
            registered = true
            @Suppress("DEPRECATION")
            started = wm.startScan()
            if (started) latch.await(5, TimeUnit.SECONDS)
        } catch (e: Throwable) { }
        if (registered) {
            try { app.unregisterReceiver(rx) } catch (e: Throwable) { }
        }
        r.put("started", started)
        try {
            val now = SystemClock.elapsedRealtime()
            val results: List<ScanResult> = wm.scanResults
            for (s in results) {
                val o = JSONObject()
                @Suppress("DEPRECATION")
                val ssid: String = s.SSID ?: ""
                o.put("ssid", ssid)
                o.put("bssid", s.BSSID ?: "")
                o.put("rssi", s.level)
                o.put("freq", s.frequency)
                o.put("cap", s.capabilities ?: "")
                o.put("width", s.channelWidth)
                o.put("age", ((now * 1000L - s.timestamp) / 1000L).toInt())
                if (Build.VERSION.SDK_INT >= 30) o.put("std", s.wifiStandard)
                arr.put(o)
            }
        } catch (e: SecurityException) {
            r.put("error", "permission")
        } catch (e: Throwable) {
            r.put("error", "fail")
        }
        r.put("list", arr)
        return r
    }
}
