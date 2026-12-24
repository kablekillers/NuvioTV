package com.nuvio.tv.ui.screens.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VoiceSearchInboxTest {
    @Test
    fun spokenSearchIsTakenOnceAndTrimmed() {
        VoiceSearchInbox.post("  spider man  ")
        assertEquals("spider man", VoiceSearchInbox.take())
        assertNull(VoiceSearchInbox.take())
    }

    @Test
    fun bareSearchButtonPostsBlank() {
        VoiceSearchInbox.post("")
        assertEquals("", VoiceSearchInbox.take())
        assertNull(VoiceSearchInbox.pending.value)
    }
}
