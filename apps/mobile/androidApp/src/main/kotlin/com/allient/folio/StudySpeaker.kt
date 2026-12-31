package com.allient.folio

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener

/** Only a single subtitle crosses the bridge. No audio files or network fallback. */
internal class StudySpeaker(private val context: Context, private val result: (String, String) -> Unit) {
    companion object {
        fun clean(line: String): String = line.take(1200)
            .replace(Regex("""^\s*(?:主播\s*A|导师\s*B)\s*[:：]\s*"""), "")
            .replace(Regex("""\[\d{1,2}]|[*#\x60$]"""), "")
            .replace(Regex("""\s+"""), " ").trim()
    }

    private val handler = Handler(Looper.getMainLooper())
    private var engine: TextToSpeech? = null
    private var ready = false
    private var pending: (() -> Unit)? = null
    private var active = ""
    private var disposed = false

    private fun complete(id: String?, error: String = "") {
        handler.post {
            if (!disposed && active.isNotEmpty() && active == id) {
                active = ""
                result(id, error)
            }
        }
    }

    private val listener = object : UtteranceProgressListener() {
        override fun onStart(id: String?) = Unit
        override fun onDone(id: String?) = complete(id)
        @Deprecated("Legacy callback")
        override fun onError(id: String?) = complete(id, "离线朗读失败，请检查系统语音包")
    }

    fun play(ticket: String, line: String, tutor: Boolean, speed: Double) {
        if (disposed) return
        stop()
        active = ticket
        val text = clean(line)
        if (text.isBlank() || speed !in listOf(1.0, 1.25, 1.5)) {
            complete(ticket, "无效字幕或倍速")
            return
        }
        pending = {
            val tts = engine
            if (tts == null || !ready) complete(ticket, "未找到中文离线语音，请检查系统语音包")
            else runCatching {
                check(tts.setPitch(if (tutor) .89f else 1.12f) == TextToSpeech.SUCCESS)
                check(tts.setSpeechRate(speed.toFloat()) == TextToSpeech.SUCCESS)
                check(tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, ticket) == TextToSpeech.SUCCESS)
            }.onFailure { complete(ticket, "无法播放离线语音") }
        }
        if (engine == null) {
            engine = TextToSpeech(context) { status ->
                handler.post {
                    val tts = engine ?: return@post
                    ready = runCatching {
                        check(status == TextToSpeech.SUCCESS)
                        val voice = tts.voices.firstOrNull {
                            it.locale.language == "zh" && !it.isNetworkConnectionRequired &&
                                TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty()
                        } ?: error("offline voice missing")
                        check(tts.setVoice(voice) == TextToSpeech.SUCCESS)
                        check(tts.voice?.isNetworkConnectionRequired == false)
                        tts.setOnUtteranceProgressListener(listener) == TextToSpeech.SUCCESS
                    }.getOrDefault(false)
                    pending?.invoke()
                    pending = null
                    if (!ready) { tts.shutdown(); engine = null }
                }
            }
        } else if (ready) {
            pending?.invoke()
            pending = null
        }
    }

    fun stop() {
        active = ""
        pending = null
        engine?.stop()
    }

    fun close() {
        disposed = true
        stop()
        engine?.shutdown()
        engine = null
    }
}
