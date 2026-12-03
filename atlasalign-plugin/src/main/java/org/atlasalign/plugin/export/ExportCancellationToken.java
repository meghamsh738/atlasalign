package org.atlasalign.plugin.export;

import java.nio.file.Path;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BooleanSupplier;

/** Cooperative cancellation that becomes final at directory publication. */
public final class ExportCancellationToken implements BooleanSupplier {

    private enum State {
        RUNNING,
        CANCEL_REQUESTED,
        PUBLISHING,
        PUBLISHED,
        FAILED
    }

    private State state = State.RUNNING;
    private Path publishedDirectory;

    /** Requests cancellation unless the final publication boundary has begun. */
    public synchronized boolean requestCancellation() {
        if (state == State.RUNNING) {
            state = State.CANCEL_REQUESTED;
            return true;
        }
        return false;
    }

    @Override
    public synchronized boolean getAsBoolean() {
        return state == State.CANCEL_REQUESTED;
    }

    public synchronized boolean canRequestCancellation() {
        return state == State.RUNNING;
    }

    public synchronized boolean isCancellationRequested() {
        return state == State.CANCEL_REQUESTED;
    }

    /** Atomically commits to publication, rejecting a prior cancellation. */
    public synchronized boolean beginPublication() {
        if (state != State.RUNNING) {
            return false;
        }
        state = State.PUBLISHING;
        return true;
    }

    /** Records the successful atomic move to the final output directory. */
    public synchronized void publicationSucceeded(final Path directory) {
        if (state != State.PUBLISHING) {
            throw new IllegalStateException("Export publication was not in progress");
        }
        publishedDirectory = Objects.requireNonNull(directory, "directory")
                .toAbsolutePath().normalize();
        state = State.PUBLISHED;
    }

    /** Records a failed atomic move after the publication boundary began. */
    public synchronized void publicationFailed() {
        if (state == State.PUBLISHING) {
            state = State.FAILED;
        }
    }

    public synchronized boolean isPublished() {
        return state == State.PUBLISHED;
    }

    public synchronized Optional<Path> publishedDirectory() {
        return Optional.ofNullable(publishedDirectory);
    }

    public static boolean tryBeginPublication(
            final BooleanSupplier cancellation) {
        Objects.requireNonNull(cancellation, "cancellation");
        if (cancellation instanceof ExportCancellationToken token) {
            return token.beginPublication();
        }
        return !cancellation.getAsBoolean();
    }

    public static void markPublished(
            final BooleanSupplier cancellation,
            final Path directory) {
        if (cancellation instanceof ExportCancellationToken token) {
            token.publicationSucceeded(directory);
        }
    }

    public static void markPublicationFailed(
            final BooleanSupplier cancellation) {
        if (cancellation instanceof ExportCancellationToken token) {
            token.publicationFailed();
        }
    }
}
