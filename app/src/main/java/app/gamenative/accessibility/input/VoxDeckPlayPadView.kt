package app.gamenative.accessibility.input

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import app.gamenative.R
import com.winlator.xserver.XKeycode
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Accessible Direct Touch Play Pad view for blind and visually impaired players.
 *
 * Uses id = R.id.dev_nvgt_direct_touch_region so both BackTalk (DIRECT_TOUCH_REGIONS)
 * and SandFly (IDirectTouch / direct_touch.xml) pass raw touches directly to this pad
 * while keeping the top toolbar, dialogs, and system bars in Explore by Touch.
 */
class VoxDeckPlayPadView(context: Context) : View(context) {

    enum class PadMode(val label: String) {
        GESTURE("Audio Game Gesture Pad"),
        JRPG_TACTILE("JRPG Tactile Pad"),
        ACCESSIBLE_BUTTONS("Accessible Buttons (TalkBack Friendly)"),
        KEYBOARD_ONLY("Physical Keyboard Only"),
        ;

        companion object {
            fun fromNameOrNull(raw: String?): PadMode? =
                entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) }

            fun fromName(raw: String?): PadMode = fromNameOrNull(raw) ?: GESTURE
        }
    }

    private enum class Direction { UP, DOWN, LEFT, RIGHT }

    interface KeySink {
        fun pressKey(keycode: XKeycode)
        fun releaseKey(keycode: XKeycode)
        fun tapKey(keycode: XKeycode, holdMs: Long = 55L)
        fun tapChord(modifier: XKeycode, keycode: XKeycode, holdMs: Long = 55L)
        fun tapChord(modifiers: List<XKeycode>, keycode: XKeycode, holdMs: Long = 55L) {
            when (modifiers.size) {
                0 -> tapKey(keycode, holdMs)
                1 -> tapChord(modifiers.first(), keycode, holdMs)
                else -> tapChord(modifiers.first(), keycode, holdMs)
            }
        }
        fun onRepeatLastSpeech()
        fun onOpenPauseMenu()
        fun onOpenTextEntry()
        fun onReadScreenText() {}
        fun onOpenSpeechHistory() {}
        fun onCyclePadMode() {}
    }

    var mode: PadMode = PadMode.GESTURE
        set(value) {
            if (field != value) {
                releaseAllHeldKeys()
                field = value
                visibility = if (value == PadMode.KEYBOARD_ONLY || value == PadMode.ACCESSIBLE_BUTTONS) {
                    GONE
                } else {
                    VISIBLE
                }
            }
        }

    var resolvedProfile: ResolvedGestureProfile = VoxDeckBuiltInGesturePresets.defaultResolved()
        set(value) {
            if (field != value) {
                releaseAllHeldKeys()
                field = value
                swipeThresholdPx = dpToPx(value.swipeThresholdDp.toFloat())
                doubleTapWindowMs = value.doubleTapWindowMs.toLong()
                hapticsEnabled = value.hapticsEnabled
            }
        }

    var keySink: KeySink? = null
    var hapticsEnabled: Boolean = true

    private val handler = Handler(Looper.getMainLooper())
    private var swipeThresholdPx = dpToPx(VoxDeckBuiltInGesturePresets.DEFAULT_SWIPE_THRESHOLD_DP.toFloat())
    private val jrpgDeadZonePx = dpToPx(24f)
    private var doubleTapWindowMs = VoxDeckBuiltInGesturePresets.DEFAULT_DOUBLE_TAP_WINDOW_MS.toLong()
    private val longPressTimeoutMs = 550L

    // Gesture-mode tracking (multi-finger centroid aware)
    private var maxPointerCount = 0
    private var originX = 0f
    private var originY = 0f
    private var lastStableDx = 0f
    private var lastStableDy = 0f
    private var downTimeMs = 0L
    private var pendingTapFingerCount = 0
    private var lastTapUpTimeMs = 0L
    private var pendingTapRunnable: Runnable? = null
    private var pendingLongPressRunnable: Runnable? = null
    private var gestureHeldKey: XKeycode? = null
    private var gestureHeldSinceMs = 0L
    private var singleSwipeFired = false
    private var multiFingerSwipeFired = false
    private var longPressFired = false

    // JRPG split tactile pad tracking (multi-touch: left thumb D-pad + right thumb buttons)
    private var leftPointerId = MotionEvent.INVALID_POINTER_ID
    private var leftOriginX = 0f
    private var leftOriginY = 0f
    private var leftHeldDirection: XKeycode? = null
    private val rightPointerKeys = mutableMapOf<Int, XKeycode>()

    private val vibrator: Vibrator? by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
            vm?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }

    init {
        id = R.id.dev_nvgt_direct_touch_region
        isClickable = true
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        contentDescription = "VoxDeck direct touch play pad"
        setBackgroundColor(0x01000000) // Nearly transparent hit target
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        return when (mode) {
            PadMode.GESTURE -> handleGestureTouch(event)
            PadMode.JRPG_TACTILE -> handleJrpgTouch(event)
            PadMode.ACCESSIBLE_BUTTONS, PadMode.KEYBOARD_ONLY -> false
        }
    }

    private fun handleGestureTouch(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                cancelPendingTap()
                maxPointerCount = 1
                originX = event.x
                originY = event.y
                lastStableDx = 0f
                lastStableDy = 0f
                downTimeMs = event.eventTime
                singleSwipeFired = false
                multiFingerSwipeFired = false
                longPressFired = false
                setGestureHeldKey(null)
                scheduleLongPressIfBound()
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                cancelPendingLongPress()
                cancelPendingTap()
                setGestureHeldKey(null)
                if (event.pointerCount > maxPointerCount) {
                    maxPointerCount = event.pointerCount
                    // Re-anchor origin to the combined multi-finger centroid so adding fingers
                    // never introduces a fake centroid delta.
                    val (cx, cy) = centroid(event)
                    originX = cx
                    originY = cy
                    lastStableDx = 0f
                    lastStableDy = 0f
                }
            }

            MotionEvent.ACTION_MOVE -> {
                // Only update displacement while all maxPointerCount fingers are still touching;
                // lifting one finger of a 2/3-finger gesture must not jump the centroid into a swipe.
                if (event.pointerCount != maxPointerCount || maxPointerCount <= 0) {
                    return true
                }
                val (cx, cy) = centroid(event)
                val dx = cx - originX
                val dy = cy - originY
                lastStableDx = dx
                lastStableDy = dy
                val dist = hypot(dx.toDouble(), dy.toDouble()).toFloat()

                if (dist >= swipeThresholdPx * 0.6f) {
                    cancelPendingLongPress()
                }

                when (maxPointerCount) {
                    1 -> if (!longPressFired && dist >= swipeThresholdPx) {
                        val trigger = triggerForSingleSwipe(directionForDelta(dx, dy))
                        val action = resolvedProfile.actionFor(trigger)
                        if (action is GestureAction.KeyTap && action.holdWhileSwiped) {
                            setGestureHeldKey(GestureAction.resolveXKeycode(action.keycodeName))
                        } else if (!singleSwipeFired) {
                            singleSwipeFired = true
                            executeAction(action, tapHoldMs = 45L)
                        }
                    }

                    2 -> if (!multiFingerSwipeFired && dist >= swipeThresholdPx * 1.25f) {
                        multiFingerSwipeFired = true
                        val trigger = triggerForTwoFingerSwipe(directionForDelta(dx, dy))
                        executeAction(resolvedProfile.actionFor(trigger))
                    }

                    else -> if (maxPointerCount >= 3 && !multiFingerSwipeFired && dist >= swipeThresholdPx * 1.4f) {
                        multiFingerSwipeFired = true
                        val trigger = triggerForThreeFingerSwipe(directionForDelta(dx, dy))
                        executeAction(resolvedProfile.actionFor(trigger))
                    }
                }
            }

            MotionEvent.ACTION_POINTER_UP -> {
                cancelPendingLongPress()
            }

            MotionEvent.ACTION_UP -> {
                cancelPendingLongPress()
                val held = gestureHeldKey
                val heldDurationMs = if (held != null) event.eventTime - gestureHeldSinceMs else 0L
                if (held != null && heldDurationMs < 40L) {
                    // Ensure quick flicks stay pressed long enough for frame-polled games to register.
                    gestureHeldKey = null
                    handler.postDelayed({ keySink?.releaseKey(held) }, 40L - heldDurationMs)
                } else {
                    setGestureHeldKey(null)
                }

                val dist = hypot(lastStableDx.toDouble(), lastStableDy.toDouble()).toFloat()
                val elapsed = event.eventTime - downTimeMs

                if (held != null || singleSwipeFired || multiFingerSwipeFired || longPressFired) {
                    pendingTapFingerCount = 0
                    lastTapUpTimeMs = 0L
                } else if (maxPointerCount == 1 && dist >= swipeThresholdPx) {
                    pendingTapFingerCount = 0
                    lastTapUpTimeMs = 0L
                    // Fast single-frame flick where ACTION_UP arrived before ACTION_MOVE crossed threshold.
                    val trigger = triggerForSingleSwipe(directionForDelta(lastStableDx, lastStableDy))
                    executeAction(resolvedProfile.actionFor(trigger), tapHoldMs = 45L)
                } else if (maxPointerCount == 1 && dist < swipeThresholdPx && elapsed < 480L) {
                    handleMultiTap(
                        fingerCount = 1,
                        nowMs = event.eventTime,
                        singleTrigger = GestureTrigger.TAP_1,
                        doubleTrigger = GestureTrigger.DOUBLE_TAP_1,
                    )
                } else if (maxPointerCount == 2 && elapsed < 550L) {
                    handleMultiTap(
                        fingerCount = 2,
                        nowMs = event.eventTime,
                        singleTrigger = GestureTrigger.TAP_2,
                        doubleTrigger = GestureTrigger.DOUBLE_TAP_2,
                    )
                } else if (maxPointerCount == 3 && elapsed < 600L) {
                    handleMultiTap(
                        fingerCount = 3,
                        nowMs = event.eventTime,
                        singleTrigger = GestureTrigger.TAP_3,
                        doubleTrigger = GestureTrigger.DOUBLE_TAP_3,
                    )
                } else if (maxPointerCount >= 4 && elapsed < 650L) {
                    pendingTapFingerCount = 0
                    lastTapUpTimeMs = 0L
                    executeAction(resolvedProfile.actionFor(GestureTrigger.TAP_4))
                } else {
                    pendingTapFingerCount = 0
                    lastTapUpTimeMs = 0L
                }

                maxPointerCount = 0
                singleSwipeFired = false
                multiFingerSwipeFired = false
                longPressFired = false
                lastStableDx = 0f
                lastStableDy = 0f
            }

            MotionEvent.ACTION_CANCEL -> {
                releaseAllHeldKeys()
                maxPointerCount = 0
                singleSwipeFired = false
                multiFingerSwipeFired = false
                longPressFired = false
                lastStableDx = 0f
                lastStableDy = 0f
            }
        }
        return true
    }

    private fun handleMultiTap(
        fingerCount: Int,
        nowMs: Long,
        singleTrigger: GestureTrigger,
        doubleTrigger: GestureTrigger,
    ) {
        val windowMs = doubleTapWindowMs
        val doubleAction = resolvedProfile.actionFor(doubleTrigger)

        if (fingerCount == pendingTapFingerCount &&
            windowMs > 0L &&
            !doubleAction.isNone &&
            (downTimeMs - lastTapUpTimeMs) in 0L..windowMs
        ) {
            cancelPendingTap()
            lastTapUpTimeMs = 0L
            pendingTapFingerCount = 0
            executeAction(doubleAction)
            return
        }

        cancelPendingTap()
        if (windowMs <= 0L || doubleAction.isNone) {
            // Zero-latency single tap when double tap for this finger count is disabled/unbound.
            lastTapUpTimeMs = 0L
            pendingTapFingerCount = 0
            executeAction(resolvedProfile.actionFor(singleTrigger))
            return
        }

        lastTapUpTimeMs = nowMs
        pendingTapFingerCount = fingerCount
        val runnable = Runnable {
            pendingTapRunnable = null
            pendingTapFingerCount = 0
            executeAction(resolvedProfile.actionFor(singleTrigger))
        }
        pendingTapRunnable = runnable
        handler.postDelayed(runnable, windowMs)
    }

    private fun scheduleLongPressIfBound() {
        cancelPendingLongPress()
        val action = resolvedProfile.actionFor(GestureTrigger.LONG_PRESS_1)
        if (action.isNone) return
        val runnable = Runnable {
            pendingLongPressRunnable = null
            if (maxPointerCount == 1 && !singleSwipeFired && !multiFingerSwipeFired && gestureHeldKey == null) {
                longPressFired = true
                hapticTick(28)
                executeAction(action, tapHoldMs = 55L)
            }
        }
        pendingLongPressRunnable = runnable
        handler.postDelayed(runnable, longPressTimeoutMs)
    }

    private fun handleJrpgTouch(event: MotionEvent): Boolean {
        val midX = width / 2f
        val midY = height / 2f
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                val idx = event.actionIndex
                val pid = event.getPointerId(idx)
                val x = event.getX(idx)
                val y = event.getY(idx)
                if (x < midX && leftPointerId == MotionEvent.INVALID_POINTER_ID) {
                    leftPointerId = pid
                    leftOriginX = x
                    leftOriginY = y
                    hapticTick(10)
                } else if (x >= midX) {
                    val trigger = jrpgRightTriggerFor(x, y, midX, midY)
                    val action = resolvedProfile.actionFor(trigger)
                    if (action is GestureAction.KeyTap) {
                        val keycode = GestureAction.resolveXKeycode(action.keycodeName)
                        if (keycode != null) {
                            if (action.holdWhileSwiped) {
                                rightPointerKeys[pid] = keycode
                                hapticTick(18)
                                keySink?.pressKey(keycode)
                            } else {
                                hapticTick(16)
                                keySink?.tapKey(keycode)
                            }
                        }
                    } else {
                        executeAction(action)
                    }
                }
            }

            MotionEvent.ACTION_MOVE -> {
                if (leftPointerId != MotionEvent.INVALID_POINTER_ID) {
                    val idx = event.findPointerIndex(leftPointerId)
                    if (idx >= 0) {
                        val dx = event.getX(idx) - leftOriginX
                        val dy = event.getY(idx) - leftOriginY
                        val dist = hypot(dx.toDouble(), dy.toDouble()).toFloat()
                        val dir = if (dist >= jrpgDeadZonePx) arrowKeyForDelta(dx, dy) else null
                        setLeftHeldDirection(dir)
                    }
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val idx = event.actionIndex
                val pid = event.getPointerId(idx)
                if (pid == leftPointerId) {
                    setLeftHeldDirection(null)
                    leftPointerId = MotionEvent.INVALID_POINTER_ID
                } else {
                    rightPointerKeys.remove(pid)?.let { key ->
                        keySink?.releaseKey(key)
                    }
                }
            }

            MotionEvent.ACTION_CANCEL -> {
                releaseAllHeldKeys()
            }
        }
        return true
    }

    private fun executeAction(action: GestureAction, tapHoldMs: Long = 55L) {
        when (action) {
            is GestureAction.KeyTap -> {
                val keycode = GestureAction.resolveXKeycode(action.keycodeName) ?: return
                hapticTick(18)
                keySink?.tapKey(keycode, holdMs = tapHoldMs)
            }
            is GestureAction.KeyChord -> {
                val keycode = GestureAction.resolveXKeycode(action.keycodeName) ?: return
                val mods = action.modifierNames.mapNotNull { GestureAction.resolveXKeycode(it) }
                hapticTick(20)
                keySink?.tapChord(mods, keycode, holdMs = tapHoldMs)
            }
            is GestureAction.BuiltIn -> when (action.action) {
                BuiltInAction.NONE -> Unit
                BuiltInAction.REPEAT_SPEECH -> {
                    hapticTick(25)
                    keySink?.onRepeatLastSpeech()
                }
                BuiltInAction.OPEN_PAUSE_MENU -> {
                    hapticTick(30)
                    keySink?.onOpenPauseMenu()
                }
                BuiltInAction.OPEN_TEXT_ENTRY -> {
                    hapticTick(30)
                    keySink?.onOpenTextEntry()
                }
                BuiltInAction.READ_SCREEN_TEXT -> {
                    hapticTick(30)
                    keySink?.onReadScreenText()
                }
                BuiltInAction.OPEN_SPEECH_HISTORY -> {
                    hapticTick(25)
                    keySink?.onOpenSpeechHistory()
                }
                BuiltInAction.CYCLE_PAD_MODE -> {
                    hapticTick(25)
                    keySink?.onCyclePadMode()
                }
            }
        }
    }

    private fun centroid(event: MotionEvent): Pair<Float, Float> {
        val count = event.pointerCount
        if (count <= 0) return 0f to 0f
        var sx = 0f
        var sy = 0f
        for (i in 0 until count) {
            sx += event.getX(i)
            sy += event.getY(i)
        }
        return (sx / count) to (sy / count)
    }

    private fun jrpgRightTriggerFor(x: Float, y: Float, midX: Float, midY: Float): GestureTrigger {
        val rightMidX = midX + (width - midX) / 2f
        val isTop = y < midY
        val isInner = x < rightMidX
        return when {
            !isTop && isInner -> GestureTrigger.JRPG_BOTTOM_LEFT
            !isTop && !isInner -> GestureTrigger.JRPG_BOTTOM_RIGHT
            isTop && isInner -> GestureTrigger.JRPG_TOP_LEFT
            else -> GestureTrigger.JRPG_TOP_RIGHT
        }
    }

    private fun directionForDelta(dx: Float, dy: Float): Direction =
        if (abs(dx) >= abs(dy)) {
            if (dx > 0f) Direction.RIGHT else Direction.LEFT
        } else {
            if (dy > 0f) Direction.DOWN else Direction.UP
        }

    private fun arrowKeyForDelta(dx: Float, dy: Float): XKeycode =
        when (directionForDelta(dx, dy)) {
            Direction.UP -> XKeycode.KEY_UP
            Direction.DOWN -> XKeycode.KEY_DOWN
            Direction.LEFT -> XKeycode.KEY_LEFT
            Direction.RIGHT -> XKeycode.KEY_RIGHT
        }

    private fun triggerForSingleSwipe(dir: Direction): GestureTrigger = when (dir) {
        Direction.UP -> GestureTrigger.SWIPE_1_UP
        Direction.DOWN -> GestureTrigger.SWIPE_1_DOWN
        Direction.LEFT -> GestureTrigger.SWIPE_1_LEFT
        Direction.RIGHT -> GestureTrigger.SWIPE_1_RIGHT
    }

    private fun triggerForTwoFingerSwipe(dir: Direction): GestureTrigger = when (dir) {
        Direction.UP -> GestureTrigger.SWIPE_2_UP
        Direction.DOWN -> GestureTrigger.SWIPE_2_DOWN
        Direction.LEFT -> GestureTrigger.SWIPE_2_LEFT
        Direction.RIGHT -> GestureTrigger.SWIPE_2_RIGHT
    }

    private fun triggerForThreeFingerSwipe(dir: Direction): GestureTrigger = when (dir) {
        Direction.UP -> GestureTrigger.SWIPE_3_UP
        Direction.DOWN -> GestureTrigger.SWIPE_3_DOWN
        Direction.LEFT -> GestureTrigger.SWIPE_3_LEFT
        Direction.RIGHT -> GestureTrigger.SWIPE_3_RIGHT
    }

    private fun setGestureHeldKey(newKey: XKeycode?) {
        if (gestureHeldKey == newKey) return
        gestureHeldKey?.let { keySink?.releaseKey(it) }
        gestureHeldKey = newKey
        if (newKey != null) {
            gestureHeldSinceMs = SystemClock.uptimeMillis()
            hapticTick(14)
            keySink?.pressKey(newKey)
        }
    }

    private fun setLeftHeldDirection(newDir: XKeycode?) {
        if (leftHeldDirection == newDir) return
        leftHeldDirection?.let { keySink?.releaseKey(it) }
        leftHeldDirection = newDir
        if (newDir != null) {
            hapticTick(14)
            keySink?.pressKey(newDir)
        }
    }

    private fun cancelPendingTap() {
        pendingTapRunnable?.let { handler.removeCallbacks(it) }
        pendingTapRunnable = null
    }

    private fun cancelPendingLongPress() {
        pendingLongPressRunnable?.let { handler.removeCallbacks(it) }
        pendingLongPressRunnable = null
    }

    fun releaseAllHeldKeys() {
        cancelPendingTap()
        cancelPendingLongPress()
        pendingTapFingerCount = 0
        setGestureHeldKey(null)
        setLeftHeldDirection(null)
        leftPointerId = MotionEvent.INVALID_POINTER_ID
        val keys = rightPointerKeys.values.toList()
        rightPointerKeys.clear()
        keys.forEach { keySink?.releaseKey(it) }
    }

    override fun onDetachedFromWindow() {
        releaseAllHeldKeys()
        super.onDetachedFromWindow()
    }

    private fun hapticTick(durationMs: Long) {
        if (!hapticsEnabled) return
        val v = vibrator ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                v.vibrate(VibrationEffect.createOneShot(durationMs, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                v.vibrate(durationMs)
            }
        } catch (_: Exception) {
        }
    }

    private fun dpToPx(dp: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp, resources.displayMetrics)
}
