package za.co.maxtmedia.mobileremote.rfb

/** X11 key codes ("keysyms"), which is what VNC uses for keys. */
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
    const val PRINT = 0xff61
    const val SHIFT = 0xffe1
    const val CTRL = 0xffe3
    const val ALT = 0xffe9
    const val SUPER = 0xffeb
    const val F1 = 0xffbe
    const val POWER_OFF = 0x1008ff2a // XF86PowerOff

    fun f(n: Int) = F1 + (n - 1)

    /** The keysym for a typed character. */
    fun forChar(c: Int): Int = when (c) {
        '\n'.code, '\r'.code -> RETURN
        '\t'.code -> TAB
        '\b'.code -> BACKSPACE
        in 0x20..0x7e, in 0xa0..0xff -> c
        else -> 0x01000000 or c
    }
}
