package com.mau.hub.wear

import org.json.JSONObject

/**
 * Push-to-talk between the SW3 and phone-sw3: the watch sends [START] (data: [start]), then raw 16 kHz mono PCM as
 * [AUDIO] messages, then [END] (= send). Messages, not a channel: the SW3's Play services 8.7 can't open a channel to
 * a current phone (openChannel times out, status 15). The phone runs the HA assist pipeline over its own HA socket,
 * plays the spoken answer and reports each step back on [EVENT].
 */
object PttWire {
    const val START = "/ptt/start"
    const val AUDIO = "/ptt/audio"
    const val END = "/ptt/end"
    /** PCM per [AUDIO] message: half a second, well under the Data Layer's message limit. */
    const val PART = 16000
    /** watch → phone: drop the run (slide-to-cancel). */
    const val CANCEL = "/ptt/cancel"
    /** phone → watch: one [Event] as JSON. */
    const val EVENT = "/ptt/event"
    const val SAMPLE_RATE = 16000
    private const val DICTATE = "stt:"

    /** [START]'s data: the pipeline to run; [dictate] = speech to text only (Hablar), answered with a "heard" [Event]. */
    fun start(pipeline: String, dictate: Boolean) = ((if (dictate) DICTATE else "") + pipeline).toByteArray()

    /** [START]'s data back as (dictate, pipeline). */
    fun parseStart(data: ByteArray): Pair<Boolean, String> = String(data).let { if (it.startsWith(DICTATE)) true to it.removePrefix(DICTATE) else false to it }

    /**
     * [state]: thinking (audio received, the assistant is working; [said] = what it heard) / heard ([text] = what was
     * said, dictation only) / answer ([text]) / idle / fail ([text] = why).
     */
    data class Event(val state: String, val text: String = "", val said: String? = null) {
        fun json(): ByteArray = JSONObject().put("state", state).put("text", text)
            .apply { said?.let { put("said", it) } }
            .toString().toByteArray()

        companion object {
            fun of(data: ByteArray): Event? = runCatching {
                val j = JSONObject(String(data))
                Event(j.getString("state"), j.optString("text"), if (j.isNull("said")) null else j.optString("said").ifBlank { null })
            }.getOrNull()
        }
    }
}
