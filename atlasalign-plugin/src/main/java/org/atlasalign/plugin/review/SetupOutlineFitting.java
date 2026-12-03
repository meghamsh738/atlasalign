package org.atlasalign.plugin.review;

import java.awt.geom.Area;
import java.awt.geom.Rectangle2D;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HexFormat;
import java.util.List;
import java.util.function.BooleanSupplier;
import org.atlasalign.application.AlignmentReviewContent;
import org.atlasalign.application.AlignmentReviewState;
import org.atlasalign.application.ManualWarpPrecondition;
import org.atlasalign.application.MaskRegistrationEngine;
import org.atlasalign.application.ReviewEdit;
import org.atlasalign.application.ReviewSectionMode;
import org.atlasalign.application.manual.ManualHemisphereWarp2D.AtlasSide;
import org.atlasalign.atlas.AtlasCoronalPlane;
import org.atlasalign.core.AffineTransform2D;
import org.atlasalign.core.BinaryMask;
import org.atlasalign.core.Point2D;

/** Component selection and atomic installation around the pure affine fitter. */
final class SetupOutlineFitting {
    private static final double MINIMUM_DISJOINED_SIDE_FRACTION = 0.10;

    record Result(ReviewEdit edit, double boundaryRmsPixels) { }

    record DisjoinedComponents(BinaryMask tissueForAtlasLeft,
            BinaryMask tissueForAtlasRight) { }

    static Result calculate(final AlignmentReviewState state, final AtlasCoronalPlane plane,
            final BooleanSupplier cancelled) {
        final var content = state.content();
        final var support = content.reviewedTissueSupport().orElseThrow(() ->
                new IllegalArgumentException("Draw a section outline before Auto-fit to section"));
        final var target = support.supportMask();
        final var engine = new MaskRegistrationEngine();
        final var shared = state.preOutlineAtlasToPreview();
        final var mode = content.reviewSectionMode();
        if (mode != ReviewSectionMode.DISJOINED) {
            final AtlasSide side = mode == ReviewSectionMode.HALF
                    ? PlacedAtlasSideSupport.visibleHalfSide(state) : null;
            final var source = atlasMask(plane, side);
            final var destination = side == null ? target
                    : nearestComponent(components(target), shared.apply(centroid(source)));
            final var fit = engine.fitManualExterior(source, destination, shared, cancelled);
            requireOverlap(fit.overlap());
            return new Result(new ReviewEdit.ApplySetupOutlineFit(ManualWarpPrecondition.capture(state),
                    shared.inverse().andThen(fit.atlasToPreview()), content.manualSidePlacement(),
                    fit.inputHash()), fit.boundaryRmsPixels());
        }
        final var leftMask = atlasMask(plane, AtlasSide.LEFT);
        final var rightMask = atlasMask(plane, AtlasSide.RIGHT);
        final var leftCurrent = shared.andThen(content.manualSidePlacement().transform(AtlasSide.LEFT));
        final var rightCurrent = shared.andThen(content.manualSidePlacement().transform(AtlasSide.RIGHT));
        final var leftCentre = leftCurrent.apply(centroid(leftMask));
        final var rightCentre = rightCurrent.apply(centroid(rightMask));
        final var matched = matchDisjoinedComponents(target, leftCentre, rightCentre);
        final var leftFit = engine.fitManualExterior(leftMask, matched.tissueForAtlasLeft(), leftCurrent, cancelled);
        final var rightFit = engine.fitManualExterior(rightMask, matched.tissueForAtlasRight(), rightCurrent, cancelled);
        requireOverlap(leftFit.overlap());
        requireOverlap(rightFit.overlap());
        final Area intersection = mappedArea(leftMask, leftFit.atlasToPreview());
        intersection.intersect(mappedArea(rightMask, rightFit.atlasToPreview()));
        if (!intersection.isEmpty()) throw new IllegalArgumentException(
                "The fitted atlas halves overlap. Correct the separate section outlines or starting side placement.");
        var placement = content.manualSidePlacement().withFlexibleAffine();
        placement = placement.withTransform(AtlasSide.LEFT, placement.transform(AtlasSide.LEFT)
                .andThen(leftCurrent.inverse().andThen(leftFit.atlasToPreview())));
        placement = placement.withTransform(AtlasSide.RIGHT, placement.transform(AtlasSide.RIGHT)
                .andThen(rightCurrent.inverse().andThen(rightFit.atlasToPreview())));
        return new Result(new ReviewEdit.ApplySetupOutlineFit(ManualWarpPrecondition.capture(state),
                AlignmentReviewContent.identityPreviewAdjustment(), placement,
                combinedHash(leftFit.inputHash(), rightFit.inputHash())),
                Math.max(leftFit.boundaryRmsPixels(), rightFit.boundaryRmsPixels()));
    }

    static BinaryMask atlasMask(final AtlasCoronalPlane plane, final AtlasSide side) {
        final int[] labels = plane.annotationId();
        final BitSet bits = new BitSet(labels.length);
        final double midline = (plane.width() - 1.0) * .5;
        for (int i = 0; i < labels.length; i++) {
            if (labels[i] != 0 && (side == null || (i % plane.width() < midline) == (side == AtlasSide.LEFT)))
                bits.set(i);
        }
        return BinaryMask.fromBitSet(plane.width(), plane.height(), bits);
    }

    /**
     * Assigns the two largest substantial connected tissue pieces to the
     * nearest currently placed atlas halves. Small detached segmentation
     * specks are not valid hemisphere targets, even when their centroids are
     * closer to an atlas half than the actual tissue piece.
     */
    static DisjoinedComponents matchDisjoinedComponents(final BinaryMask support,
            final Point2D atlasLeftCentre, final Point2D atlasRightCentre) {
        final List<BinaryMask> connected = components(support);
        if (connected.size() < 2) throw new IllegalArgumentException(
                "Disjoined Auto-fit needs two separate tissue pieces, one for each atlas half");

        BinaryMask left = null;
        BinaryMask right = null;
        for (final BinaryMask component : connected) {
            final Point2D centre = centroid(component);
            final double leftDistance = distance(atlasLeftCentre, centre);
            final double rightDistance = distance(atlasRightCentre, centre);
            if (leftDistance + 1e-9 < rightDistance) {
                if (left == null || component.foregroundCount() > left.foregroundCount()) left = component;
            } else if (rightDistance + 1e-9 < leftDistance) {
                if (right == null || component.foregroundCount() > right.foregroundCount()) right = component;
            }
        }
        if (left == null || right == null) throw new IllegalArgumentException(
                "Disjoined Auto-fit could not find one substantial tissue piece near each atlas half. "
                        + "Correct the section outline or choose Full/Half mode.");

        final double total = support.foregroundCount();
        final double minimumRequired = Math.max(32,
                total * MINIMUM_DISJOINED_SIDE_FRACTION);
        if (left.foregroundCount() < minimumRequired
                || right.foregroundCount() < minimumRequired) {
            throw new IllegalArgumentException(
                    "Disjoined Auto-fit needs two substantial tissue pieces, one for each atlas half. "
                            + "Correct the section outline or choose Full/Half mode.");
        }
        return new DisjoinedComponents(left, right);
    }

    private static List<BinaryMask> components(final BinaryMask mask) {
        final List<BinaryMask> result = new ArrayList<>();
        final BitSet remaining = mask.copyBits();
        final int width = mask.width();
        final int height = mask.height();
        final int pixelCount = Math.multiplyExact(width, height);
        final ArrayDeque<Integer> queue = new ArrayDeque<>();
        for (int start = remaining.nextSetBit(0); start >= 0; start = remaining.nextSetBit(start + 1)) {
            final BitSet bits = new BitSet(pixelCount);
            remaining.clear(start);
            queue.add(start);
            while (!queue.isEmpty()) {
                final int current = queue.removeFirst();
                bits.set(current);
                final int x = current % width;
                final int y = current / width;
                if (x > 0) enqueue(current - 1, remaining, queue);
                if (x + 1 < width) enqueue(current + 1, remaining, queue);
                if (y > 0) enqueue(current - width, remaining, queue);
                if (y + 1 < height) enqueue(current + width, remaining, queue);
            }
            result.add(BinaryMask.fromBitSet(width, height, bits));
        }
        if (result.isEmpty()) throw new IllegalArgumentException("Draw a valid section outline before Auto-fit");
        return result;
    }

    private static void enqueue(final int index,
            final BitSet remaining, final ArrayDeque<Integer> queue) {
        if (remaining.get(index)) {
            remaining.clear(index);
            queue.addLast(index);
        }
    }

    private static BinaryMask nearestComponent(final List<BinaryMask> masks, final Point2D centre) {
        return masks.stream().min(java.util.Comparator.comparingDouble(mask -> distance(centre, centroid(mask))))
                .orElseThrow();
    }

    private static Point2D centroid(final BinaryMask mask) {
        if (mask.isEmpty()) throw new IllegalArgumentException("The selected atlas side has no outline on this plane");
        double x = 0, y = 0;
        final BitSet pixels = mask.copyBits();
        for (int i = pixels.nextSetBit(0); i >= 0; i = pixels.nextSetBit(i + 1)) {
            x += i % mask.width(); y += i / mask.width();
        }
        return new Point2D(x / mask.foregroundCount(), y / mask.foregroundCount());
    }

    private static double distance(final Point2D a, final Point2D b) {
        return Math.hypot(a.x() - b.x(), a.y() - b.y());
    }

    private static void requireOverlap(final double overlap) {
        if (!Double.isFinite(overlap) || overlap <= 0)
            throw new IllegalArgumentException("No valid overlapping outline fit was found; correct the section outline");
    }

    private static Area mappedArea(final BinaryMask mask, final AffineTransform2D transform) {
        final Area area = new Area();
        for (int y = 0; y < mask.height(); y++) {
            int x = 0;
            while (x < mask.width()) {
                while (x < mask.width() && !mask.contains(x, y)) x++;
                final int first = x;
                while (x < mask.width() && mask.contains(x, y)) x++;
                if (x > first) area.add(new Area(new Rectangle2D.Double(first - .5, y - .5, x - first, 1)));
            }
        }
        area.transform(new java.awt.geom.AffineTransform(transform.m00(), transform.m10(),
                transform.m01(), transform.m11(), transform.m02(), transform.m12()));
        return area;
    }

    private static String combinedHash(final String left, final String right) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest((left + ":" + right).getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }
}
