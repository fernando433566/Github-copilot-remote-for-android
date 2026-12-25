package com.copilotremote.core.model

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtocolModelsTest {
    private val json = Json {
        ignoreUnknownKeys = true
        classDiscriminator = "type"
    }

    @Test
    fun roundTripSwitchAccountMessage() {
        val msg: ClientWsMessage = ClientWsMessage.SwitchAccount(
            sessionId = "sess-123",
            account = "bob",
        )
        val encoded = json.encodeToString(msg)
        assertTrue(encoded.contains("\"type\":\"switch_account\""))
        assertTrue(encoded.contains("\"session_id\":\"sess-123\""))
        val decoded = json.decodeFromString<ClientWsMessage>(encoded)
        assertEquals(msg, decoded)
    }

    @Test
    fun decodeServerAccountSwitched() {
        val raw = """
            {
              "type": "account_switched",
              "session_id": "abc",
              "account": "bob",
              "config_options": [
                {
                  "id": "mode",
                  "name": "Mode",
                  "category": "mode",
                  "current_value": "autopilot",
                  "options": [
                    {"value": "autopilot", "name": "Autopilot"}
                  ]
                }
              ]
            }
        """.trimIndent()
        val ev = json.decodeFromString<ServerWsEvent>(raw)
        assertTrue(ev is ServerWsEvent.AccountSwitched)
        val sw = ev as ServerWsEvent.AccountSwitched
        assertEquals("bob", sw.account)
        assertEquals(1, sw.configOptions.size)
    }
}
