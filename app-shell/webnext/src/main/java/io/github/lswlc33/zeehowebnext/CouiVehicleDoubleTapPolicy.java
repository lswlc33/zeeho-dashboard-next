package io.github.lswlc33.zeehowebnext;

import java.util.Objects;

/** 只观察手势：两次单指短按都完整抬起后才确认，不接管或消费底层车模事件。 */
final class CouiVehicleDoubleTapPolicy {
    static final int DOWN = 0, UP = 1, MOVE = 2, CANCEL = 3, POINTER_DOWN = 5, POINTER_UP = 6;
    private final long longPressTimeoutMs, doubleTapMinTimeMs, doubleTapTimeoutMs;
    private final float touchSlopSquared, doubleTapSlopSquared;
    private Object identity;
    private boolean identitySet, pressed, firstTap, secondTap;
    private long lastEventTime = -1, downTime, firstUpTime, pointerId;
    private float downX, downY, firstDownX, firstDownY;

    CouiVehicleDoubleTapPolicy(long longPressTimeoutMs, long doubleTapMinTimeMs,
            long doubleTapTimeoutMs, float touchSlop, float doubleTapSlop) {
        if (longPressTimeoutMs <= 0 || doubleTapMinTimeMs < 0 || doubleTapTimeoutMs < doubleTapMinTimeMs
                || !Float.isFinite(touchSlop) || touchSlop < 0
                || !Float.isFinite(doubleTapSlop) || doubleTapSlop < 0) {
            throw new IllegalArgumentException("Invalid double-tap configuration");
        }
        this.longPressTimeoutMs = longPressTimeoutMs;
        this.doubleTapMinTimeMs = doubleTapMinTimeMs;
        this.doubleTapTimeoutMs = doubleTapTimeoutMs;
        touchSlopSquared = touchSlop * touchSlop;
        doubleTapSlopSquared = doubleTapSlop * doubleTapSlop;
    }

    /** identity 只在内存比较；切车、换号或启停后，旧的第一下绝不能与新的第二下拼接。 */
    boolean onEvent(Object currentIdentity, int action, long timeMs, int pointerCount,
            long currentPointerId, float x, float y) {
        if (!identitySet || !Objects.equals(identity, currentIdentity)) {
            reset();
            identity = currentIdentity;
            identitySet = true;
        }
        if (action == CANCEL || pointerCount != 1 || timeMs < 0 || !Float.isFinite(x) || !Float.isFinite(y)
                || (lastEventTime >= 0 && timeMs < lastEventTime)) {
            clearTaps();
            lastEventTime = -1;
            return false;
        }
        lastEventTime = timeMs;
        if (action == DOWN) {
            // 缺失 UP 的流不是一次有效点击，不能借新 DOWN 补成双击。
            if (pressed) clearTaps();
            long gap = timeMs - firstUpTime;
            secondTap = firstTap && gap >= doubleTapMinTimeMs && gap <= doubleTapTimeoutMs
                    && distanceSquared(x, y, firstDownX, firstDownY) <= doubleTapSlopSquared;
            firstTap = false;
            pressed = true;
            downTime = timeMs;
            pointerId = currentPointerId;
            downX = x;
            downY = y;
            return false;
        }
        if (action != MOVE && action != UP) {
            clearTaps();
            return false;
        }
        if (!pressed) return false;
        if (currentPointerId != pointerId || timeMs - downTime >= longPressTimeoutMs
                || distanceSquared(x, y, downX, downY) > touchSlopSquared) {
            clearTaps();
            return false;
        }
        if (action == MOVE) return false;
        boolean matched = secondTap;
        pressed = false;
        secondTap = false;
        if (matched) {
            clearTaps();
        } else {
            firstTap = true;
            firstUpTime = timeMs;
            firstDownX = downX;
            firstDownY = downY;
        }
        return matched;
    }

    void reset() {
        clearTaps();
        identity = null;
        identitySet = false;
        lastEventTime = -1;
    }

    private void clearTaps() {
        pressed = firstTap = secondTap = false;
    }

    private static float distanceSquared(float x, float y, float otherX, float otherY) {
        float dx = x - otherX, dy = y - otherY;
        return dx * dx + dy * dy;
    }
}
