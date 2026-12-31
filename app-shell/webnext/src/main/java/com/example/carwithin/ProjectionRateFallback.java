package com.example.carwithin;

/** One session may retry at 30 FPS after its requested high frame rate fails. */
final class ProjectionRateFallback {
    private int fps;

    ProjectionRateFallback(int requestedFps) {
        fps = requestedFps;
    }

    int fps() { return fps; }

    void run(java.util.function.BooleanSupplier stopped, java.util.function.IntUnaryOperator attempt, Runnable onFallback) {
        while (!stopped.getAsBoolean()) {
            int failedFps = attempt.applyAsInt(fps);
            if (failedFps <= 30 || !downgrade(stopped.getAsBoolean())) return;
            onFallback.run();
        }
    }

    boolean downgrade(boolean stopped) {
        if (stopped || fps <= 30) return false;
        fps = 30;
        return true;
    }
}
