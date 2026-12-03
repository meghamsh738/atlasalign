package org.atlasalign.plugin.review;

/** Monotone, generation-bound work progress. Percentages are never based on elapsed time. */
final class CalculationProgress {
    record Snapshot(long generation, String task, int percent, String phase,
                    boolean running, long startedNanos, long finishedNanos) {
        double elapsedSeconds() {
            return ((running ? System.nanoTime() : finishedNanos) - startedNanos) / 1_000_000_000.0;
        }
    }
    private volatile Snapshot current = new Snapshot(0, "", 0, "", false, 0, 0);
    Snapshot snapshot() { return current; }
    synchronized long begin(String task) {
        current = new Snapshot(current.generation() + 1, task, 0, "Preparing", true, System.nanoTime(), 0);
        return current.generation();
    }
    synchronized void update(long generation, int percent, String phase) {
        var previous = current;
        if (!previous.running() || generation != previous.generation()) return;
        current = new Snapshot(generation, previous.task(), Math.max(previous.percent(), Math.min(99, Math.max(0, percent))),
                phase, true, previous.startedNanos(), 0);
    }
    synchronized void finish(long generation, boolean success, String phase) {
        var previous = current;
        if (!previous.running() || generation != previous.generation()) return;
        current = new Snapshot(generation, previous.task(), success ? 100 : previous.percent(), phase, false,
                previous.startedNanos(), System.nanoTime());
    }
    synchronized void cancel() { finish(current.generation(), false, "Cancelled — previous alignment kept"); }
}
