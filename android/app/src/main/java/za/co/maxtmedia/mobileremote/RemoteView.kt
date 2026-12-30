package za.co.maxtmedia.mobileremote

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.text.InputType
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import za.co.maxtmedia.mobileremote.rfb.Keysyms
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

enum class MouseMode { TOUCHPAD, DIRECT }

/**
 * Shows the remote desktop and turns finger gestures into mouse actions.
 *
 * Touchpad: drag moves the pointer, tap clicks, tap-then-drag or long-press drags,
 *           two-finger tap right-clicks, two-finger drag scrolls, pinch zooms.
 * Direct:   tap clicks where you tapped, drag drags there, long-press right-clicks,
 *           two-finger drag scrolls, pinch zooms.
 *
 * Also receives typing from the phone keyboard.
 */
@SuppressLint("ViewConstructor")
class RemoteView(context: Context, private val session: Session) : View(context) {

    var mode = MouseMode.TOUCHPAD

    // Picture placement: screen = desktop * scale + offset
    private var scale = 1f
    private var offX = 0f
    private var offY = 0f
    private var fitted = true

    /** Told whenever the picture moves or changes size, so the video underneath can follow. */
    var onPlaced: (() -> Unit)? = null

    /** Fills [m] with where the desktop goes, for a view of our size whose content is stretched to fill it. */
    fun placement(m: Matrix) {
        if (width == 0 || height == 0 || session.width == 0) return
        m.setScale(session.width * scale / width, session.height * scale / height)
        m.postTranslate(offX, offY)
    }

    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val cursorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 3f; color = 0xFFE8590C.toInt()
    }
    private val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val density = resources.displayMetrics.density

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        keepScreenOn = true
        session.onUpdate = {
            if (fitted) fit() else clamp()
            invalidate()
        }
    }

    // ---------- drawing ----------

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        if (fitted) fit() else clamp()
        if (mode == MouseMode.TOUCHPAD) follow()
    }

    override fun onDraw(canvas: Canvas) {
        // While video is playing, the VideoView underneath shows the desktop: leave it uncovered.
        if (!session.videoShowing) drawPicture(canvas)
        // A ring around the pointer in touchpad mode, so it's easy to find on a small screen.
        if (mode == MouseMode.TOUCHPAD) {
            val (sx, sy) = toScreen(session.pointerX, session.pointerY)
            canvas.drawCircle(sx, sy, 14f * density, cursorPaint)
        }
    }

    private fun drawPicture(canvas: Canvas) {
        canvas.drawColor(Color.BLACK)
        synchronized(session.lock) {
            val bmp = session.bitmap ?: return
            canvas.save()
            canvas.translate(offX, offY)
            canvas.scale(scale, scale)
            canvas.drawBitmap(bmp, 0f, 0f, paint)
            canvas.restore()
        }
    }

    /** The scale that shows the whole desktop. */
    private fun fitScale(): Float {
        if (session.width == 0 || width == 0) return 1f
        return min(width.toFloat() / session.width, height.toFloat() / session.height)
    }

    /**
     * The scale to start at. Normally the whole desktop; but when the space is very short
     * (landscape with the keyboard up) the whole desktop would be a thin strip, so fill the
     * width instead and follow the pointer.
     */
    private fun autoScale(): Float {
        if (session.width == 0 || width == 0) return 1f
        val byWidth = width.toFloat() / session.width
        val byHeight = height.toFloat() / session.height
        return if (byHeight < byWidth * 0.5f) byWidth else min(byWidth, byHeight)
    }

    fun fit() {
        fitted = true
        scale = autoScale()
        if (scale > fitScale()) centreOnPointer() else clamp()
        invalidate()
    }

    private fun centreOnPointer() {
        offX = width / 2f - session.pointerX * scale
        offY = height / 2f - session.pointerY * scale
        clamp()
    }

    /** Keeps the picture on screen, centred when it is smaller than the view. */
    private fun clamp() {
        place()
        onPlaced?.invoke()
    }

    private fun place() {
        val cw = session.width * scale; val ch = session.height * scale
        offX = if (cw <= width) (width - cw) / 2 else offX.coerceIn(width - cw, 0f)
        offY = if (ch <= height) (height - ch) / 2 else offY.coerceIn(height - ch, 0f)
    }

    private fun toScreen(x: Float, y: Float) = Pair(x * scale + offX, y * scale + offY)
    private fun toDesktopX(sx: Float) = (sx - offX) / scale
    private fun toDesktopY(sy: Float) = (sy - offY) / scale

    /** When zoomed in, slide the view so the pointer stays visible. */
    private fun follow() {
        val (sx, sy) = toScreen(session.pointerX, session.pointerY)
        val m = 48 * density
        if (sx < m) offX += m - sx
        if (sx > width - m) offX -= sx - (width - m)
        if (sy < m) offY += m - sy
        if (sy > height - m) offY -= sy - (height - m)
        clamp()
    }

    // ---------- touch ----------

    private enum class G { NONE, ONE, TWO_PENDING, SCROLL, PINCH, DONE }
    private var g = G.NONE
    private var downX = 0f; private var downY = 0f
    private var lastX = 0f; private var lastY = 0f
    private var lastT = 0L
    private var downT = 0L
    private var moved = false
    private var maxFingers = 0
    private var longPressed = false
    private var dragging = false
    private var lastTapUp = 0L
    private var lastTapX = 0f; private var lastTapY = 0f
    private var startSpan = 0f; private var startFx = 0f; private var startFy = 0f
    private var startScale = 1f; private var anchorX = 0f; private var anchorY = 0f
    private var scrollAccX = 0f; private var scrollAccY = 0f
    private var lastFx = 0f; private var lastFy = 0f
    private var twoDownT = 0L

    private val longPress = Runnable {
        if (g != G.ONE || moved) return@Runnable
        longPressed = true
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        if (mode == MouseMode.TOUCHPAD) {
            dragging = true
            session.press(Session.LEFT)
        } else {
            session.moveTo(toDesktopX(downX), toDesktopY(downY))
            session.click(Session.RIGHT)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!hasFocus()) requestFocus()
                g = G.ONE
                downX = e.x; downY = e.y; lastX = e.x; lastY = e.y
                downT = e.eventTime; lastT = e.eventTime
                moved = false; longPressed = false; maxFingers = 1
                postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
                // Touchpad: tap, then touch again and drag = hold the button down.
                if (mode == MouseMode.TOUCHPAD && e.eventTime - lastTapUp < 280 &&
                    hypot(e.x - lastTapX, e.y - lastTapY) < 60 * density
                ) {
                    removeCallbacks(longPress)
                    dragging = true
                    session.press(Session.LEFT)
                }
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                maxFingers = max(maxFingers, e.pointerCount)
                removeCallbacks(longPress)
                if (dragging) { session.release(Session.LEFT); dragging = false }
                if (e.pointerCount == 2 && (g == G.ONE)) {
                    g = G.TWO_PENDING
                    twoDownT = e.eventTime
                    startSpan = span(e)
                    startFx = focusX(e); startFy = focusY(e)
                    lastFx = startFx; lastFy = startFy
                    scrollAccX = 0f; scrollAccY = 0f
                } else if (e.pointerCount > 2) {
                    g = G.DONE
                }
            }

            MotionEvent.ACTION_MOVE -> when (g) {
                G.ONE -> oneFingerMove(e)
                G.TWO_PENDING, G.SCROLL, G.PINCH -> if (e.pointerCount >= 2) twoFingerMove(e)
                else -> {}
            }

            MotionEvent.ACTION_POINTER_UP -> {
                if (g == G.TWO_PENDING && maxFingers == 2 && e.eventTime - twoDownT < 300) {
                    // Two-finger tap = right click
                    if (mode == MouseMode.DIRECT) session.moveTo(toDesktopX(startFx), toDesktopY(startFy))
                    session.click(Session.RIGHT)
                    performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                }
                g = G.DONE
            }

            MotionEvent.ACTION_UP -> {
                removeCallbacks(longPress)
                if (g == G.ONE) {
                    if (dragging) {
                        session.release(Session.LEFT)
                        dragging = false
                    } else if (!moved && !longPressed) {
                        if (mode == MouseMode.DIRECT) session.moveTo(toDesktopX(e.x), toDesktopY(e.y))
                        session.click(Session.LEFT)
                        lastTapUp = e.eventTime; lastTapX = e.x; lastTapY = e.y
                    }
                }
                if (dragging) { session.release(Session.LEFT); dragging = false }
                g = G.NONE
                invalidate()
            }

            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPress)
                if (dragging) { session.release(Session.LEFT); dragging = false }
                g = G.NONE
            }
        }
        return true
    }

    private fun oneFingerMove(e: MotionEvent) {
        val dx = e.x - lastX; val dy = e.y - lastY
        if (!moved && hypot(e.x - downX, e.y - downY) > slop) {
            moved = true
            removeCallbacks(longPress)
            if (mode == MouseMode.DIRECT && !longPressed) {
                // Direct: start a drag from where the finger went down.
                session.moveTo(toDesktopX(downX), toDesktopY(downY))
                session.press(Session.LEFT)
                dragging = true
            }
        }
        if (!moved) return
        if (mode == MouseMode.TOUCHPAD) {
            val dt = max(1L, e.eventTime - lastT)
            val speed = hypot(dx, dy) / dt / density // dp per ms
            val gain = 1f + min(2.5f, speed * 1.2f)   // faster swipes travel further
            val k = gain / max(scale, 0.0001f) * 0.9f
            session.moveBy(dx * k, dy * k)
            follow()
            invalidate()
        } else if (!longPressed) {
            session.moveTo(toDesktopX(e.x), toDesktopY(e.y))
        }
        lastX = e.x; lastY = e.y; lastT = e.eventTime
    }

    private fun twoFingerMove(e: MotionEvent) {
        val sp = span(e); val fx = focusX(e); val fy = focusY(e)
        if (g == G.TWO_PENDING) {
            if (abs(sp - startSpan) > 36 * density) {
                g = G.PINCH
                startSpan = sp
                startScale = scale
                anchorX = toDesktopX(fx); anchorY = toDesktopY(fy)
            } else if (hypot(fx - startFx, fy - startFy) > 14 * density) {
                g = G.SCROLL
                lastFx = fx; lastFy = fy
            }
            return
        }
        if (g == G.PINCH) {
            val fit = fitScale()
            scale = (startScale * sp / startSpan).coerceIn(fit, max(fit * 6f, 3f))
            fitted = abs(scale - autoScale()) < 0.01f
            // Keep the desktop point that was under the fingers under them (this also pans).
            offX = fx - anchorX * scale
            offY = fy - anchorY * scale
            clamp()
            invalidate()
        } else if (g == G.SCROLL) {
            // Like a phone: fingers up = page moves up = scroll down.
            scrollAccY += lastFy - fy
            scrollAccX += lastFx - fx
            lastFx = fx; lastFy = fy
            val step = 28 * density
            val vy = (scrollAccY / step).toInt()
            val vx = (scrollAccX / step).toInt()
            if (vy != 0 || vx != 0) {
                if (mode == MouseMode.DIRECT) session.moveTo(toDesktopX(startFx), toDesktopY(startFy))
                session.scroll(vy, vx)
                scrollAccY -= vy * step; scrollAccX -= vx * step
            }
        }
    }

    private fun span(e: MotionEvent) = hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1))
    private fun focusX(e: MotionEvent) = (e.getX(0) + e.getX(1)) / 2
    private fun focusY(e: MotionEvent) = (e.getY(0) + e.getY(1)) / 2

    // ---------- keyboard ----------

    fun showKeyboard() {
        requestFocus()
        val imm = context.getSystemService(InputMethodManager::class.java)
        imm.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT)
    }

    fun hideKeyboard() {
        val imm = context.getSystemService(InputMethodManager::class.java)
        imm.hideSoftInputFromWindow(windowToken, 0)
    }

    override fun onCheckIsTextEditor() = true

    override fun onCreateInputConnection(out: EditorInfo): InputConnection {
        // "Visible password" stops the keyboard guessing words, so each key arrives as you press it.
        out.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        out.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN or
            EditorInfo.IME_ACTION_NONE
        return Typing()
    }

    /** Receives text from the phone keyboard. */
    private inner class Typing : BaseInputConnection(this, false) {
        private var composing = ""

        override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean {
            replaceComposing(text.toString())
            composing = ""
            return true
        }

        override fun setComposingText(text: CharSequence, newCursorPosition: Int): Boolean {
            replaceComposing(text.toString())
            composing = text.toString()
            return true
        }

        override fun finishComposingText(): Boolean { composing = ""; return true }

        /** Some keyboards still build words; send only what changed. */
        private fun replaceComposing(new: String) {
            val common = composing.commonPrefixWith(new).length
            repeat(composing.length - common) { session.tapKey(Keysyms.BACKSPACE) }
            session.typeText(new.substring(common))
        }

        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
            repeat(beforeLength) { session.tapKey(Keysyms.BACKSPACE) }
            repeat(afterLength) { session.tapKey(Keysyms.DELETE) }
            return true
        }

        override fun performEditorAction(actionCode: Int): Boolean {
            session.tapKey(Keysyms.RETURN); return true
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val sym = keysymFor(keyCode, event) ?: return super.onKeyDown(keyCode, event)
        session.tapKey(sym)
        return true
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        return if (keysymFor(keyCode, event) != null) true else super.onKeyUp(keyCode, event)
    }

    private fun keysymFor(keyCode: Int, e: KeyEvent): Int? = when (keyCode) {
        KeyEvent.KEYCODE_DEL -> Keysyms.BACKSPACE
        KeyEvent.KEYCODE_FORWARD_DEL -> Keysyms.DELETE
        KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> Keysyms.RETURN
        KeyEvent.KEYCODE_TAB -> Keysyms.TAB
        KeyEvent.KEYCODE_ESCAPE -> Keysyms.ESCAPE
        KeyEvent.KEYCODE_DPAD_LEFT -> Keysyms.LEFT
        KeyEvent.KEYCODE_DPAD_RIGHT -> Keysyms.RIGHT
        KeyEvent.KEYCODE_DPAD_UP -> Keysyms.UP
        KeyEvent.KEYCODE_DPAD_DOWN -> Keysyms.DOWN
        KeyEvent.KEYCODE_MOVE_HOME -> Keysyms.HOME
        KeyEvent.KEYCODE_MOVE_END -> Keysyms.END
        KeyEvent.KEYCODE_PAGE_UP -> Keysyms.PAGE_UP
        KeyEvent.KEYCODE_PAGE_DOWN -> Keysyms.PAGE_DOWN
        in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F12 -> Keysyms.f(keyCode - KeyEvent.KEYCODE_F1 + 1)
        KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN -> null
        else -> e.unicodeChar.takeIf { it != 0 }?.let { Keysyms.forChar(it) }
    }
}
