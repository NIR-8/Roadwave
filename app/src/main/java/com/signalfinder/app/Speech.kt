package com.signalfinder.app

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * The one voice used by navigation, the radio and call/message announcements.
 * It speaks a sentence at a time with short pauses and tiny changes in speed and pitch,
 * so it sounds like a person reading rather than a machine reading a block of text.
 */
object Speech {
    private class Item(val text: String, val flush: Boolean, val rate: Float, val pitch: Float, val pauseMs: Int)
    private class Piece(val text: String, val pauseAfter: Int)

    private var tts: TextToSpeech? = null
    private var ctx: Context? = null
    private var ready = false
    private val pending = ArrayList<Item>()
    private var focus: AudioFocusRequest? = null
    private val rnd = java.util.Random()
    private val attrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()

    @Synchronized
    fun init(c: Context) {
        if (tts != null) return
        val app = c.applicationContext
        ctx = app
        tts = TextToSpeech(app) { st ->
            synchronized(this) {
                val t = tts
                if (st == TextToSpeech.SUCCESS && t != null) {
                    var r = t.setLanguage(Locale("en", "IN"))
                    if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) r = t.setLanguage(Locale.US)
                    t.setAudioAttributes(attrs)
                    t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(id: String?) { }
                        override fun onDone(id: String?) { if (id != null && id.endsWith("_e")) release() }
                        @Deprecated("Deprecated in Java")
                        override fun onError(id: String?) { release() }
                    })
                    applyVoice(t)
                    ready = true
                    for (p in pending) run(p)
                    pending.clear()
                }
            }
        }
    }

    @Synchronized
    fun say(c: Context, text: String, flush: Boolean = false, rate: Float = 1.0f, pitch: Float = 1.0f, pauseMs: Int = 300) {
        if (text.isBlank()) return
        init(c)
        val it = Item(text, flush, rate, pitch, pauseMs)
        if (ready) run(it) else pending.add(it)
    }

    @Synchronized
    fun stop() {
        try { tts?.stop() } catch (e: Exception) { }
        release()
    }

    /** English voices installed on the phone, for the voice picker. */
    @Synchronized
    fun voicesJson(): String {
        val out = JSONArray()
        val t = tts
        if (t != null && ready) {
            try {
                val chosen = prefs()?.getString("voice", null)
                val auto = best(t)
                for (v in t.voices) {
                    if (v.locale.language != "en") continue
                    if (v.features != null && v.features.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)) continue
                    val o = JSONObject()
                    o.put("name", v.name)
                    o.put("lang", v.locale.toLanguageTag())
                    o.put("quality", v.quality)
                    o.put("net", v.isNetworkConnectionRequired)
                    o.put("active", if (chosen != null) chosen == v.name else (auto != null && auto.name == v.name))
                    out.put(o)
                }
            } catch (e: Exception) { }
        }
        val r = JSONObject()
        r.put("list", out)
        r.put("chosen", prefs()?.getString("voice", "") ?: "")
        return r.toString()
    }

    @Synchronized
    fun setVoice(name: String) {
        prefs()?.edit()?.putString("voice", if (name.isBlank()) null else name)?.apply()
        val t = tts ?: return
        if (ready) applyVoice(t)
    }

    private fun prefs() = ctx?.let { Ann.prefs(it) }

    private fun best(t: TextToSpeech): android.speech.tts.Voice? {
        return try {
            t.voices
                .filter { it.locale.language == "en" && !(it.features != null && it.features.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)) }
                .maxWithOrNull(compareBy<android.speech.tts.Voice>(
                    { if (it.locale.country == "IN") 1 else 0 },
                    { if (it.isNetworkConnectionRequired) 0 else 1 },
                    { it.quality },
                    { -it.latency }
                ))
        } catch (e: Exception) { null }
    }

    private fun applyVoice(t: TextToSpeech) {
        try {
            val chosen = prefs()?.getString("voice", null)
            val v = if (chosen != null) t.voices.firstOrNull { it.name == chosen } else null
            val pick = v ?: best(t)
            if (pick != null) t.setVoice(pick)
        } catch (e: Exception) { }
    }

    private fun run(i: Item) {
        val t = tts ?: return
        val app = ctx ?: return
        try {
            val am = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            if (focus == null) focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(attrs).build()
            am.requestAudioFocus(focus!!)
        } catch (e: Exception) { }
        val pieces = split(tidy(i.text), i.pauseMs)
        if (pieces.isEmpty()) return
        val base = if (i.rate in 0.5f..2.0f) i.rate else 1.0f
        val bp = if (i.pitch in 0.7f..1.4f) i.pitch else 1.0f
        val stamp = "u" + System.nanoTime()
        var mode = if (i.flush) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
        for ((n, p) in pieces.withIndex()) {
            val last = n == pieces.size - 1
            // a little natural variation, and a gentle fall in pitch at the end of what is being said
            val rate = base * (0.975f + rnd.nextFloat() * 0.05f)
            val pitch = bp * (if (last) 0.97f else 0.99f + rnd.nextFloat() * 0.03f)
            try { t.setSpeechRate(rate); t.setPitch(pitch) } catch (e: Exception) { }
            t.speak(p.text, mode, null, if (last) stamp + "_e" else stamp + "_" + n)
            mode = TextToSpeech.QUEUE_ADD
            if (!last && p.pauseAfter > 0) t.playSilentUtterance(p.pauseAfter.toLong(), TextToSpeech.QUEUE_ADD, stamp + "_s" + n)
        }
    }

    private fun release() {
        val f = focus ?: return
        focus = null
        try {
            val app = ctx ?: return
            (app.getSystemService(Context.AUDIO_SERVICE) as AudioManager).abandonAudioFocusRequest(f)
        } catch (e: Exception) { }
    }

    /** Remove things a voice would read out loud badly: emoji, bullets, units and stray symbols. */
    private fun tidy(s: String): String {
        return s
            .replace(Regex("[\\p{So}\\p{Cs}\\p{Cn}]"), " ")
            .replace("km/h", "kilometres per hour").replace("mph", "miles per hour")
            .replace("&", " and ").replace("·", ", ").replace("|", ", ").replace(" – ", ", ").replace(" - ", ", ")
            .replace(Regex("\\s+"), " ").trim()
    }

    /** Split into sentences, and break very long ones at a comma, so each piece is easy to say in one breath. */
    private fun split(text: String, pauseMs: Int): List<Piece> {
        val out = ArrayList<Piece>()
        val sentences = text.split(Regex("(?<=[.!?])\\s+")).map { it.trim() }.filter { it.isNotEmpty() }
        val merged = ArrayList<String>()
        for (s in sentences) {
            if (merged.isNotEmpty() && merged[merged.size - 1].length < 18) merged[merged.size - 1] = merged[merged.size - 1] + " " + s
            else merged.add(s)
        }
        for (s in merged) {
            var rest = s
            while (rest.length > 170) {
                val cut = rest.lastIndexOf(", ", 130)
                if (cut < 40) break
                out.add(Piece(rest.substring(0, cut + 1), pauseMs / 2))
                rest = rest.substring(cut + 2)
            }
            out.add(Piece(rest, pauseMs))
        }
        return out
    }
}
