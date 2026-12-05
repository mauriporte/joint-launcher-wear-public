package com.mau.hub.wear.phone

import com.mau.hub.wear.PttWire
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class PttTest {
    @Test
    fun runGoesToTtsOrStopsAtStt() {
        val r = PttProto.runRequest(1, "pipe", "c1")
        assertEquals("tts", r.getString("end_stage"))
        assertEquals("pipe", r.getString("pipeline"))
        assertEquals("c1", r.getString("conversation_id"))
        assertEquals(16000, r.getJSONObject("input").getInt("sample_rate"))
        assertEquals("stt", PttProto.runRequest(1, "pipe", null, "stt").getString("end_stage"))
        assertFalse(PttProto.runRequest(1, "pipe", null).has("conversation_id"))
    }

    @Test
    fun replyTtsUrlAndFrames() {
        assertEquals("Hola", PttProto.replyText(JSONObject("""{"response":{"speech":{"plain":{"speech":"Hola"}}}}""")))
        assertEquals("http://h/api/tts_proxy/a.mp3", PttProto.ttsUrl(JSONObject("""{"data":{"tts_output":{"url":"/api/tts_proxy/a.mp3"}}}"""), "http://h/"))
        assertEquals(listOf<Byte>(7, 1, 2), PttProto.frame(7, byteArrayOf(1, 2, 3), 2).toList())
        assertEquals(listOf<Byte>(7), PttProto.frame(7).toList())
    }

    @Test
    fun startDataAndEventsRoundTrip() {
        assertEquals(true to "p1", PttWire.parseStart(PttWire.start("p1", true)))
        assertEquals(false to "p1", PttWire.parseStart(PttWire.start("p1", false)))
        val e = PttWire.Event("answer", "Hecho", "enciende la luz")
        assertEquals(e, PttWire.Event.of(e.json()))
        assertEquals(PttWire.Event("idle"), PttWire.Event.of(PttWire.Event("idle").json()))
        assertNull(PttWire.Event.of("nope".toByteArray()))
    }
}
