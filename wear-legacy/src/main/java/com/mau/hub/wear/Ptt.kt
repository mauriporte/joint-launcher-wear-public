package com.mau.hub.wear

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.os.Vibrator
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.CircularProgressIndicator
import androidx.compose.material.Icon
import androidx.compose.material.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlin.math.abs

/**
 * Push-to-talk on the SW3: the watch records and streams the audio to phone-sw3, which runs [pipeline] over its own HA
 * socket and plays the spoken answer on the phone. The watch shows each step; with no phone the button is grey.
 * [onHeard] set: dictation only (Hablar): the phone turns the speech into text through HA and hands it back.
 */
class SwPtt(private val ctx: Context, startLang: String, private val pipeline: String, private val onHeard: ((String) -> Unit)? = null) {
    sealed interface State {
        data object Idle : State
        data class Listening(val seconds: Int) : State
        data object Thinking : State
        data class Answer(val text: String) : State
        data object NoPhone : State
        data class Failed(val why: String) : State
    }

    var state by mutableStateOf<State>(State.Idle)
    val lang = startLang
    var said by mutableStateOf<String?>(null)
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var recording = false
    @Volatile private var cancelled = false
    private val listener = Link.listen(ctx) { path, data -> if (path == PttWire.EVENT) PttWire.Event.of(data)?.let(::onEvent) }

    val listening get() = state is State.Listening
    val busy get() = state is State.Thinking
    val off get() = state == State.NoPhone

    fun t(es: String, en: String) = if (lang == "en") en else es

    init {
        Thread { if (!Link.phone(ctx)) main.post { state = State.NoPhone } }.start()
    }

    /** Starts recording and streaming (the caller has the mic permission). */
    fun start() {
        if (busy || listening) return // NoPhone too: a tap tries the phone again
        if (pipeline.isBlank()) { state = State.Failed(t("Falta el pipeline en config.json", "No pipeline in config.json")); return }
        said = null
        buzz()
        recording = true
        cancelled = false
        state = State.Listening(0)
        Thread(::stream, "ptt-mic").start()
    }

    fun send() {
        if (!listening) return
        buzz()
        recording = false // the mic thread closes the stream: that's the phone's end of audio
        state = State.Thinking
    }

    fun cancel() {
        cancelled = true
        recording = false
        Link.send(ctx, PttWire.CANCEL, ByteArray(0)) {}
        state = State.Idle
    }

    /** Called each second while listening; at HA's 30 s limit the question goes as it is. */
    fun tick(seconds: Int) {
        if (!listening) return
        if (seconds >= LIMIT_S) send() else state = State.Listening(seconds)
    }

    private fun onEvent(e: PttWire.Event) {
        e.said?.let { said = it }
        if (cancelled && e.state != "idle") return
        state = when (e.state) {
            "thinking" -> State.Thinking
            "heard" -> { onHeard?.invoke(e.text); State.Idle }
            "answer" -> State.Answer(e.text)
            "fail" -> State.Failed(e.text.ifBlank { t("Algo falló", "Something went wrong") })
            else -> State.Idle
        }
    }

    @SuppressLint("MissingPermission") // start() only runs once RECORD_AUDIO is granted
    private fun stream() {
        val s = Link.stream(ctx, PttWire.start(pipeline, onHeard != null))
        if (s == null) { recording = false; main.post { state = State.NoPhone }; return }
        val min = AudioRecord.getMinBufferSize(PttWire.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        // VOICE_RECOGNITION, never a call mode (that would pause the phone's music)
        val rec = runCatching {
            AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, PttWire.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, CHUNK * 4))
        }.getOrNull()?.takeIf { it.state == AudioRecord.STATE_INITIALIZED }
        if (rec == null) {
            s.close()
            recording = false
            main.post { state = State.Failed(t("No se pudo usar el micrófono", "Couldn't use the microphone")) }
            return
        }
        val buf = ByteArray(CHUNK)
        rec.startRecording()
        try {
            while (recording) {
                val n = rec.read(buf, 0, buf.size)
                if (n > 0) s.out.write(buf, 0, n)
            }
        } catch (e: Exception) {
            main.post { if (listening) state = State.Failed(t("Se cortó el enlace con el móvil", "Lost the link to the phone")) }
        } finally {
            rec.stop()
            rec.release()
            s.close()
        }
    }

    private fun buzz() {
        @Suppress("DEPRECATION") // VibrationEffect is API 26; the SW3 is 23
        runCatching { (ctx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator)?.vibrate(40) }
    }

    fun close() {
        if (listening) cancel()
        Link.unlisten(ctx, listener)
    }

    private companion object {
        const val CHUNK = 3200 // 100 ms of 16 kHz mono PCM
        const val LIMIT_S = 30
    }
}

private val PAccent = Color(0xFFE8650A)

/** PTT with the first assistant: tap to start and tap to send, or hold to talk and release to send; slide sideways while holding cancels. */
@Composable
fun PttScreen(ha: Ha, who: Assistant) {
    val ctx = LocalContext.current
    val p = remember { SwPtt(ctx.applicationContext, Assistant.language(ha.states[who.language]?.state), HaConfig.pttPipeline.ifBlank { who.pipeline }) }
    val mic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) p.start() else p.state = SwPtt.State.Failed(p.t("Sin permiso de micrófono", "No microphone permission"))
    }
    val begin = {
        if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) p.start()
        else mic.launch(Manifest.permission.RECORD_AUDIO)
    }
    // the mic only works while the screen is on, so it stays on here
    DisposableEffect(Unit) {
        val w = (ctx as? Activity)?.window
        w?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { w?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); p.close() }
    }
    LaunchedEffect(p.listening) {
        var s = 0
        while (p.listening) { delay(1000); p.tick(++s) }
    }
    val s = p.state
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        Text(
            when (s) {
                SwPtt.State.Idle -> p.t("Toca o mantén para hablar con ${who.label}", "Tap or hold to talk to ${who.label}")
                is SwPtt.State.Listening -> p.t("Escuchando…", "Listening…")
                SwPtt.State.Thinking -> p.t("Pensando…", "Thinking…")
                is SwPtt.State.Answer -> ""
                SwPtt.State.NoPhone -> p.t("Sin móvil conectado", "No phone connected") + "\n(${Link.why}) · " + p.t("toca para reintentar", "tap to retry")
                is SwPtt.State.Failed -> s.why
            },
            color = Color(0xFFC9CBD3), fontSize = 14.sp, textAlign = TextAlign.Center,
        )
        p.said?.takeIf { s !is SwPtt.State.Listening }?.let { Text("«$it»", color = Muted, fontSize = 12.sp, textAlign = TextAlign.Center) }
        if (s is SwPtt.State.Answer && s.text.isNotBlank()) Text(s.text, color = Color.White, fontSize = 14.sp, textAlign = TextAlign.Center)
        Spacer(Modifier.height(10.dp))
        if (p.busy) CircularProgressIndicator(color = PAccent, modifier = Modifier.size(72.dp))
        else PttButton(p, begin)
        if (s is SwPtt.State.Listening) {
            Spacer(Modifier.height(6.dp))
            Text("${30 - s.seconds} s · " + p.t("suelta o toca para enviar", "release or tap to send"), color = Muted, fontSize = 11.sp, textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun PttButton(p: SwPtt, begin: () -> Unit) {
    val pulse = rememberInfiniteTransition()
    val ring by pulse.animateFloat(1f, 1.25f, infiniteRepeatable(tween(700), RepeatMode.Reverse))
    val tint = if (p.off) Color(0xFF3A3A3C) else PAccent
    Box(contentAlignment = Alignment.Center) {
        if (p.listening) Box(Modifier.size(72.dp).scale(ring).clip(CircleShape).background(PAccent.copy(alpha = 0.3f)))
        Box(
            Modifier.size(72.dp).clip(CircleShape).background(tint).pointerInput(Unit) {
                // shortcut: 50 dp to cancel on the SW3's small square (the tablet uses ~120 dp)
                val cancelPx = 50.dp.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown()
                    if (p.busy) return@awaitEachGesture
                    val wasListening = p.listening
                    if (!wasListening) begin()
                    var held = false
                    while (true) {
                        val c = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                        if (!wasListening && abs(c.position.x - down.position.x) > cancelPx) { p.cancel(); return@awaitEachGesture }
                        if (!c.pressed) { held = c.uptimeMillis - down.uptimeMillis > 300; break }
                    }
                    if (wasListening || held) p.send()
                }
            },
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Filled.SmartToy, "PTT", tint = Color.Black, modifier = Modifier.size(38.dp)) }
    }
}
