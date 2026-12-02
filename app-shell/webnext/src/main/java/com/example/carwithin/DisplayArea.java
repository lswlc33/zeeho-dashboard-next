package com.example.carwithin;

/** Pixel margins inside the fixed-size instrument output frame. */
public record DisplayArea(int left, int right, int top, int bottom) {
    public static final int MIN_SIZE = 320;
    public static final DisplayArea FULL = new DisplayArea(0, 0, 0, 0);

    boolean validFor(int width, int height) {
        return left >= 0 && right >= 0 && top >= 0 && bottom >= 0
                && (long) left + right <= Math.max(0, width - MIN_SIZE)
                && (long) top + bottom <= Math.max(0, height - MIN_SIZE);
    }
}
