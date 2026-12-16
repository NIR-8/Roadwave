package com.signalfinder.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import android.telephony.CellIdentityNr
import android.telephony.CellInfo
import android.telephony.CellInfoCdma
import android.telephony.CellInfoGsm
import android.telephony.CellInfoLte
import android.telephony.CellInfoNr
import android.telephony.CellInfoWcdma
import android.telephony.CellSignalStrength
import android.telephony.CellSignalStrengthCdma
import android.telephony.CellSignalStrengthGsm
import android.telephony.CellSignalStrengthLte
import android.telephony.CellSignalStrengthNr
import android.telephony.CellSignalStrengthTdscdma
import android.telephony.CellSignalStrengthWcdma
import android.telephony.TelephonyManager
import org.json.JSONObject

/** Reads the real radio numbers (dBm, band, 2G to 5G, SA or NSA) for the Signal Finder screen. Nothing leaves the phone. */
object SignalReader {
    private const val NA = Int.MAX_VALUE

    private class Cell(val dbm: Int, val level: Int, val rank: Int, val tech: String, val rsrq: Int?, val sinr: Int?)

    fun read(ctx: Context): JSONObject {
        val r = JSONObject()
        var transport = "none"
        try {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val n = cm.activeNetwork
            if (n != null) {
                val nc = cm.getNetworkCapabilities(n)
                if (nc != null) {
                    transport = when {
                        nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
                        nc.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cell"
                        nc.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
                        else -> "other"
                    }
                }
            }
        } catch (e: Throwable) { }
        r.put("transport", transport)

        if (transport == "wifi") {
            try {
                val wm = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
                @Suppress("DEPRECATION")
                val wi = wm.connectionInfo
                if (wi != null && wi.rssi > -127) {
                    r.put("dbm", wi.rssi)
                    r.put("tech", "Wi-Fi")
                    r.put("source", "radio")
                }
            } catch (e: Throwable) { }
            return r
        }

        val tm = ctx.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
        if (tm != null) {
            try { r.put("operator", tm.networkOperatorName) } catch (e: Throwable) { }
            var infos: List<CellInfo>? = null
            try { infos = tm.allCellInfo } catch (e: Throwable) { }   // needs location permission
            val c = readCell(tm, infos)
            if (c != null) {
                r.put("dbm", c.dbm)
                r.put("tech", c.tech)
                r.put("level", c.level)
                r.put("source", "radio")
                if (c.rsrq != null) r.put("rsrq", c.rsrq)
                if (c.sinr != null) r.put("sinr", c.sinr)
                val band = bandFor(infos, c.tech)
                if (band != null) r.put("band", band)
                if (c.tech == "5G") r.put("mode", modeFor(tm, infos))
            }
        }
        return r
    }

    private fun readCell(tm: TelephonyManager, infos: List<CellInfo>?): Cell? {
        var best: Cell? = null
        // Prefer the registered serving cell. signalStrength.cellSignalStrengths may
        // also contain neighbour measurements and must not override the serving cell.
        if (infos != null) {
            for (ci in infos) {
                if (!ci.isRegistered) continue
                val c: CellSignalStrength? = when {
                    Build.VERSION.SDK_INT >= 29 && ci is CellInfoNr -> ci.cellSignalStrength
                    ci is CellInfoLte -> ci.cellSignalStrength
                    ci is CellInfoWcdma -> ci.cellSignalStrength
                    ci is CellInfoGsm -> ci.cellSignalStrength
                    ci is CellInfoCdma -> ci.cellSignalStrength
                    else -> null
                }
                if (c != null) best = better(best, c)
            }
        }
        // Fall back to the platform aggregate only when the serving-cell list is unavailable.
        if (best == null && Build.VERSION.SDK_INT >= 28) {
            try {
                val ss = tm.signalStrength
                if (ss != null) for (c in ss.cellSignalStrengths) best = better(best, c)
            } catch (e: Throwable) { }
        }
        return best
    }

    /** Keeps the highest generation with a valid reading (5G > 4G > 3G > 2G). */
    private fun better(cur: Cell?, c: CellSignalStrength): Cell? {
        var rank = 0
        var tech = ""
        var rsrq: Int? = null
        var sinr: Int? = null
        var dbm = c.dbm
        if (Build.VERSION.SDK_INT >= 29 && c is CellSignalStrengthNr) {
            rank = 5; tech = "5G"
            if (c.ssRsrp != NA) dbm = c.ssRsrp
            if (c.ssRsrq != NA) rsrq = c.ssRsrq
            if (c.ssSinr != NA) sinr = c.ssSinr
        } else if (c is CellSignalStrengthLte) {
            rank = 4; tech = "4G"
            if (c.rsrp != NA) dbm = c.rsrp
            if (c.rsrq != NA) rsrq = c.rsrq
            if (c.rssnr != NA) sinr = c.rssnr
        } else if (c is CellSignalStrengthWcdma || (Build.VERSION.SDK_INT >= 29 && c is CellSignalStrengthTdscdma)) {
            rank = 3; tech = "3G"
        } else if (c is CellSignalStrengthGsm || c is CellSignalStrengthCdma) {
            rank = 2; tech = "2G"
        } else {
            return cur
        }
        if (dbm == NA || dbm > -30 || dbm < -150) return cur   // invalid reading
        if (cur == null || rank > cur.rank || (rank == cur.rank && dbm > cur.dbm)) {
            return Cell(dbm, c.level, rank, tech, rsrq, sinr)
        }
        return cur
    }

    /** Band of the serving cell, like n28, n78 or B3 (Android 11 and newer). */
    private fun bandFor(infos: List<CellInfo>?, tech: String): String? {
        if (infos == null || Build.VERSION.SDK_INT < 30) return null
        var first: String? = null
        try {
            for (ci in infos) {
                var b: String? = null
                if (tech == "5G" && ci is CellInfoNr) {
                    val bs = (ci.cellIdentity as CellIdentityNr).bands
                    if (bs.isNotEmpty()) b = "n" + bs[0]
                } else if (tech == "4G" && ci is CellInfoLte) {
                    val bs = ci.cellIdentity.bands
                    if (bs.isNotEmpty()) b = "B" + bs[0]
                }
                if (b != null) {
                    if (ci.isRegistered) return b
                    if (first == null) first = b
                }
            }
        } catch (e: Throwable) { }
        return first
    }

    /** SA (standalone 5G) or NSA (5G on top of 4G). Exact when phone-state permission is granted. */
    private fun modeFor(tm: TelephonyManager, infos: List<CellInfo>?): String {
        var regNr = false
        var regLte = false
        if (infos != null) {
            for (ci in infos) {
                if (!ci.isRegistered) continue
                if (Build.VERSION.SDK_INT >= 29 && ci is CellInfoNr) regNr = true
                else if (ci is CellInfoLte) regLte = true
            }
        }
        // Registered cells are authoritative: an LTE anchor plus NR is NSA.
        if (regNr) return if (regLte) "NSA" else "SA"
        // NETWORK_TYPE_NR alone does not distinguish SA from NSA.
        try {
            if (tm.dataNetworkType == TelephonyManager.NETWORK_TYPE_NR) return "NR (mode unknown)"
            if (tm.dataNetworkType == TelephonyManager.NETWORK_TYPE_LTE) return "NSA"
        } catch (e: Throwable) { }
        return "NSA"
    }
}
