package com.github.tvbox.osc.mobile.ext.ssh

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class TerminalTranscriptTest {
    @Test fun replaysSplitUtf8AndVtSequencesWithoutDecodingPacketsSeparately() {
        val ring = TerminalTranscript(64)
        val input = "\u001b[31m红色\u001b[0m\r\n".toByteArray()
        for (offset in input.indices) ring.append(input, offset, 1)
        assertArrayEquals(input, ring.read(0))
        assertArrayEquals(input.copyOfRange(4, input.size), ring.read(4))
    }

    @Test fun anOverrunReturnsOnlyTheLatestHistoryAcrossWraps() {
        val ring = TerminalTranscript(5)
        val data = "ABCDEFGHIJ".toByteArray()
        ring.append(data, 0, 4)
        ring.append(data, 4, 4)
        assertEquals(3L, ring.first)
        assertArrayEquals("DEFGH".toByteArray(), ring.read(0))
        assertArrayEquals("DEF".toByteArray(), ring.read(0, 6))
        ring.append(data, 2, 7)
        assertEquals(15L, ring.end)
        assertArrayEquals("EFGHI".toByteArray(), ring.read(0))
        assertArrayEquals("HI".toByteArray(), ring.read(13))
        ring.reset()
        assertEquals(0L, ring.end)
        assertArrayEquals(byteArrayOf(), ring.read(0))
    }
}
