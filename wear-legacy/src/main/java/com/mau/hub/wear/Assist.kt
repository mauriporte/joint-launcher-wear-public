package com.mau.hub.wear

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.CircularProgressIndicator
import androidx.compose.material.Icon
import androidx.compose.material.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * One HA assistant from config.json's "assistants" (the round app's format): a name, a conversation agent (blank =
 * HA's default), optionally a select whose state picks the language ("English..." -> en, anything else -> es) and the
 * assist [pipeline] that turns Hablar's speech into text.
 */
class Assistant(val slot: Int, name: String, val agent: String, val language: String, val pipeline: String = "") {
    val label = name.ifBlank { "Asistente" }

    companion object {
        /** «English…» → en, anything else (or unknown) → es. */
        fun language(state: String?) = if (state?.startsWith("English", ignoreCase = true) == true) "en" else "es"

        /** The WebSocket form of conversation/process, so it rides the phone's existing HA socket. */
        fun request(who: Assistant, text: String, languageState: String?, conversation: String?): JSONObject =
            JSONObject().put("type", "conversation/process").put("text", text)
                .apply { if (who.agent.isNotBlank()) put("agent_id", who.agent) }
                .apply { if (who.language.isNotBlank()) put("language", language(languageState)) }
                .apply { conversation?.let { put("conversation_id", it) } }

        fun replyText(result: JSONObject?): String =
            result?.optJSONObject("response")?.optJSONObject("speech")?.optJSONObject("plain")?.optString("speech").orEmpty()
    }
}

/** One line of the conversation shown on screen. */
class Turn(val mine: Boolean, val text: String)

private val Accent = Color(0xFFE8650A)

/** Hablar: the configured assistants side by side, like the round app's tile. */
@Composable
fun TalkPick(go: (String) -> Unit) = Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
    Text("Hablar", color = Muted, fontSize = 14.sp)
    Spacer(Modifier.height(12.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        HaConfig.assistants.forEachIndexed { i, who ->
            if (i > 0) Spacer(Modifier.width(18.dp))
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.clickable { go("talk/$i") }) {
                MicDisc(72)
                Spacer(Modifier.height(6.dp))
                Text(who.label, color = Color.White, fontSize = 14.sp)
            }
        }
    }
}

@Composable
private fun MicDisc(size: Int) = Box(
    Modifier.size(size.dp).clip(CircleShape).background(Color(0xFF1C1C1E)).border(1.dp, Outline, CircleShape),
    contentAlignment = Alignment.Center,
) { Icon(Icons.Filled.Mic, contentDescription = null, tint = Accent, modifier = Modifier.size((size * 0.45f).dp)) }

/**
 * A conversation with [who]: starts listening right away (AW 1.5 has no keyboard, so voice is the input), tap the mic
 * to send. The speech goes to the phone like push-to-talk and HA turns it into text with [Assistant.pipeline] (the
 * watch's own Google dictation needs Google through the phone and can fail), then the text goes to [who] through the
 * phone; the mic at the bottom asks again in the same conversation.
 */
@Composable
fun Talk(ha: Ha, who: Assistant) {
    val turns = remember(who) { mutableStateListOf<Turn>() }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val list = rememberLazyListState()
    val ctx = LocalContext.current
    val mic = remember(who) {
        SwPtt(ctx.applicationContext, Assistant.language(ha.states[who.language]?.state), who.pipeline) { said ->
            val heard = said.trim()
            if (heard.isEmpty()) return@SwPtt
            turns += Turn(true, heard)
            busy = true
            scope.launch {
                turns += Turn(false, ha.ask(who, heard) ?: "${who.label} no respondió")
                busy = false
            }
        }
    }
    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) mic.start() else turns += Turn(false, "Sin permiso de micrófono")
    }
    val ask = {
        if (mic.listening) mic.send()
        else if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) mic.start()
        else perm.launch(Manifest.permission.RECORD_AUDIO)
    }
    DisposableEffect(who) { onDispose { mic.close() } }
    LaunchedEffect(mic.listening) {
        var n = 0
        while (mic.listening) { delay(1000); mic.tick(++n) }
    }
    LaunchedEffect(who) { if (turns.isEmpty()) ask() }
    LaunchedEffect(turns.size, busy) { if (turns.isNotEmpty()) list.animateScrollToItem(turns.size) }
    LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        item { Text(who.label, color = Accent, fontSize = 14.sp, modifier = Modifier.padding(top = 10.dp)) }
        items(turns) { t ->
            Text(t.text, color = if (t.mine) Muted else Color.White, fontSize = if (t.mine) 13.sp else 15.sp,
                textAlign = if (t.mine) TextAlign.End else TextAlign.Start, modifier = Modifier.fillMaxWidth())
        }
        item {
            val st = mic.state
            if (busy || mic.busy) Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(color = Accent, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(if (busy) "${who.label} está pensando…" else "Escribiendo lo que dijiste…", color = Muted, fontSize = 12.sp)
            } else Column(horizontalAlignment = Alignment.CenterHorizontally) {
                when (st) {
                    is SwPtt.State.Listening -> Text("Escuchando… toca para enviar", color = Accent, fontSize = 12.sp)
                    is SwPtt.State.Failed -> Text(st.why, color = Muted, fontSize = 12.sp, textAlign = TextAlign.Center)
                    SwPtt.State.NoPhone -> Text("Sin móvil conectado (${Link.why})", color = Muted, fontSize = 12.sp, textAlign = TextAlign.Center)
                    else -> {}
                }
                Box(Modifier.clickable { ask() }.padding(top = 4.dp)) { MicDisc(56) }
            }
        }
    }
}
