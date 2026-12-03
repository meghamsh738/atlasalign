package org.atlasalign.application.manual;

import java.util.Objects;

/**
 * Thread-scoped progress reporting for a manual-warp calculation.
 *
 * <p>Progress is reported only when the calculation has completed actual work.
 * This class deliberately has no UI dependency. A caller owns the root scope;
 * solver phases may open child ranges so nested work remains monotone and a
 * child cannot report completion of the whole calculation prematurely.</p>
 */
public final class ManualWarpProgress {

    @FunctionalInterface
    public interface Listener {
        void onProgress(int percent, String phase);
    }

    private static final ThreadLocal<Scope> CURRENT = new ThreadLocal<>();
    private static final Scope NOOP = new Scope();

    private ManualWarpProgress() {}

    /** Opens a root scope, restoring any enclosing scope when it closes. */
    public static Scope open(final Listener listener) {
        final Scope parent = CURRENT.get();
        final RootState root = new RootState(Objects.requireNonNull(listener, "listener"));
        return new Scope(root, parent, 0, 100);
    }

    /** Opens a progress range within the current scope, or a no-op scope if absent. */
    public static Scope childRange(final int startPercent, final int endPercent) {
        final Scope parent = CURRENT.get();
        return parent == null ? NOOP : parent.childRange(startPercent, endPercent);
    }

    /** Reports completed work in the current scope, if one is installed. */
    public static void report(final int percent, final String phase) {
        final Scope scope = CURRENT.get();
        if (scope != null) scope.report(percent, phase);
    }

    /** A nestable reporting scope. Closing it restores the enclosing scope. */
    public static final class Scope implements AutoCloseable {
        private final RootState root;
        private final Scope parent;
        private final int globalStart;
        private final int globalEnd;
        private final boolean inert;
        private int localPercent = -1;
        private boolean closed;

        private Scope() {
            root = null;
            parent = null;
            globalStart = 0;
            globalEnd = 0;
            inert = true;
            closed = true;
        }

        private Scope(final RootState root, final Scope parent,
                final int globalStart, final int globalEnd) {
            this.root = root;
            this.parent = parent;
            this.globalStart = globalStart;
            this.globalEnd = globalEnd;
            inert = false;
            CURRENT.set(this);
        }

        /**
         * Opens a child whose local 0..100 maps to this scope's given range.
         * The range is inclusive and bounded to this scope's own 0..100 scale.
         */
        public Scope childRange(final int startPercent, final int endPercent) {
            ensureCurrent();
            if (startPercent < 0 || endPercent > 100 || endPercent < startPercent) {
                throw new IllegalArgumentException("Progress child range must satisfy 0 <= start <= end <= 100");
            }
            final int start = map(startPercent, globalStart, globalEnd);
            final int end = map(endPercent, globalStart, globalEnd);
            return new Scope(root, this, start, end);
        }

        /** Reports local completed-work percentage and its current solver phase. */
        public void report(final int percent, final String phase) {
            if (inert || closed) return;
            final String safePhase = Objects.requireNonNullElse(phase, "Calculating");
            final int bounded = Math.max(0, Math.min(100, percent));
            if (localPercent >= 0 && bounded < localPercent) return;
            localPercent = bounded;
            root.publish(map(bounded, globalStart, globalEnd), safePhase);
        }

        private void ensureCurrent() {
            if (inert || closed) throw new IllegalStateException("Progress scope is closed");
            if (CURRENT.get() != this) throw new IllegalStateException(
                    "Progress child scopes must be opened in stack order");
        }

        @Override
        public void close() {
            if (inert || closed) return;
            if (CURRENT.get() != this) throw new IllegalStateException(
                    "Progress scopes must close in stack order");
            closed = true;
            if (parent == null) CURRENT.remove();
            else CURRENT.set(parent);
        }

        private static int map(final int percent, final int start, final int end) {
            return start + (int) Math.round((end - start) * (percent / 100.0));
        }
    }

    private static final class RootState {
        private final Listener listener;
        private int lastPercent = -1;
        private String lastPhase;

        private RootState(final Listener listener) {
            this.listener = listener;
        }

        private void publish(final int percent, final String phase) {
            final int monotone = Math.max(lastPercent, percent);
            if (monotone == lastPercent && phase.equals(lastPhase)) return;
            lastPercent = monotone;
            lastPhase = phase;
            try {
                listener.onProgress(monotone, phase);
            } catch (RuntimeException ignored) {
                // Progress observers are advisory and must not alter solver behavior.
            }
        }
    }
}
