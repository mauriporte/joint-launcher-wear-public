package com.mau.hub.wear.phone

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import com.google.android.gms.wearable.Wearable
import com.mau.hub.wear.PttWire
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** The pure bits of the SW3's push-to-talk on the phone, unit-tested. */
object PttProto {
    /** The pipeline from speech to [endStage]: "tts" for push-to-talk (the phone speaks the answer), "stt" for dictation. */
    fun runRequest(id: Int, pipeline: String, conversationId: String?, endStage: String = "tts"): JSONObject =
        JSONObject().put("id", id).put("type", "assist_pipeline/run")
            .put("start_stage", "stt").put("end_stage", endStage).put("pipeline", pipeline)
            .put("input", JSONObject().put("sample_rate", PttWire.SAMPLE_RATE))
            .apply { conversationId?.let { put("conversation_id", it) } }

    fun replyText(intentOutput: JSONObject?): String =
        intentOutput?.optJSONObject("response")?.optJSONObject("speech")?.optJSONObject("plain")?.optString("speech").orEmpty()

    fun ttsUrl(event: JSONObject, base: String): String? =
        event.optJSONObject("data")?.optJSONObject("tts_output")?.optString("url")?.ifBlank { null }
            ?.let { if (it.startsWith("http")) it else base.trimEnd('/') + "/" + it.trimStart('/') }

    fun handlerId(event: JSONObject): Int? =
        event.optJSONObject("data")?.optJSONObject("runner_data")?.takeIf { it.has("stt_binary_handler_id") }?.optInt("stt_binary_handler_id")

    /** One binary frame: the handler byte, then raw PCM (the byte alone ends the audio). */
    fun frame(handler: Int, pcm: ByteArray = ByteArray(0), length: Int = pcm.size): ByteArray =
        ByteArray(length + 1).also { it[0] = handler.toByte(); System.arraycopy(pcm, 0, it, 1, length) }
}

/** Plays [url] on this phone and waits for the end. */
private fun playHere(ctx: Context, url: String) {
    val done = CountDownLatch(1)
    val p = runCatching {
        MediaPlayer().apply {
            setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            setDataSource(ctx, Uri.parse(url))
            setOnCompletionListener { done.countDown() }
            setOnErrorListener { _, _, _ -> done.countDown(); true }
            prepare()
            start()
        }
    }.getOrNull() ?: return
    done.await(60, TimeUnit.SECONDS)
    runCatching { p.release() }
}

/** One SW3 question at a time. */
object Ptt {
    @Volatile private var run: PttRun? = null

    fun start(ctx: Context, node: String, data: ByteArray) {
        run?.cancel()
        val (dictate, pipeline) = PttWire.parseStart(data)
        run = PttRun(ctx.applicationContext, node, pipeline, dictate).also { it.start() }
    }

    fun audio(pcm: ByteArray) { run?.feed(pcm) }

    fun end() { run?.feed(PttRun.END) }

    fun cancel() {
        run?.cancel()
        run = null
    }

    /** A conversation continues for 10 minutes after the last reply. */
    @Volatile var conversation: Pair<String, Long>? = null
}

/**
 * The SW3's question: the watch's PCM messages go to [pipeline] over this phone's own HA socket (the token stays
 * here), the answer plays on this phone, and the watch is told each step.
 * [dictate]: Hablar's speech to text only (end_stage stt, no conversation): the watch gets "heard".
 */
class PttRun(private val ctx: Context, private val node: String, private val pipeline: String, private val dictate: Boolean = false) {
    private val audio = LinkedBlockingQueue<ByteArray>()
    private val http = OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(150, TimeUnit.SECONDS).pingInterval(20, TimeUnit.SECONDS).build()
    private val lock = Object()
    private var ws: WebSocket? = null
    private var handler: Int? = null
    private val waiting = ArrayList<ByteArray>()
    private var ended = false
    @Volatile private var finished = false
    private var base = ""
    private var heard: String? = null
    private var answer: String? = null

    fun start() = Thread(::run, "ptt-sw3").start()

    fun cancel() {
        finished = true
        ws?.close(1000, null)
        audio.put(END)
    }

    fun feed(pcm: ByteArray) = audio.put(pcm)

    private fun run() {
        val (url, token) = Setup.creds(ctx) ?: return fail("Falta el token en el móvil")
        if (pipeline.isBlank()) return fail("Falta el pipeline en config.json")
        base = url
        val conv = Ptt.conversation?.takeIf { System.currentTimeMillis() - it.second < 10 * 60_000 }?.first
        ws = http.newWebSocket(Request.Builder().url(base.trimEnd('/').replaceFirst("http", "ws") + "/api/websocket").build(), object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                val m = runCatching { JSONObject(text) }.getOrNull() ?: return
                when (m.optString("type")) {
                    "auth_required" -> webSocket.send(JSONObject().put("type", "auth").put("access_token", token).toString())
                    "auth_invalid" -> fail("Token inválido")
                    "auth_ok" -> webSocket.send((if (dictate) PttProto.runRequest(1, pipeline, null, "stt") else PttProto.runRequest(1, pipeline, conv)).toString())
                    "result" -> if (!m.optBoolean("success")) fail(m.optJSONObject("error")?.optString("message") ?: "HA no aceptó la petición")
                    "event" -> m.optJSONObject("event")?.let { onEvent(webSocket, it) }
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = fail("Sin conexión con HA")
        })
        pump()
    }

    /** Watch audio → HA frames; [END] (the watch's /ptt/end) is the end of the question. */
    private fun pump() {
        while (!finished) {
            val pcm = audio.poll(40, TimeUnit.SECONDS) ?: return fail("Sin audio del reloj")
            if (pcm === END) break
            // HA's frames stay at 100 ms
            for (off in pcm.indices step 3200) {
                val n = minOf(3200, pcm.size - off)
                val part = pcm.copyOfRange(off, off + n)
                synchronized(lock) {
                    val h = handler
                    if (h == null) waiting += PttProto.frame(PENDING, part, n) else ws?.send(PttProto.frame(h, part, n).toByteString())
                }
            }
        }
        if (finished) return
        synchronized(lock) {
            ended = true
            handler?.let { ws?.send(PttProto.frame(it).toByteString()) } // else run-start sends it
        }
        toWatch(PttWire.Event("thinking"))
    }

    private fun onEvent(sock: WebSocket, e: JSONObject) {
        if (finished) return
        val data = e.optJSONObject("data")
        when (e.optString("type")) {
            "run-start" -> synchronized(lock) {
                val h = PttProto.handlerId(e) ?: return fail("HA no abrió el micrófono")
                handler = h
                waiting.forEach { it[0] = h.toByte(); sock.send(it.toByteString()) }
                waiting.clear()
                if (ended) sock.send(PttProto.frame(h).toByteString())
            }
            "stt-end" -> data?.optJSONObject("stt_output")?.optString("text")?.let {
                if (dictate) { finished = true; sock.close(1000, null); toWatch(PttWire.Event("heard", it)); return }
                heard = it
                toWatch(PttWire.Event("thinking", said = it))
            }
            "intent-end" -> {
                val out = data?.optJSONObject("intent_output")
                out?.optString("conversation_id")?.ifBlank { null }?.let { Ptt.conversation = it to System.currentTimeMillis() }
                answer = PttProto.replyText(out) // wait for tts-end's audio
            }
            "tts-end" -> done(PttProto.ttsUrl(e, base))
            "error" -> fail(if (dictate) "No te entendí" else data?.optString("message")?.ifBlank { null } ?: "No te entendí")
            "run-end" -> {
                if (answer != null && !finished) done(null) // no TTS came: the text at least
                sock.close(1000, null)
            }
        }
    }

    private fun done(audioUrl: String?) {
        if (finished) return
        finished = true
        ws?.close(1000, null)
        val text = answer.orEmpty()
        toWatch(if (text.isBlank()) PttWire.Event("idle") else PttWire.Event("answer", text, heard))
        if (audioUrl != null) playHere(ctx, audioUrl)
    }

    private fun fail(why: String) {
        if (finished) return
        finished = true
        ws?.close(1000, null)
        toWatch(PttWire.Event("fail", why))
    }

    private fun toWatch(e: PttWire.Event) {
        Wearable.getMessageClient(ctx).sendMessage(node, PttWire.EVENT, e.json())
    }

    companion object {
        /** [feed] this to end the question (the watch's /ptt/end). */
        val END = ByteArray(0)

        /** Placeholder first byte for audio recorded before run-start hands out the real one. */
        private const val PENDING = 0
    }
}
