package com.varun.obsidian.core.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import org.json.JSONException

class DataResultTest {

    @Test
    fun `fromException maps network failures to NetworkError`() {
        val result = DataResult.fromException<List<String>>(UnknownHostException("no dns"))
        assertTrue(result is DataResult.NetworkError)
        assertEquals("Network unavailable", result.userMessage)
    }

    @Test
    fun `fromException maps timeouts to Timeout`() {
        val result = DataResult.fromException<List<String>>(SocketTimeoutException("slow"))
        assertTrue(result is DataResult.Timeout)
    }

    @Test
    fun `fromException maps json failures to ParseError`() {
        val result = DataResult.fromException<List<String>>(JSONException("broken"))
        assertTrue(result is DataResult.ParseError)
    }

    @Test
    fun `fromException maps generic failures to UnknownError with safe message`() {
        val result = DataResult.fromException<List<String>>(IllegalStateException("internal detail"))
        assertTrue(result is DataResult.UnknownError)
        assertEquals("Something went wrong", result.userMessage)
    }

    @Test
    fun `success and empty expose no user message`() {
        assertNull(DataResult.Success("ok").userMessage)
        assertTrue(DataResult.Empty().userMessage == "Nothing found")
    }

    @Test
    fun `partial success counts as recoverable`() {
        val partial: DataResult<String> = DataResult.PartialSuccess("value", failedCount = 2, reason = "Some entries skipped")
        assertTrue(partial.isRecoverableSuccess)
        assertEquals("Some entries skipped", partial.userMessage)
    }
}
