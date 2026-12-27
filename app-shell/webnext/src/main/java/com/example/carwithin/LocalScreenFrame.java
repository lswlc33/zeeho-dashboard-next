package com.example.carwithin;

import java.nio.ByteBuffer;

/** Validates and copies one RGBA_8888 screen-capture plane into the engine frame buffer. */
public final class LocalScreenFrame {
    private LocalScreenFrame() {}

    /**
     * Copies only a full, tightly packed frame that matches the session size. Returns false
     * for transitional or mismatched images (for example during a display resize), so callers
     * can discard them without corrupting the reusable bitmap buffer.
     */
    public static boolean copy(ByteBuffer plane, int pixelStride, int rowStride,
            int imageWidth, int imageHeight,
            int cropLeft, int cropTop, int cropRight, int cropBottom,
            int expectedWidth, int expectedHeight, byte[] target) {
        if (pixelStride != 4 || imageWidth != expectedWidth || imageHeight != expectedHeight) return false;
        if (cropLeft != 0 || cropTop != 0 || cropRight != imageWidth || cropBottom != imageHeight) return false;
        int rowBytes = imageWidth * 4;
        if (rowStride < rowBytes || target.length != rowBytes * imageHeight) return false;
        long required = (long) (imageHeight - 1) * rowStride + rowBytes;
        if (required > plane.limit()) return false;
        for (int row = 0; row < imageHeight; row++) {
            plane.position(row * rowStride);
            plane.get(target, row * rowBytes, rowBytes);
        }
        return true;
    }
}
