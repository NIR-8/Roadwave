package com.signalfinder.app

import android.content.Context
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import java.io.File
import java.io.FileInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** Disk cache for map tiles: each tile is downloaded once, reused for 30 days and served stale when offline. */
object TileCache {
    private const val MAX_BYTES = 120L * 1024 * 1024
    private const val FRESH_MS = 30L * 24 * 3600 * 1000
    private val rx = Regex("/\\d{1,2}/\\d{1,7}/\\d{1,7}(@2x)?\\.(png|jpe?g|webp)$")
    private val lock = Any()
    private var dir: File? = null
    private var bytes = -1L

    fun get(ctx: Context, r: WebResourceRequest): WebResourceResponse? {
        val u = r.url
        val path = u.path ?: return null
        if (r.method != "GET" || u.scheme != "https" || !rx.containsMatchIn(path)) return null
        val d = synchronized(lock) { dir ?: File(ctx.cacheDir, "tiles").also { it.mkdirs(); dir = it } }
        val key = MessageDigest.getInstance("SHA-1").digest(u.toString().toByteArray()).joinToString("") { "%02x".format(it) }
        val f = File(d, key)
        val mime = if (path.endsWith(".png")) "image/png" else if (path.endsWith(".webp")) "image/webp" else "image/jpeg"
        if (f.exists() && System.currentTimeMillis() - f.lastModified() < FRESH_MS) return resp(f, mime)
        try {
            val c = URL(u.toString()).openConnection() as HttpURLConnection
            c.connectTimeout = 6000
            c.readTimeout = 8000
            c.setRequestProperty("User-Agent", "RoadWave/2.1 (Android)")
            if (c.responseCode == 200) {
                val tmp = File(d, "$key.tmp")
                c.inputStream.use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
                tmp.renameTo(f)
                trim(d, f.length())
                return resp(f, mime)
            }
        } catch (e: Exception) { }
        return if (f.exists()) resp(f, mime) else null
    }

    private fun resp(f: File, mime: String) = WebResourceResponse(mime, null, 200, "OK",
        mapOf("Access-Control-Allow-Origin" to "*", "Cache-Control" to "max-age=86400"), FileInputStream(f))

    private fun trim(d: File, added: Long) {
        synchronized(lock) {
            if (bytes < 0) bytes = d.listFiles()?.sumOf { it.length() } ?: 0L else bytes += added
            if (bytes > MAX_BYTES) {
                val fs = d.listFiles()?.sortedBy { it.lastModified() } ?: return
                for (x in fs) { if (bytes <= MAX_BYTES * 8 / 10) break; val n = x.length(); if (x.delete()) bytes -= n }
            }
        }
    }
}
