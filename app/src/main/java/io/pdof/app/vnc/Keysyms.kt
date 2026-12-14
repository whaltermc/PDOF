package io.pdof.app.vnc

import android.view.KeyEvent

/**
 * Android key events to X11 keysyms, which is what RFB carries. Printable
 * ASCII maps to its own code point; everything else is a named keysym.
 */
object Keysyms {
    const val BACKSPACE = 0xff08
    const val TAB = 0xff09
    const val RETURN = 0xff0d
    const val ESCAPE = 0xff1b
    const val DELETE = 0xffff
    const val HOME = 0xff50
    const val LEFT = 0xff51
    const val UP = 0xff52
    const val RIGHT = 0xff53
    const val DOWN = 0xff54
    const val PAGE_UP = 0xff55
    const val PAGE_DOWN = 0xff56
    const val END = 0xff57
    const val INSERT = 0xff63
    const val SHIFT_L = 0xffe1
    const val CONTROL_L = 0xffe3
    const val ALT_L = 0xffe9
    const val SUPER_L = 0xffeb
    const val CAPS_LOCK = 0xffe5
    const val F1 = 0xffbe
    const val SPACE = 0x20

    /** Maps a KeyEvent keyCode to a keysym, or 0 for "send the unicode value". */
    fun forKeyCode(keyCode: Int): Int = when (keyCode) {
        KeyEvent.KEYCODE_DEL -> BACKSPACE
        KeyEvent.KEYCODE_FORWARD_DEL -> DELETE
        KeyEvent.KEYCODE_TAB -> TAB
        KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> RETURN
        KeyEvent.KEYCODE_ESCAPE -> ESCAPE
        KeyEvent.KEYCODE_DPAD_LEFT -> LEFT
        KeyEvent.KEYCODE_DPAD_UP -> UP
        KeyEvent.KEYCODE_DPAD_RIGHT -> RIGHT
        KeyEvent.KEYCODE_DPAD_DOWN -> DOWN
        KeyEvent.KEYCODE_MOVE_HOME -> HOME
        KeyEvent.KEYCODE_MOVE_END -> END
        KeyEvent.KEYCODE_PAGE_UP -> PAGE_UP
        KeyEvent.KEYCODE_PAGE_DOWN -> PAGE_DOWN
        KeyEvent.KEYCODE_INSERT -> INSERT
        KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.KEYCODE_SHIFT_RIGHT -> SHIFT_L
        KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_CTRL_RIGHT -> CONTROL_L
        KeyEvent.KEYCODE_ALT_LEFT, KeyEvent.KEYCODE_ALT_RIGHT -> ALT_L
        KeyEvent.KEYCODE_META_LEFT, KeyEvent.KEYCODE_META_RIGHT -> SUPER_L
        KeyEvent.KEYCODE_CAPS_LOCK -> CAPS_LOCK
        KeyEvent.KEYCODE_SPACE -> SPACE
        in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F12 -> F1 + (keyCode - KeyEvent.KEYCODE_F1)
        else -> 0
    }

    /**
     * For a character typed on a soft keyboard. Latin-1 is sent as its code
     * point; anything else uses the Unicode keysym range X11 defines.
     */
    fun forChar(c: Char): Int = when {
        c.code in 0x20..0xff -> c.code
        c == '\n' -> RETURN
        c == '\t' -> TAB
        c.code < 0x20 -> 0
        else -> 0x01000000 + c.code
    }

    /** Keysym for a KeyEvent that carries a printable character, else 0. */
    fun printable(event: KeyEvent): Int {
        val c = event.unicodeChar
        if (c == 0) return 0
        if (event.isCtrlPressed) {
            // Ctrl+letter in X11 is the letter's keysym with the modifier held.
            return if (c in 'a'.code..'z'.code || c in 'A'.code..'Z'.code) c else 0
        }
        return forChar(c.toChar())
    }
}
