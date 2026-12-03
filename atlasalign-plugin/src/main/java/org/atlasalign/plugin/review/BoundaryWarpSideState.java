package org.atlasalign.plugin.review;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.atlasalign.application.manual.BoundaryWarpCandidate;
import org.atlasalign.application.manual.BoundaryWarpPreview;
import org.atlasalign.application.manual.BoundaryWarpRequest;
import org.atlasalign.application.manual.ManualWarpSafetyReport;

/**
 * One side's transient Border draft and its last explicitly calculated result.
 * Editing this value never changes review history or starts a nonlinear solve.
 */
public record BoundaryWarpSideState(
        Optional<BoundaryWarpRequest> draft,
        Optional<BoundaryWarpPreview> preview,
        Optional<BoundaryWarpCandidate> candidate,
        boolean dirty,
        int pendingEditCount,
        Optional<String> calculatedDraftHash,
        Optional<ManualWarpSafetyReport> safetyReport,
        Set<String> manuallyEditedTargetIds) {

    public BoundaryWarpSideState(
            Optional<BoundaryWarpRequest> draft, Optional<BoundaryWarpPreview> preview,
            Optional<BoundaryWarpCandidate> candidate, boolean dirty, int pendingEditCount,
            Optional<String> calculatedDraftHash, Optional<ManualWarpSafetyReport> safetyReport) {
        this(draft, preview, candidate, dirty, pendingEditCount, calculatedDraftHash,
                safetyReport, Set.of());
    }

    public BoundaryWarpSideState withManuallyEditedTargets(final Set<String> identifiers) {
        return new BoundaryWarpSideState(draft, preview, candidate, dirty, pendingEditCount,
                calculatedDraftHash, safetyReport, identifiers);
    }

    public BoundaryWarpSideState {
        draft = Objects.requireNonNull(draft, "draft");
        preview = Objects.requireNonNull(preview, "preview");
        candidate = Objects.requireNonNull(candidate, "candidate");
        calculatedDraftHash = Objects.requireNonNull(
                calculatedDraftHash, "calculatedDraftHash");
        safetyReport = Objects.requireNonNull(
                safetyReport, "safetyReport");
        manuallyEditedTargetIds = Set.copyOf(manuallyEditedTargetIds);
        final Set<String> known = draft.stream().flatMap(request -> request.matches().stream())
                .map(match -> match.id()).collect(java.util.stream.Collectors.toSet());
        if (!known.containsAll(manuallyEditedTargetIds)) {
            throw new IllegalArgumentException("Edited target IDs must belong to this Border draft");
        }
        if (pendingEditCount < 0) {
            throw new IllegalArgumentException(
                    "Pending Border edit count must not be negative");
        }
        if (draft.isEmpty() && (preview.isPresent() || candidate.isPresent()
                || dirty || pendingEditCount != 0
                || calculatedDraftHash.isPresent()
                || safetyReport.isPresent())) {
            throw new IllegalArgumentException(
                    "An empty Border side cannot retain transient evaluation state");
        }
        if (preview.isPresent() && !sameRequestedPoints(
                draft.orElseThrow(), preview.orElseThrow().request())) {
            throw new IllegalArgumentException(
                    "Boundary-warp preview must match its displayed draft");
        }
        if (candidate.isPresent() && !sameRequestedPoints(
                draft.orElseThrow(), candidate.orElseThrow().request())) {
            throw new IllegalArgumentException(
                    "Boundary-warp candidate must match its displayed draft");
        }
        if (dirty && (preview.isPresent() || candidate.isPresent()
                || calculatedDraftHash.isPresent()
                || safetyReport.isPresent())) {
            throw new IllegalArgumentException(
                    "A dirty Border draft cannot expose a stale calculation");
        }
        if (!dirty && draft.isPresent()
                && (preview.isPresent() || candidate.isPresent()
                        || safetyReport.isPresent())
                && calculatedDraftHash.isEmpty()) {
            throw new IllegalArgumentException(
                    "A calculated Border result requires its exact draft hash");
        }
        if (calculatedDraftHash.isPresent()
                && !calculatedDraftHash.orElseThrow().equals(
                        draftHash(draft.orElseThrow()))) {
            throw new IllegalArgumentException(
                    "Calculated Border hash must match the current draft");
        }
    }

    public static BoundaryWarpSideState empty() {
        return new BoundaryWarpSideState(Optional.empty(), Optional.empty(),
                Optional.empty(), false, 0, Optional.empty(),
                Optional.empty());
    }

    /** A freshly prepared or edited draft that has not been calculated. */
    public static BoundaryWarpSideState dirtyDraft(
            final BoundaryWarpRequest request,
            final int pendingEditCount) {
        return new BoundaryWarpSideState(Optional.of(Objects.requireNonNull(
                request, "request")), Optional.empty(), Optional.empty(),
                true, pendingEditCount, Optional.empty(), Optional.empty());
    }

    /** Rebased handles can need a new calculation without containing a new edit. */
    public boolean hasUnappliedChanges() {
        if (!dirty || draft.isEmpty()) return false;
        final var request = draft.orElseThrow();
        if (request.priorWarp().isEmpty()) return true;
        final var installed = request.priorWarp().orElseThrow();
        final var border = installed.controls().stream().filter(control ->
                control.atlasSide() == request.targetSide()
                        && control.groupId().equals(org.atlasalign.application.manual.BoundaryWarpSolver.GROUP_ID))
                .toList();
        if (border.size() != request.matches().size()) return true;
        for (final var match : request.matches()) {
            final var baseline = request.baselineFor(match.id());
            final var control = border.stream().filter(value -> value.id().equals(baseline.controlId()))
                    .findFirst().orElse(null);
            if (control == null || !control.sourcePoint().equals(baseline.sourcePoint())
                    || match.included() == installed.constraints().releasedBorderControlIds().contains(control.id()))
                return true;
            if (match.included() && Math.hypot(
                    control.targetPoint().x() - match.tissuePreviewPoint().x(),
                    control.targetPoint().y() - match.tissuePreviewPoint().y()) > 1e-6) return true;
        }
        return false;
    }

    /** The result of exactly one explicit calculation for this exact draft. */
    public static BoundaryWarpSideState calculated(
            final BoundaryWarpRequest request,
            final BoundaryWarpPreview preview,
            final BoundaryWarpCandidate candidate,
            final ManualWarpSafetyReport safetyReport) {
        final BoundaryWarpRequest checked = Objects.requireNonNull(
                request, "request");
        return new BoundaryWarpSideState(Optional.of(checked),
                Optional.ofNullable(preview), Optional.ofNullable(candidate),
                false, 0, Optional.of(draftHash(checked)),
                Optional.ofNullable(safetyReport));
    }

    /** Exact transient identity; equality remains the authoritative apply gate. */
    public static String draftHash(final BoundaryWarpRequest request) {
        final String canonical = "boundary-warp-draft-v1\n"
                + Objects.requireNonNull(request, "request");
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance(
                    "SHA-256").digest(canonical.getBytes(
                            StandardCharsets.UTF_8)));
        } catch (final NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 is unavailable",
                    unavailable);
        }
    }

    private static boolean sameRequestedPoints(
            final BoundaryWarpRequest displayed,
            final BoundaryWarpRequest calculated) {
        // A bilateral calculation rebases the second side against the first
        // side's staged mesh. Its scientific precondition and installed
        // baseline therefore differ, while the reviewer-authored point set
        // remains identical.
        return displayed.targetSide() == calculated.targetSide()
                && displayed.contentRevision() == calculated.contentRevision()
                && displayed.orientation() == calculated.orientation()
                && displayed.sectionMode() == calculated.sectionMode()
                && displayed.matches().equals(calculated.matches());
    }
}
