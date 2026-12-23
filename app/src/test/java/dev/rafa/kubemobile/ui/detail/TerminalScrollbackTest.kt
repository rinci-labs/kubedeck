package dev.rafa.kubemobile.ui.detail

import org.junit.Assert.assertEquals
import org.junit.Test

class TerminalScrollbackTest {

    private fun shown(vararg chunks: String, limit: Int = 100): List<String> =
        TerminalScrollback(limit).apply { chunks.forEach(::append) }.lines()

    @Test
    fun `a prompt redrawn after a resize stays one prompt`() {
        assertEquals(listOf("/ # "), shown("/ # ", "\r/ # \u001b[J", "\r/ # \u001b[J"))
    }

    @Test
    fun `colours are dropped and the text stays`() {
        assertEquals(listOf("bin  etc", "/ # "), shown("\u001b[1;34mbin\u001b[m  \u001b[1;34metc\u001b[0m\r\n/ # "))
    }

    @Test
    fun `a sequence cut between chunks is still a sequence`() {
        assertEquals(listOf("ab"), shown("a\u001b", "[3", "1mb"))
    }

    @Test
    fun `a window title is not output`() {
        assertEquals(listOf("$ "), shown("\u001b]0;root@pod: /\u0007$ "))
        assertEquals(listOf("$ "), shown("\u001b]0;title\u001b\\$ "))
    }

    @Test
    fun `backspace and erase edit the line in place`() {
        assertEquals(listOf("$ lx"), shown("$ ls\bx"))
        assertEquals(listOf("$ l"), shown("$ ls\b\u001b[K"))
    }

    @Test
    fun `progress written over itself keeps the last value`() {
        assertEquals(listOf("100%", ""), shown(" 10%\r 55%\r100%\n"))
    }

    @Test
    fun `inserting and deleting within the line`() {
        assertEquals(listOf("abXcd"), shown("abcd\u001b[2D\u001b[1@X"))
        assertEquals(listOf("ad"), shown("abcd\u001b[3D\u001b[2P"))
    }

    @Test
    fun `clear empties the transcript`() {
        assertEquals(listOf("$ "), shown("one\ntwo\n\u001b[H\u001b[J$ "))
        assertEquals(listOf("$ "), shown("one\ntwo\n\u001b[H\u001b[2J\u001b[3J$ "))
    }

    @Test
    fun `a tab moves to the next stop without wiping what is there`() {
        assertEquals(listOf("ab      c"), shown("ab\tc"))
        assertEquals(listOf("abcdefghX"), shown("abcdefghi\r\tX"))
    }

    @Test
    fun `lines without a carriage return start at the left`() {
        assertEquals(listOf("one", "two", ""), shown("one\ntwo\n"))
    }

    @Test
    fun `the oldest lines go once the limit is reached`() {
        assertEquals(listOf("3", "4", ""), shown("1\n2\n3\n4\n", limit = 3))
    }

    @Test
    fun `an absurd column does not grow the line without end`() {
        assertEquals(1001, shown("\u001b[999999999Cx").single().length)
    }
}
