package com.mau.hub.wear

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class AssistTest {
    @Test
    fun requestUsesAgentAndLanguageOnlyWhenSet() {
        val a = Assistant(0, "Nabu", "conversation.nabu", "select.nabu_language")
        val l = Assistant.request(a, "hola", "English", "c1")
        assertEquals("conversation/process", l.getString("type"))
        assertEquals("conversation.nabu", l.getString("agent_id"))
        assertEquals("en", l.getString("language"))
        assertEquals("c1", l.getString("conversation_id"))
        val d = Assistant.request(Assistant(1, "", "", ""), "hola", "English", null)
        assertFalse(d.has("agent_id")) // HA's default agent
        assertFalse(d.has("language"))
        assertFalse(d.has("conversation_id"))
        assertEquals("Asistente", Assistant(1, "", "", "").label)
        assertEquals("es", Assistant.language(null))
    }

    @Test
    fun replyText() {
        assertEquals("Hecho", Assistant.replyText(JSONObject("""{"response":{"speech":{"plain":{"speech":"Hecho"}}}}""")))
        assertEquals("", Assistant.replyText(null))
    }
}
