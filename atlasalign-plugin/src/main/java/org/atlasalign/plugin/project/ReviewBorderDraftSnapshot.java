package org.atlasalign.plugin.project;

import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.atlasalign.application.manual.BoundaryWarpRequest;

/**
 * Persistent reviewer-authored Border points, excluding every calculated
 * preview and candidate. Reopened active drafts always need a fresh solve.
 */
public record ReviewBorderDraftSnapshot(
        long checkpointContentRevision,
        String sourceHash,
        String atlasHash,
        Optional<DraftSet> active,
        Optional<DraftSet> previous,
        boolean recheckSuggested) {

    /** Primary and secondary retain their editing order for exact restoration. */
    public record DraftSet(
            long contentRevision,
            Optional<SideDraft> primary,
            Optional<SideDraft> secondary) {
        public DraftSet {
            if (contentRevision < 0) {
                throw new IllegalArgumentException("Border draft revision must not be negative");
            }
            primary = Objects.requireNonNull(primary, "primary");
            secondary = Objects.requireNonNull(secondary, "secondary");
            if (primary.isEmpty() && secondary.isEmpty()) {
                throw new IllegalArgumentException("A saved Border draft must contain at least one side");
            }
            if (primary.isPresent() && secondary.isPresent()
                    && primary.orElseThrow().request().targetSide()
                    == secondary.orElseThrow().request().targetSide()) {
                throw new IllegalArgumentException("Saved Border sides must have distinct atlas-side identities");
            }
            primary.ifPresent(side -> requireRevision(side, contentRevision));
            secondary.ifPresent(side -> requireRevision(side, contentRevision));
        }

        private static void requireRevision(final SideDraft side, final long revision) {
            if (side.request().contentRevision() != revision) {
                throw new IllegalArgumentException("Saved Border request revision does not match its draft set");
            }
        }
    }

    /** One side's immutable request, endpoints, baselines and manual target IDs. */
    public record SideDraft(BoundaryWarpRequest request, Set<String> manuallyEditedTargetIds) {
        public SideDraft {
            request = Objects.requireNonNull(request, "request");
            manuallyEditedTargetIds = Set.copyOf(Objects.requireNonNull(
                    manuallyEditedTargetIds, "manuallyEditedTargetIds"));
            final Set<String> known = request.matches().stream()
                    .map(match -> match.id()).collect(Collectors.toSet());
            if (!known.containsAll(manuallyEditedTargetIds)) {
                throw new IllegalArgumentException("Edited target IDs must belong to the saved Border side");
            }
        }
    }

    public ReviewBorderDraftSnapshot {
        if (checkpointContentRevision < 0) {
            throw new IllegalArgumentException("Checkpoint revision must not be negative");
        }
        sourceHash = requireHash(sourceHash, "sourceHash");
        atlasHash = requireHash(atlasHash, "atlasHash");
        active = Objects.requireNonNull(active, "active");
        previous = Objects.requireNonNull(previous, "previous");
        if (active.isEmpty() && previous.isEmpty()) {
            throw new IllegalArgumentException("A Border snapshot must contain an active or previous draft");
        }
        if (active.isPresent()) {
            final DraftSet set = active.orElseThrow();
            if (set.contentRevision() != checkpointContentRevision) {
                throw new IllegalArgumentException("Active Border draft must match the saved review revision");
            }
            validateIdentity(set, sourceHash, atlasHash);
        }
        if (previous.isPresent()) {
            final DraftSet set = previous.orElseThrow();
            if (set.contentRevision() > checkpointContentRevision) {
                throw new IllegalArgumentException("Previous Border draft cannot come from a future review revision");
            }
            validateIdentity(set, sourceHash, atlasHash);
        }
    }

    private static void validateIdentity(final DraftSet set, final String source, final String atlas) {
        for (final SideDraft side : java.util.stream.Stream.concat(
                set.primary().stream(), set.secondary().stream()).toList()) {
            final BoundaryWarpRequest request = side.request();
            if (!request.sourceHash().equals(source) || !request.atlasHash().equals(atlas)) {
                throw new IllegalArgumentException("Saved Border source or atlas identity does not match the project");
            }
        }
    }

    private static String requireHash(final String value, final String label) {
        final String checked = Objects.requireNonNull(value, label);
        if (!checked.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException(label + " must be a lowercase SHA-256");
        }
        return checked;
    }
}
