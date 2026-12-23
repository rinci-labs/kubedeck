package dev.rafa.kubemobile.ui.detail

/**
 * The text of a shell session as lines, with the control codes a line-based shell uses applied
 * instead of shown: carriage return, backspace, erasing, moving within the line, and `clear`.
 * Colours, titles and every other sequence are dropped.
 *
 * It is a transcript and not a screen: there is no moving up or down, so a program that draws a
 * full screen (`vim`, `top`) does not come out right.
 *
 * Not thread-safe; output arrives in arbitrary chunks and a sequence may be cut anywhere.
 */
internal class TerminalScrollback(private val limit: Int) {

    private enum class Mode { TEXT, ESCAPE, CSI, STRING, STRING_ESCAPE, CHARSET }

    /** Finished lines; the open one is [line]. */
    private val done = ArrayDeque<String>()
    private val line = StringBuilder()
    private var column = 0

    private var mode = Mode.TEXT
    private val parameters = StringBuilder()

    /** The cursor was just sent to the top left, which is how `clear` begins. */
    private var homed = false

    val isEmpty: Boolean get() = done.isEmpty() && line.isEmpty()

    /** True while nothing stands on the open line. */
    val opensLine: Boolean get() = line.isEmpty()

    fun lines(): List<String> = ArrayList<String>(done.size + 1).apply {
        addAll(done)
        add(line.toString())
    }

    fun append(chunk: String) {
        for (char in chunk) {
            when (mode) {
                Mode.TEXT -> text(char)
                Mode.ESCAPE -> escape(char)
                Mode.CSI -> if (char in '@'..'~') {
                    mode = Mode.TEXT
                    control(char)
                } else {
                    parameters.append(char)
                }
                // A window title and the like: runs to a bell or to ESC \.
                Mode.STRING -> if (char == BELL) mode = Mode.TEXT else if (char == ESC) mode = Mode.STRING_ESCAPE
                Mode.STRING_ESCAPE -> mode = if (char == '\\') Mode.TEXT else Mode.STRING
                Mode.CHARSET -> mode = Mode.TEXT
            }
        }
    }

    private fun text(char: Char) {
        when {
            char == '\n' -> newLine()
            char == '\r' -> column = 0
            char == '\b' -> if (column > 0) column--
            char == '\t' -> column = ((column / TAB + 1) * TAB).coerceAtMost(MAX_COLUMN)
            char == ESC -> mode = Mode.ESCAPE
            char < ' ' || char == DELETE -> Unit
            else -> put(char)
        }
    }

    private fun put(char: Char) {
        homed = false
        while (line.length < column) line.append(' ')
        if (column < line.length) line.setCharAt(column, char) else line.append(char)
        column++
    }

    private fun newLine() {
        homed = false
        done.addLast(line.toString())
        line.setLength(0)
        column = 0
        while (done.size >= limit) done.removeFirst()
    }

    private fun escape(char: Char) {
        mode = when (char) {
            '[' -> Mode.CSI.also { parameters.setLength(0) }
            ']', 'P', '^', '_' -> Mode.STRING
            '(', ')', '*', '+', '#', '%', ' ' -> Mode.CHARSET
            else -> Mode.TEXT
        }
    }

    private fun control(final: Char) {
        val first = parameters.takeWhile { it.isDigit() }.toString().toIntOrNull()
        val count = (first ?: 1).coerceIn(1, MAX_COLUMN)
        when (final) {
            'C' -> column = (column + count).coerceAtMost(MAX_COLUMN)
            'D' -> column = (column - count).coerceAtLeast(0)
            'G' -> column = count - 1
            'H', 'f' -> homed = parameters.all { it == '1' || it == ';' }
            'K' -> eraseLine(first ?: 0)
            'J' -> if (homed || first == 2 || first == 3) clear() else if (first == null || first == 0) eraseLine(0)
            'P' -> if (column < line.length) line.delete(column, (column + count).coerceAtMost(line.length))
            '@' -> if (column < line.length) line.insert(column, " ".repeat(count))
        }
    }

    private fun eraseLine(how: Int) {
        when (how) {
            0 -> if (column < line.length) line.setLength(column)
            1 -> for (index in 0..column.coerceAtMost(line.length - 1)) line.setCharAt(index, ' ')
            2 -> line.setLength(0)
        }
    }

    private fun clear() {
        done.clear()
        line.setLength(0)
        column = 0
        homed = false
    }

    private companion object {
        const val ESC = '\u001b'
        const val BELL = '\u0007'
        const val DELETE = '\u007f'
        const val TAB = 8

        /** Far wider than any phone; keeps a bogus column from padding a line without end. */
        const val MAX_COLUMN = 1000
    }
}
