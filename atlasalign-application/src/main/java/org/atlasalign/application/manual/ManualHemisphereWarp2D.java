package org.atlasalign.application.manual;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Supplier;
import org.atlasalign.application.AtlasOrientation;
import org.atlasalign.application.ReviewSectionMode;
import org.atlasalign.core.CoordinateSpace2D;
import org.atlasalign.core.Point2D;

/**
 * Immutable reviewer-controlled, hemisphere-local deformation in preview
 * pixel space.
 *
 * <p>Controls retain their atlas-left/atlas-right meaning. Confirmed atlas
 * orientation maps that anatomical side to an image side. The production
 * field is a deterministic piecewise-affine map on a hidden reduced lattice.
 * Reviewer controls may lie on the suggested tissue boundary or in the
 * interior; their influence has compact local support. The preview edge,
 * anatomical seam, and opposite side remain identity. This class never
 * infers reflection, laterality, atlas level,
 * or an automatic result, and it never reads or changes source pixels.</p>
 */
public final class ManualHemisphereWarp2D {

    public static final String ALGORITHM_REVISION =
            "reviewer-controlled-side-local-compact-pwa-v4-border-preserving-refinement";
    public static final String CONSTRAINED_ALGORITHM_REVISION =
            "reviewer-constrained-harmonic-pwa-v1";
    public static final String FLEXIBLE_ALGORITHM_REVISION =
            "reviewer-flexible-nonfolding-harmonic-pwa-v1";
    public static final String PIXEL_CENTER_CONVENTION =
            "top-left-pixel-center-is-(0,0)";
    public static final int MINIMUM_CONTROLS_PER_SIDE = 4;
    /**
     * Dense reviewer groups deliberately match Fiji-style polygon editing:
     * one regular interior grid or one anatomy outline may expose up to 64
     * independently draggable vertices.
     */
    public static final int MAXIMUM_CONTROLS_PER_GROUP = 64;
    public static final int MAXIMUM_BOUNDARY_CONTROLS_PER_SIDE = 48;
    /** Four dense refinement groups may coexist on one anatomical side. */
    public static final int MAXIMUM_REFINEMENT_CONTROLS_PER_SIDE = 256;
    public static final int MAXIMUM_CONTROLS_PER_SIDE = 304;
    /** Default regular-interior density; structure groups may use four. */
    public static final int DEFAULT_CONTROLS_PER_SIDE = 24;
    public static final int MAXIMUM_MESH_TRIANGLES = 64000;
    private static final int MAXIMUM_QUALITY_TRIANGLES = 40000;
    public static final int SNAPSHOT_FORMAT_VERSION = 1;
    public static final int MAXIMUM_SNAPSHOT_VERTICES = MAXIMUM_MESH_TRIANGLES * 3;

    private static final double MINIMUM_LOCAL_SUPPORT_FRACTION = 0.08;
    private static final double MAXIMUM_LOCAL_SUPPORT_FRACTION = 0.14;

    private static final double MAXIMUM_SAMPLED_DISPLACEMENT_FRACTION = 0.25;
    private static final double MINIMUM_JACOBIAN_DETERMINANT = 0.20;
    private static final double MINIMUM_SINGULAR_VALUE = 0.30;
    private static final double MAXIMUM_SINGULAR_VALUE = 3.0;
    private static final double MAXIMUM_ANISOTROPY = 3.0;
    private static final double ROUND_TRIP_TOLERANCE = 1e-6;
    private static final double SIDE_EPSILON = 1e-9;
    private static final int TOPOLOGY_CACHE_CAPACITY = 12;
    private static final Map<String, MeshTopology> TOPOLOGY_CACHE =
            new LinkedHashMap<>(16, 0.75f, true);
    private static long topologyBuildCount;

    private final AtlasOrientation orientation;
    private final ReviewSectionMode reviewSectionMode;
    private final MidlineSegment imageMidline;
    private final List<Point2D> imageMidlinePath;
    private final int previewWidth;
    private final int previewHeight;
    private final double seamWidth;
    private final Diagnostics diagnostics;
    private final MeshState meshState;
    private final ManualWarpConstraints constraintState;

    /** One recorded source vertex and its already-solved displacement. */
    public record VertexSnapshot(Point2D source, double displacementX,
            double displacementY, boolean fixed) {
        public VertexSnapshot {
            source = Objects.requireNonNull(source, "source");
            if (!allFinite(displacementX, displacementY)) {
                throw new IllegalArgumentException("Saved mesh displacements must be finite");
            }
        }
    }

    /** Ordered source-mesh triangle indices; no topology is regenerated. */
    public record TriangleIndices(int a, int b, int c) {
        public TriangleIndices {
            if (a < 0 || b < 0 || c < 0 || a == b || b == c || c == a) {
                throw new IllegalArgumentException("Saved mesh triangle indices must be distinct and non-negative");
            }
        }
    }

    public record SideSnapshot(AtlasSide atlasSide, ImageSide imageSide,
            List<Point2D> polygon, List<VertexSnapshot> vertices,
            List<TriangleIndices> triangles, List<ManualWarpControl> controls,
            boolean locallySupported) {
        public SideSnapshot {
            atlasSide = Objects.requireNonNull(atlasSide, "atlasSide");
            imageSide = Objects.requireNonNull(imageSide, "imageSide");
            polygon = snapshotList(polygon, 3, MAXIMUM_SNAPSHOT_VERTICES, "polygon");
            vertices = snapshotList(vertices, 3, MAXIMUM_SNAPSHOT_VERTICES, "vertices");
            triangles = snapshotList(triangles, 1, MAXIMUM_MESH_TRIANGLES, "triangles");
            controls = snapshotList(controls, 0, MAXIMUM_CONTROLS_PER_SIDE, "controls");
            if (!controls.isEmpty() && controls.size() < MINIMUM_CONTROLS_PER_SIDE) {
                throw new IllegalArgumentException("An active saved side requires at least four controls");
            }
            for (final TriangleIndices triangle : triangles) {
                if (triangle.a() >= vertices.size() || triangle.b() >= vertices.size()
                        || triangle.c() >= vertices.size()) {
                    throw new IllegalArgumentException("Saved mesh triangle index exceeds the vertex count");
                }
            }
            for (final ManualWarpControl control : controls) {
                if (control.atlasSide() != atlasSide) {
                    throw new IllegalArgumentException("Saved controls must belong to their recorded side");
                }
            }
            requireTypedCapacity(atlasSide, controls);
        }
    }

    /**
     * Exact solved state. The nullable outline represents the historic FULL
     * boundary-authoritative domain; absent side entries remain exact identity.
     */
    public record Snapshot(int formatVersion, AtlasOrientation orientation,
            ReviewSectionMode reviewSectionMode, MidlineSegment imageMidline,
            List<Point2D> imageMidlinePath, int previewWidth, int previewHeight,
            double seamWidth, Diagnostics diagnostics, List<SideSnapshot> sides,
            BoundaryAuthoritativeTransform2D.Snapshot outline, String snapshotSha256,
            ManualWarpConstraints constraints, ManualWarpValidationPolicy validationPolicy) {
        public Snapshot(int formatVersion, AtlasOrientation orientation, ReviewSectionMode reviewSectionMode,
                MidlineSegment imageMidline, List<Point2D> imageMidlinePath, int previewWidth, int previewHeight,
                double seamWidth, Diagnostics diagnostics, List<SideSnapshot> sides,
                BoundaryAuthoritativeTransform2D.Snapshot outline, String snapshotSha256,
                ManualWarpConstraints constraints) {
            this(formatVersion, orientation, reviewSectionMode, imageMidline, imageMidlinePath,
                    previewWidth, previewHeight, seamWidth, diagnostics, sides, outline, snapshotSha256,
                    constraints, ManualWarpValidationPolicy.LEGACY_BOUNDED);
        }

        public Snapshot(
                int formatVersion,
                AtlasOrientation orientation,
                ReviewSectionMode reviewSectionMode,
                MidlineSegment imageMidline,
                List<Point2D> imageMidlinePath,
                int previewWidth,
                int previewHeight,
                double seamWidth,
                Diagnostics diagnostics,
                List<SideSnapshot> sides,
                BoundaryAuthoritativeTransform2D.Snapshot outline,
                String snapshotSha256) {
            this(
                    formatVersion,
                    orientation,
                    reviewSectionMode,
                    imageMidline,
                    imageMidlinePath,
                    previewWidth,
                    previewHeight,
                    seamWidth,
                    diagnostics,
                    sides,
                    outline,
                    snapshotSha256,
                    null);
        }

        public Snapshot {
            if (formatVersion != 1 && formatVersion != 2 && formatVersion != 3) {
                throw new IllegalArgumentException("Unsupported hemisphere mesh snapshot version");
            }
            validationPolicy = validationPolicy == null && formatVersion < 3
                    ? ManualWarpValidationPolicy.LEGACY_BOUNDED
                    : Objects.requireNonNull(validationPolicy, "validationPolicy");
            orientation = Objects.requireNonNull(orientation, "orientation");
            reviewSectionMode = Objects.requireNonNull(reviewSectionMode, "reviewSectionMode");
            imageMidline = Objects.requireNonNull(imageMidline, "imageMidline");
            imageMidlinePath = snapshotList(imageMidlinePath, 2,
                    MAXIMUM_SNAPSHOT_VERTICES, "imageMidlinePath");
            sides = snapshotList(sides, 1, AtlasSide.values().length, "sides");
            diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
            snapshotSha256 = Objects.requireNonNull(snapshotSha256, "snapshotSha256");
            if (!orientation.confirmed() || previewWidth <= 1 || previewHeight <= 1
                    || !Double.isFinite(seamWidth) || seamWidth <= 0
                    || !imageMidlinePath.get(0).equals(imageMidline.dorsal())
                    || !imageMidlinePath.get(imageMidlinePath.size() - 1).equals(imageMidline.ventral())
                    || !(ALGORITHM_REVISION.equals(diagnostics.algorithmRevision())
                            || CONSTRAINED_ALGORITHM_REVISION.equals(
                                    diagnostics.algorithmRevision())
                            || FLEXIBLE_ALGORITHM_REVISION.equals(diagnostics.algorithmRevision()))
                    || !PIXEL_CENTER_CONVENTION.equals(diagnostics.pixelCenterConvention())
                    || diagnostics.orientation() != orientation
                    || !diagnostics.imageMidline().equals(imageMidline)
                    || diagnostics.previewWidth() != previewWidth || diagnostics.previewHeight() != previewHeight
                    || Double.compare(diagnostics.seamWidth(), seamWidth) != 0
                    || !snapshotSha256.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException("Saved hemisphere mesh metadata is inconsistent");
            }
            if ((formatVersion >= 2) != (constraints != null)
                    || (formatVersion == 2) != CONSTRAINED_ALGORITHM_REVISION.equals(diagnostics.algorithmRevision())
                    || (formatVersion == 3) != FLEXIBLE_ALGORITHM_REVISION.equals(diagnostics.algorithmRevision())
                    || validationPolicy != policyForAlgorithm(diagnostics.algorithmRevision())) {
                throw new IllegalArgumentException(
                        "Saved mesh constraint version does not match its solver");
            }
            int previousSide = -1;
            int triangleCount = 0;
            final Set<String> controlIds = new HashSet<>();
            int leftCount = 0;
            int rightCount = 0;
            for (final SideSnapshot side : sides) {
                if (side.atlasSide().ordinal() <= previousSide
                        || side.imageSide() != imageSideFor(side.atlasSide(), orientation)) {
                    throw new IllegalArgumentException("Saved mesh sides must be unique, ordered, and correctly oriented");
                }
                previousSide = side.atlasSide().ordinal();
                triangleCount = Math.addExact(triangleCount, side.triangles().size());
                for (final ManualWarpControl control : side.controls()) {
                    if (!controlIds.add(control.id())) {
                        throw new IllegalArgumentException("Saved control IDs must be unique");
                    }
                }
                if (side.atlasSide() == AtlasSide.LEFT) {
                    leftCount = side.controls().size();
                } else {
                    rightCount = side.controls().size();
                }
            }
            if (constraints != null)
                constraints.validateControls(
                        sides.stream().flatMap(side -> side.controls().stream()).toList());
            if (triangleCount > MAXIMUM_MESH_TRIANGLES
                    || diagnostics.meshTriangleCount() != triangleCount
                    || diagnostics.atlasLeftControlCount() != leftCount
                    || diagnostics.atlasRightControlCount() != rightCount
                    || (outline == null && !diagnostics.outlineContentSha256().isEmpty())
                    || (outline != null && (reviewSectionMode != ReviewSectionMode.FULL
                    || outline.diagnostics().previewWidth() != previewWidth
                    || outline.diagnostics().previewHeight() != previewHeight
                    || !diagnostics.outlineContentSha256().equals(outline.diagnostics().contentSha256())))) {
                throw new IllegalArgumentException("Saved hemisphere mesh counts or outline identity do not match");
            }
        }
    }

    public Snapshot snapshot() {
        final List<SideSnapshot> sides = meshState.meshes.values().stream()
                .map(MeshSide::snapshot).toList();
        final BoundaryAuthoritativeTransform2D.Snapshot outline = meshState.outline == null
                ? null : meshState.outline.snapshot();
        final Snapshot unsigned = new Snapshot(
                        validationPolicy().bounded() ? (constraintState == null ? 1 : 2) : 3, orientation,
                reviewSectionMode, imageMidline, imageMidlinePath, previewWidth, previewHeight,
                seamWidth, diagnostics, sides, outline, "0".repeat(64),
                        constraintState, validationPolicy());
        return new Snapshot(unsigned.formatVersion(), orientation, reviewSectionMode,
                imageMidline, imageMidlinePath, previewWidth, previewHeight, seamWidth,
                diagnostics, sides, outline, snapshotHash(unsigned),
                constraintState, validationPolicy());
    }

    /** Copies saved solved patches directly and rebuilds only runtime indexes. */
    public static ManualHemisphereWarp2D restore(final Snapshot snapshot) {
        final Snapshot saved = Objects.requireNonNull(snapshot, "snapshot");
        if (!snapshotHash(saved).equals(saved.snapshotSha256())) {
            throw new IllegalArgumentException("Saved hemisphere snapshot hash does not match");
        }
        final BoundaryAuthoritativeTransform2D outline = saved.outline() == null
                ? null : BoundaryAuthoritativeTransform2D.restore(saved.outline());
        if (outline != null && !outline.hemisphereMidlinePath().equals(saved.imageMidlinePath())) {
            throw new IllegalArgumentException("Saved hemisphere midline does not match its exact outline");
        }
        final EnumMap<AtlasSide, MeshSide> meshes = new EnumMap<>(AtlasSide.class);
        final double diagonal = Math.hypot(saved.previewWidth(), saved.previewHeight());
        for (final SideSnapshot side : saved.sides()) {
            meshes.put(side.atlasSide(), new MeshSide(side, saved.imageMidline(), diagonal, saved.constraints(), saved.validationPolicy()));
        }
        final List<ManualWarpControl> controls = saved.sides().stream()
                .flatMap(side -> side.controls().stream()).toList();
        final MeshState state = outline == null
                ? new MeshState(saved.previewWidth(), saved.previewHeight(), saved.orientation(),
                        saved.reviewSectionMode(), saved.imageMidline(), saved.imageMidlinePath(), meshes, controls)
                : new MeshState(outline, saved.orientation(), saved.imageMidline(),
                        saved.imageMidlinePath(), meshes, controls);
        if (!constraintHash(state.contentSha256(), saved.constraints(), saved.validationPolicy()).equals(saved.diagnostics().contentSha256())) {
            throw new IllegalArgumentException("Saved hemisphere geometry hash does not match");
        }
        final MeshAudit audit = state.audit(diagonal);
        final Diagnostics recorded = saved.diagnostics();
        final Diagnostics audited = new Diagnostics(
                        recorded.algorithmRevision(), PIXEL_CENTER_CONVENTION,
                saved.orientation(), saved.imageMidline(), saved.previewWidth(), saved.previewHeight(),
                saved.seamWidth(), recorded.atlasLeftControlCount(), recorded.atlasRightControlCount(),
                audit.minimumDeterminant(), audit.minimumSingularValue(), audit.maximumSingularValue(),
                audit.maximumAnisotropy(), audit.maximumDisplacement(), audit.maximumRoundTripError(),
                        constraintHash(state.contentSha256(), saved.constraints(), saved.validationPolicy()), state.triangleCount(), recorded.outlineContentSha256(), recorded.solveNanos());
        if (!audited.equals(recorded)) {
            throw new IllegalArgumentException("Saved hemisphere diagnostics do not match the audited mesh");
        }
        return new ManualHemisphereWarp2D(saved.orientation(), saved.reviewSectionMode(),
                saved.imageMidline(), saved.imageMidlinePath(), saved.previewWidth(), saved.previewHeight(),
                saved.seamWidth(), recorded, state,
                saved.constraints());
    }

    private static <T> List<T> snapshotList(final List<T> values,
            final int minimum, final int maximum, final String name) {
        Objects.requireNonNull(values, name);
        if (values.size() < minimum || values.size() > maximum) {
            throw new IllegalArgumentException("Saved " + name + " count is out of bounds");
        }
        return List.copyOf(values);
    }

    /** Full snapshot digest supplements the historic, narrower mesh identity. */
    private static String snapshotHash(final Snapshot saved) {
        final MessageDigest digest = sha256();
        updateString(digest, "atlasalign-hemisphere-snapshot");
        updateInt(digest, saved.formatVersion());
        if (saved.formatVersion() >= 3) updateString(digest, saved.validationPolicy().name());
        updateString(digest, saved.orientation().name());
        updateString(digest, saved.reviewSectionMode().name());
        updateSnapshotPoint(digest, saved.imageMidline().dorsal());
        updateSnapshotPoint(digest, saved.imageMidline().ventral());
        updateInt(digest, saved.imageMidlinePath().size());
        saved.imageMidlinePath().forEach(point -> updateSnapshotPoint(digest, point));
        updateInt(digest, saved.previewWidth());
        updateInt(digest, saved.previewHeight());
        updateSnapshotDouble(digest, saved.seamWidth());
        final Diagnostics diagnostics = saved.diagnostics();
        updateString(digest, diagnostics.algorithmRevision());
        updateString(digest, diagnostics.pixelCenterConvention());
        updateString(digest, diagnostics.contentSha256());
        updateString(digest, diagnostics.outlineContentSha256());
        updateInt(digest, diagnostics.atlasLeftControlCount());
        updateInt(digest, diagnostics.atlasRightControlCount());
        updateInt(digest, diagnostics.meshTriangleCount());
        for (final double value : new double[]{diagnostics.minimumJacobianDeterminant(),
                diagnostics.minimumSingularValue(), diagnostics.maximumSingularValue(),
                diagnostics.maximumAnisotropy(), diagnostics.maximumDisplacement(),
                diagnostics.maximumInverseRoundTripError()}) {
            updateSnapshotDouble(digest, value);
        }
        digest.update(ByteBuffer.allocate(Long.BYTES).putLong(diagnostics.solveNanos()).array());
        updateInt(digest, saved.sides().size());
        for (final SideSnapshot side : saved.sides()) {
            updateString(digest, side.atlasSide().name());
            updateString(digest, side.imageSide().name());
            digest.update((byte) (side.locallySupported() ? 1 : 0));
            updateInt(digest, side.polygon().size());
            side.polygon().forEach(point -> updateSnapshotPoint(digest, point));
            updateInt(digest, side.vertices().size());
            for (final VertexSnapshot vertex : side.vertices()) {
                updateSnapshotPoint(digest, vertex.source());
                updateSnapshotDouble(digest, vertex.displacementX());
                updateSnapshotDouble(digest, vertex.displacementY());
                digest.update((byte) (vertex.fixed() ? 1 : 0));
            }
            updateInt(digest, side.triangles().size());
            for (final TriangleIndices triangle : side.triangles()) {
                updateInt(digest, triangle.a());
                updateInt(digest, triangle.b());
                updateInt(digest, triangle.c());
            }
            updateInt(digest, side.controls().size());
            for (final ManualWarpControl control : side.controls()) {
                updateString(digest, control.id());
                updateString(digest, control.atlasSide().name());
                updateString(digest, control.origin().name());
                updateString(digest, control.groupId());
                updateString(digest, control.structureAcronym());
                updateSnapshotPoint(digest, control.sourcePoint());
                updateSnapshotPoint(digest, control.targetPoint());
            }
        }
        if (saved.constraints() != null) {
            var constraints = saved.constraints();
            updateInt(digest, constraints.anchoredControlIds().size());
            constraints.anchoredControlIds().stream()
                    .sorted()
                    .forEach(id -> updateString(digest, id));
            updateInt(digest, constraints.releasedBorderControlIds().size());
            constraints.releasedBorderControlIds().stream()
                    .sorted()
                    .forEach(id -> updateString(digest, id));
            updateInt(digest, constraints.boundaryAnchors().size());
            for (var anchor : constraints.boundaryAnchors()) {
                updateString(digest, anchor.side().name());
                updateSnapshotPoint(digest, anchor.source());
                updateSnapshotPoint(digest, anchor.target());
            }
        }
        digest.update((byte) (saved.outline() == null ? 0 : 1));
        if (saved.outline() != null) {
            final BoundaryAuthoritativeTransform2D.Diagnostics boundary = saved.outline().diagnostics();
            updateInt(digest, saved.outline().formatVersion());
            // Boundary restore independently verifies its complete geometry hash.
            updateString(digest, boundary.contentSha256());
            updateString(digest, boundary.algorithmRevision());
            updateString(digest, boundary.pixelCenterConvention());
            updateInt(digest, boundary.previewWidth());
            updateInt(digest, boundary.previewHeight());
            updateInt(digest, boundary.commonBoundaryVertexCount());
            updateInt(digest, boundary.atlasCanonicalTriangleCount());
            updateInt(digest, boundary.tissueCanonicalTriangleCount());
            updateInt(digest, boundary.commonRefinedTriangleCount());
            for (final double value : new double[]{boundary.maximumBoundaryErrorPixels(),
                    boundary.minimumSourceSignedDoubleArea(), boundary.minimumTargetSignedDoubleArea(),
                    boundary.sourceMeshArea(), boundary.atlasPolygonArea(), boundary.targetMeshArea(),
                    boundary.tissuePolygonArea()}) {
                updateSnapshotDouble(digest, value);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static void updateSnapshotPoint(final MessageDigest digest, final Point2D point) {
        updateSnapshotDouble(digest, point.x());
        updateSnapshotDouble(digest, point.y());
    }

    private static void updateSnapshotDouble(final MessageDigest digest, final double value) {
        digest.update(ByteBuffer.allocate(Long.BYTES).putLong(Double.doubleToRawLongBits(value)).array());
    }

    private ManualHemisphereWarp2D(
            final AtlasOrientation orientation,
            final ReviewSectionMode reviewSectionMode,
            final MidlineSegment imageMidline,
            final List<Point2D> imageMidlinePath,
            final int previewWidth,
            final int previewHeight,
            final double seamWidth,
            final Diagnostics diagnostics,
            final MeshState meshState) {
        this(
                orientation,
                reviewSectionMode,
                imageMidline,
                imageMidlinePath,
                previewWidth,
                previewHeight,
                seamWidth,
                diagnostics,
                meshState,
                null);
    }

    private ManualHemisphereWarp2D(
            AtlasOrientation orientation,
            ReviewSectionMode reviewSectionMode,
            MidlineSegment imageMidline,
            List<Point2D> imageMidlinePath,
            int previewWidth,
            int previewHeight,
            double seamWidth,
            Diagnostics diagnostics,
            MeshState meshState,
            ManualWarpConstraints constraints) {
        this.constraintState = constraints;
        this.orientation = Objects.requireNonNull(orientation, "orientation");
        this.reviewSectionMode = Objects.requireNonNull(
                reviewSectionMode, "reviewSectionMode");
        this.imageMidline = Objects.requireNonNull(
                imageMidline, "imageMidline");
        this.imageMidlinePath = List.copyOf(Objects.requireNonNull(
                imageMidlinePath, "imageMidlinePath"));
        if (this.imageMidlinePath.size() < 2
                || !this.imageMidlinePath.get(0).equals(
                        imageMidline.dorsal())
                || !this.imageMidlinePath.get(
                        this.imageMidlinePath.size() - 1).equals(
                        imageMidline.ventral())) {
            throw new IllegalArgumentException(
                    "Mapped midline path must retain its dorsal/ventral endpoints");
        }
        this.previewWidth = previewWidth;
        this.previewHeight = previewHeight;
        this.seamWidth = seamWidth;
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
        this.meshState = Objects.requireNonNull(meshState, "meshState");
    }

    private static String constraintHash(String meshHash, ManualWarpConstraints constraints) {
        if (constraints == null) return meshHash;
        var digest = sha256();
        updateString(digest, meshHash);
        constraints.anchoredControlIds().stream()
                .sorted()
                .forEach(id -> updateString(digest, "pin:" + id));
        constraints.releasedBorderControlIds().stream()
                .sorted()
                .forEach(id -> updateString(digest, "release:" + id));
        for (var a : constraints.boundaryAnchors()) {
            updateString(digest, a.side().name());
            updateSnapshotPoint(digest, a.source());
            updateSnapshotPoint(digest, a.target());
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static ManualWarpValidationPolicy policyForAlgorithm(final String algorithm) {
        return FLEXIBLE_ALGORITHM_REVISION.equals(algorithm)
                ? ManualWarpValidationPolicy.FLEXIBLE_NONFOLDING : ManualWarpValidationPolicy.LEGACY_BOUNDED;
    }

    public ManualWarpValidationPolicy validationPolicy() {
        return policyForAlgorithm(diagnostics.algorithmRevision());
    }

    private static String constraintHash(String meshHash, ManualWarpConstraints constraints,
            ManualWarpValidationPolicy policy) {
        final String geometryHash = constraintHash(meshHash, constraints);
        if (policy.bounded()) return geometryHash;
        final var digest = sha256();
        updateString(digest, geometryHash);
        updateString(digest, policy.name());
        updateString(digest, FLEXIBLE_ALGORITHM_REVISION);
        return HexFormat.of().formatHex(digest.digest());
    }

    /** Measurements outside the historic quality limits are advisory for flexible fits. */
    public List<ManualWarpSafetyReport> distortionWarnings() {
        if (validationPolicy().bounded()) return List.of();
        final var warnings = new ArrayList<ManualWarpSafetyReport>();
        for (final var mesh : meshState.meshes.values()) {
            final var audit = mesh.audit(mesh.previewDiagonal);
            addDistortionWarning(warnings, ManualWarpSafetyGate.DETERMINANT, audit.minimumDeterminant(),
                    MINIMUM_JACOBIAN_DETERMINANT, true, mesh.atlasSide, audit, "Strong local compression");
            addDistortionWarning(warnings, ManualWarpSafetyGate.MINIMUM_SINGULAR_VALUE, audit.minimumSingularValue(),
                    MINIMUM_SINGULAR_VALUE, true, mesh.atlasSide, audit, "Strong directional compression");
            addDistortionWarning(warnings, ManualWarpSafetyGate.MAXIMUM_SINGULAR_VALUE, audit.maximumSingularValue(),
                    MAXIMUM_SINGULAR_VALUE, false, mesh.atlasSide, audit, "Strong local stretching");
            addDistortionWarning(warnings, ManualWarpSafetyGate.ANISOTROPY, audit.maximumAnisotropy(),
                    MAXIMUM_ANISOTROPY, false, mesh.atlasSide, audit, "Unequal directional stretching");
            addDistortionWarning(warnings, ManualWarpSafetyGate.DISPLACEMENT, audit.maximumDisplacement(),
                    MAXIMUM_SAMPLED_DISPLACEMENT_FRACTION * mesh.previewDiagonal, false, mesh.atlasSide, audit,
                    "Large displacement");
        }
        return List.copyOf(warnings);
    }

    private static void addDistortionWarning(List<ManualWarpSafetyReport> warnings, ManualWarpSafetyGate gate,
            double value, double threshold, boolean lower, AtlasSide side, MeshAudit audit, String detail) {
        if (lower ? value < threshold : value > threshold)
            warnings.add(ManualWarpSafetyReport.measured(gate, value, threshold, side, audit.warningLocations().get(gate), detail));
    }

    public ManualWarpConstraints constraints() {
        return constraintState == null ? ManualWarpConstraints.legacy(controls()) : constraintState;
    }

    public boolean anchored(final String id) {
        return constraints().anchoredControlIds().contains(id);
    }

    /** Exact constraints on the installed affine patches, with expanding influence. */
    public static ManualHemisphereWarp2D fitConstrained(
            final Optional<ManualHemisphereWarp2D> prior,
            final List<ManualWarpControl> controls,
            final ManualWarpConstraints constraints,
            final AtlasOrientation orientation,
            final ReviewSectionMode mode,
            final MidlineSegment midline,
            final int width,
            final int height) {
        return fitConstrained(
                prior, controls, constraints, orientation, mode, midline, width, height, 0);
    }

    /** Boundary fitting may use a subpixel tolerance; saved and Interior constraints remain exact. */
    public static ManualHemisphereWarp2D fitConstrained(
            final Optional<ManualHemisphereWarp2D> prior,
            final List<ManualWarpControl> controls,
            final ManualWarpConstraints constraints,
            final AtlasOrientation orientation,
            final ReviewSectionMode mode,
            final MidlineSegment midline,
            final int width,
            final int height,
            final double boundaryTolerance) {
        return fitConstrained(prior, controls, constraints, orientation, mode, midline,
                width, height, boundaryTolerance, BoundaryArcConstraints.none());
    }

    /** Fit exact controls while allowing ordered tangential motion on accepted Border arcs. */
    public static ManualHemisphereWarp2D fitConstrained(
            final Optional<ManualHemisphereWarp2D> prior,
            final List<ManualWarpControl> controls,
            final ManualWarpConstraints constraints,
            final AtlasOrientation orientation,
            final ReviewSectionMode mode,
            final MidlineSegment midline,
            final int width,
            final int height,
            final double boundaryTolerance,
            final BoundaryArcConstraints.TargetProjector targetProjector) {
        return fitConstrained(prior, controls, constraints, orientation, mode, midline, width, height,
                boundaryTolerance, targetProjector, () -> false);
    }

    /** Cancellation is checked during nonlinear iterations; no partial field escapes. */
    public static ManualHemisphereWarp2D fitConstrained(
            final Optional<ManualHemisphereWarp2D> prior, final List<ManualWarpControl> controls,
            final ManualWarpConstraints constraints, final AtlasOrientation orientation,
            final ReviewSectionMode mode, final MidlineSegment midline, final int width, final int height,
            final double boundaryTolerance, final BoundaryArcConstraints.TargetProjector targetProjector,
            final java.util.function.BooleanSupplier cancelled) {
        return fitConstrained(prior, controls, constraints, orientation, mode, midline, width, height,
                boundaryTolerance, targetProjector, cancelled, null);
    }

    /** The strict Border support is captured once and reused by every retry. */
    static ManualHemisphereWarp2D fitConstrained(
            final Optional<ManualHemisphereWarp2D> prior, final List<ManualWarpControl> controls,
            final ManualWarpConstraints constraints, final AtlasOrientation orientation,
            final ReviewSectionMode mode, final MidlineSegment midline, final int width, final int height,
            final double boundaryTolerance, final BoundaryArcConstraints.TargetProjector targetProjector,
            final java.util.function.BooleanSupplier cancelled, final StrictBorderLocality locality) {
        try (var progress = ManualWarpProgress.childRange(0, 100)) {
            progress.report(0, "Preparing the complete requested movement");
            checkCancellation(cancelled);
            try {
                final var result = fitConstrainedOnce(prior, controls, constraints, orientation, mode, midline,
                        width, height, boundaryTolerance, targetProjector, null, List.of(), false, false, cancelled,
                        locality);
                progress.report(100, "Requested movement passed mesh validation");
                return result;
            } catch (ManualWarpException unsafeOriginalTopology) {
                progress.report(20, "Retrying the complete movement with alternate mesh topology");
                if (prior.isPresent() && !constraints.boundaryAnchors().isEmpty()) {
                    try {
                        // A changed free diagonal can resolve a straightening request.
                        final var result = fitConstrainedOnce(prior, controls, constraints, orientation, mode, midline,
                                width, height, boundaryTolerance, targetProjector, null, List.of(), true, false,
                                cancelled, locality);
                        progress.report(100, "Requested movement passed mesh validation");
                        return result;
                    } catch (ManualWarpException unsafeNewTopology) {
                        // Continue the complete request from the last valid internal field.
                        progress.report(45, "Starting complete-motion continuation");
                    }
                }
                final var result = fitByContinuation(prior, controls, constraints, orientation, mode, midline,
                        width, height, boundaryTolerance, targetProjector, cancelled, locality);
                progress.report(100, "Complete requested movement passed mesh validation");
                return result;
            }
        }
    }

    /**
     * Large valid moves can invert the initial harmonic guess. Advance the hard
     * constraints through small internal solves, carrying the achieved free mesh.
     * No intermediate field is returned or installed; only the complete request
     * can succeed. Accepted, unchanged Border constraints stay fixed at every step.
     */
    private static ManualHemisphereWarp2D fitByContinuation(
            Optional<ManualHemisphereWarp2D> prior, List<ManualWarpControl> controls,
            ManualWarpConstraints constraints, AtlasOrientation orientation, ReviewSectionMode mode,
            MidlineSegment midline, int width, int height, double boundaryTolerance,
            BoundaryArcConstraints.TargetProjector projector,
            java.util.function.BooleanSupplier cancelled, StrictBorderLocality locality) {
        final var startingControls = controls.stream().map(c -> new ManualWarpControl(
                c.id(), c.atlasSide(), c.origin(), c.groupId(), c.structureAcronym(), c.sourcePoint(),
                prior.map(w -> w.apply(c.atlasSide(), c.sourcePoint())).orElse(c.sourcePoint()))).toList();
        final var startingAnchors = constraints.boundaryAnchors().stream().map(a ->
                new ManualWarpConstraints.BoundaryAnchor(a.side(), a.source(),
                        prior.map(w -> w.apply(a.side(), a.source())).orElse(a.source()))).toList();
        var current = fitConstrainedOnce(prior, startingControls,
                new ManualWarpConstraints(constraints.anchoredControlIds(), startingAnchors,
                        constraints.releasedBorderControlIds()), orientation, mode, midline,
                width, height, 0, BoundaryArcConstraints.none(), null, List.of(), false, true, cancelled,
                locality);
        double achieved = 0, step = .125;
        RuntimeException lastFailure = null;
        for (int attempt = 0; attempt < 128 && achieved < 1; attempt++) {
            checkCancellation(cancelled);
            final double fraction = Math.min(1, achieved + step);
            final var stagedControls = new ArrayList<ManualWarpControl>();
            for (int i = 0; i < controls.size(); i++) {
                final var c = controls.get(i);
                stagedControls.add(new ManualWarpControl(c.id(), c.atlasSide(), c.origin(), c.groupId(),
                        c.structureAcronym(), c.sourcePoint(), interpolatePoint(
                                startingControls.get(i).targetPoint(), c.targetPoint(), fraction)));
            }
            final var stagedAnchors = new ArrayList<ManualWarpConstraints.BoundaryAnchor>();
            for (int i = 0; i < startingAnchors.size(); i++) {
                final var a = constraints.boundaryAnchors().get(i);
                stagedAnchors.add(new ManualWarpConstraints.BoundaryAnchor(a.side(), a.source(),
                        interpolatePoint(startingAnchors.get(i).target(), a.target(), fraction)));
            }
            try {
                current = fitConstrainedOnce(Optional.of(current), stagedControls,
                        new ManualWarpConstraints(constraints.anchoredControlIds(), stagedAnchors,
                                constraints.releasedBorderControlIds()), orientation, mode, midline,
                        // Dense curve samples keep their allowed subpixel slack
                        // throughout continuation. Making them exact at intermediate
                        // steps can trap a narrow fan before a valid final fit.
                        // Authored endpoints remain hard constraints at every step.
                        width, height, boundaryTolerance,
                        fraction == 1 ? projector : BoundaryArcConstraints.none(),
                        null, List.of(), boundaryTolerance > 0, true, cancelled, locality);
                achieved = fraction;
                step = Math.min(.25, step * 1.5);
            } catch (ManualWarpException unsafeStep) {
                lastFailure = unsafeStep;
                step *= .5;
                if (step < 1.0 / 1024) throw unsafeStep;
            }
        }
        if (achieved != 1) throw new IllegalArgumentException(
                "The complete request could not be fitted without a fold. Check the conflicting points.", lastFailure);
        return current;
    }

    private static Point2D interpolatePoint(Point2D start, Point2D end, double fraction) {
        return fraction == 1 ? end : new Point2D(start.x() + fraction * (end.x() - start.x()),
                start.y() + fraction * (end.y() - start.y()));
    }

    /** Preserve accepted arcs as explicit edges without changing any installed affine patch. */
    public static ManualHemisphereWarp2D retainBoundary(
            final ManualHemisphereWarp2D warp, final AtlasSide side,
            final List<List<Point2D>> chains) {
        return retainBoundary(warp, side, chains, () -> false);
    }

    public static ManualHemisphereWarp2D retainBoundary(
            final ManualHemisphereWarp2D warp, final AtlasSide side,
            final List<List<Point2D>> chains,
            final java.util.function.BooleanSupplier cancelled) {
        return retainBoundary(warp, side, chains, cancelled, null);
    }

    static ManualHemisphereWarp2D retainBoundary(
            final ManualHemisphereWarp2D warp, final AtlasSide side,
            final List<List<Point2D>> chains,
            final java.util.function.BooleanSupplier cancelled,
            final StrictBorderLocality locality) {
        checkCancellation(cancelled);
        final var splitChains = splitRetainedChains(warp.meshState.meshes.get(side), chains);
        final var anchors = new ArrayList<>(warp.constraints().boundaryAnchors());
        for (var chain : splitChains) for (var point : chain) {
            if (anchors.stream().noneMatch(a -> a.side() == side && distance(a.source(), point) <= MESH_EPSILON))
                anchors.add(new ManualWarpConstraints.BoundaryAnchor(side, point, warp.apply(side, point)));
        }
        if (anchors.size() > 16000)
            throw new IllegalArgumentException("The complete border exceeds the retained mesh limit");
        return fitConstrainedOnce(Optional.of(warp), warp.controls(),
                new ManualWarpConstraints(warp.constraints().anchoredControlIds(), anchors,
                        warp.constraints().releasedBorderControlIds()),
                warp.orientation, warp.reviewSectionMode, warp.imageMidline,
                warp.previewWidth, warp.previewHeight, 0, BoundaryArcConstraints.none(), side, splitChains,
                false, false, cancelled, locality);
    }

    /** Audit the complete piecewise-affine deep core after retained-edge recovery. */
    static void auditStrictBorderCore(ManualHemisphereWarp2D candidate,
            StrictBorderLocality locality, java.util.function.BooleanSupplier cancelled) {
        checkCancellation(cancelled);
        final var side = locality.side();
        final var current = candidate.meshState.meshes.get(side);
        if (current == null) return;
        if (locality.reference().isEmpty()) throw new IllegalStateException("Missing Border core reference");
        if (locality.coreTriangles().isEmpty()) return;
        final List<SegmentBounds> candidateEdges = current.sourceEdgeBounds();
        // Audit original patches even on the first, identity-based Border fit.
        // Retriangulation cannot redefine which interior was protected.
        for (var t : locality.coreTriangles()) {
            checkCancellation(cancelled);
            final var a = t.a();
            final var b = t.b();
            final var c = t.c();
            requireOriginalCoreMap(candidate, locality, a);
            requireOriginalCoreMap(candidate, locality, b);
            requireOriginalCoreMap(candidate, locality, c);
            int examined = 0;
            for (var point : current.vertices) {
                if ((examined++ & 255) == 0) checkCancellation(cancelled);
                if (containsTriangle(a, b, c, point))
                    requireOriginalCoreMap(candidate, locality, point);
            }
            for (var edge : List.of(new Segment(a, b), new Segment(b, c), new Segment(c, a))) {
                final var bounds = SegmentBounds.of(edge.a(), edge.b());
                for (SegmentBounds candidateEdge : candidateEdges) {
                    if ((examined++ & 255) == 0) checkCancellation(cancelled);
                    if (!bounds.mayIntersect(candidateEdge)) continue;
                    final var crossings = new ArrayList<Double>();
                    addSegmentIntersection(crossings, edge.a(), edge.b(), candidateEdge.start(), candidateEdge.end());
                    for (var fraction : crossings) if (fraction >= 0 && fraction <= 1)
                        requireOriginalCoreMap(candidate, locality,
                                interpolate(edge.a(), edge.b(), fraction));
                }
            }
        }
    }

    private static void requireOriginalCoreMap(ManualHemisphereWarp2D candidate,
            StrictBorderLocality locality, Point2D source) {
        if (distance(candidate.apply(locality.side(), source), locality.originalMap(source)) > 1e-6)
            throw new IllegalArgumentException(
                    "The strict Border would move a deep internal outline; adjust its points or Setup placement");
    }

    private static Set<Long> strictCoreEdges(List<Point2D> vertices, List<Triangle> triangles,
            StrictBorderLocality locality, java.util.function.BooleanSupplier cancelled) {
        final Set<Long> protectedEdges = new HashSet<>();
        int examined = 0;
        for (var edge : uniqueEdges(triangles)) {
            if ((examined++ & 255) == 0) checkCancellation(cancelled);
            if (locality.protectsEdge(vertices.get(edge.a()), vertices.get(edge.b())))
                protectedEdges.add(edgeKey(edge.a(), edge.b()));
        }
        return protectedEdges;
    }

    private static ManualHemisphereWarp2D fitConstrainedOnce(
            final Optional<ManualHemisphereWarp2D> prior,
            final List<ManualWarpControl> controls,
            final ManualWarpConstraints constraints,
            final AtlasOrientation orientation,
            final ReviewSectionMode mode,
            final MidlineSegment midline,
            final int width,
            final int height,
            final double boundaryTolerance,
            final BoundaryArcConstraints.TargetProjector targetProjector,
            final AtlasSide retainedSide,
            final List<List<Point2D>> retainedChains,
            final boolean allowRetainedRetopology,
            final boolean continuationStep,
            final java.util.function.BooleanSupplier cancelled,
            final StrictBorderLocality locality) {
        ManualWarpProgress.report(0, "Validating mesh constraints");
        checkCancellation(cancelled);
        Objects.requireNonNull(targetProjector, "targetProjector");
        if (!Double.isFinite(boundaryTolerance) || boundaryTolerance < 0 || boundaryTolerance > 0.4)
            throw new IllegalArgumentException(
                    "Boundary fitting tolerance must be between zero and 0.4 preview pixels");
        Objects.requireNonNull(prior);
        Objects.requireNonNull(controls);
        Objects.requireNonNull(constraints);
        final var achievedAnchors = new ArrayList<>(constraints.boundaryAnchors());
        constraints.validateControls(controls);
        if (width < 2 || height < 2 || controls.isEmpty())
            throw new IllegalArgumentException(
                    "A constrained warp requires a valid preview and controls");
        prior.ifPresent(
                w -> {
                    if (w.orientation != orientation
                            || w.reviewSectionMode != mode
                            || w.previewWidth != width
                            || w.previewHeight != height
                            || !w.imageMidline.equals(midline))
                        throw new IllegalArgumentException(
                                "The installed field belongs to a different review frame");
                });
        final var outline = prior.map(w -> w.meshState.outline).orElse(null);
        final var midlinePath =
                prior.map(w -> w.imageMidlinePath)
                        .orElse(List.of(midline.dorsal(), midline.ventral()));
        if (!orientation.confirmed())
            throw new IllegalArgumentException("Confirm atlas orientation first");
        final Set<String> ids =
                controls.stream()
                        .map(ManualWarpControl::id)
                        .collect(java.util.stream.Collectors.toSet());
        if (ids.size() != controls.size() || !ids.containsAll(constraints.anchoredControlIds()))
            throw new IllegalArgumentException(
                    "Warp constraints must reference unique active controls");
        final double diagonal = Math.hypot(width, height);
        final long start = System.nanoTime();
        final EnumMap<AtlasSide, MeshSide> meshes = new EnumMap<>(AtlasSide.class);
        final int sidesToFit = (int) controls.stream().map(ManualWarpControl::atlasSide).distinct().count();
        int completedSides = 0;
        ManualWarpProgress.report(5, "Preparing the constrained mesh topology");
        for (AtlasSide side : AtlasSide.values()) {
            final var sideControls = controls.stream().filter(c -> c.atlasSide() == side).toList();
            if (sideControls.isEmpty()) continue;
            requireTypedCapacity(side, sideControls);
            final MeshSide baseline = prior.map(w -> w.meshState.meshes.get(side)).orElseGet(() ->
                    locality == null || locality.side() != side ? null : locality.reference()
                            .map(saved -> new MeshSide(saved, midline, diagonal,
                                    new ManualWarpConstraints(Set.of(), List.of(), Set.of()),
                                    ManualWarpValidationPolicy.FLEXIBLE_NONFOLDING)).orElse(null));
            final boolean requestedMove =
                    sideControls.stream()
                                    .anyMatch(
                                            c ->
                                                    constraints
                                                                    .anchoredControlIds()
                                                                    .contains(c.id())
                                                            && distance(
                                                                            baseline == null
                                                                                    ? c
                                                                                            .sourcePoint()
                                                                                    : baseline
                                                                                            .apply(
                                                                                                    c
                                                                                                            .sourcePoint()),
                                                                            c.targetPoint())
                                                                    > 1e-9)
                            || constraints.boundaryAnchors().stream()
                                    .anyMatch(
                                            a ->
                                                    a.side() == side
                                                            && distance(
                                                                            baseline == null
                                                                                    ? a.source()
                                                                                    : baseline
                                                                                            .apply(
                                                                                                    a
                                                                                                            .source()),
                                                                            a.target())
                                                                    > 1e-9);
            final var extentPoints = new ArrayList<>(domainExtentPoints(
                    sideControls, constraints.boundaryAnchors(), side));
            if (locality != null && locality.side() == side)
                locality.exteriorPaths().forEach(extentPoints::addAll);
            final Domain domain =
                    baseline == null
                            ? (mode.hasJoinedSeam()
                                    ? Domain.previewFlexible(width, height, midline,
                                            imageSideFor(side, orientation), extentPoints)
                                    : Domain.disjoinedFlexible(width, height, midline,
                                            extentPoints))
                            : new Domain(baseline.polygon, baseline.boundarySegments, midline);
            for (var c : sideControls)
                MeshSide.validateControl(
                        c, side, imageSideFor(side, orientation), domain, width, height, diagonal,
                        ManualWarpValidationPolicy.FLEXIBLE_NONFOLDING);
            final MeshTopology base =
                    baseline == null
                            ? MeshSide.buildTopology(domain, sideControls, diagonal, width, height)
                            : new MeshTopology(
                                    baseline.vertices,
                                    baseline.triangles,
                                    baseline.edges,
                                    baseline.fixed,
                                    HarmonicSystem.create(
                                            baseline.vertices, baseline.edges, baseline.fixed));
            final Set<Integer> retainedBaseVertices = new HashSet<>();
            if (baseline != null && boundaryTolerance == 0)
                for (var anchor : constraints.boundaryAnchors())
                    if (anchor.side() == side
                            && distance(baseline.apply(anchor.source()), anchor.target()) < 1e-8)
                        retainedBaseVertices.add(
                                MeshSide.findExactVertex(base.vertices(), anchor.source()));
            retainedBaseVertices.remove(-1);
            final List<Edge> retainedEdges =
                    base.edges().stream()
                            .filter(
                                    e ->
                                            retainedBaseVertices.contains(e.a())
                                                    && retainedBaseVertices.contains(e.b()))
                            .toList();
            final List<Point2D> vertices = new ArrayList<>(base.vertices());
            final List<Triangle> triangles = new ArrayList<>(base.triangles());
            final List<Point2D> insertions =
                    new ArrayList<>(
                            sideControls.stream().map(ManualWarpControl::sourcePoint).toList());
            constraints.boundaryAnchors().stream()
                    .filter(a -> a.side() == side)
                    .forEach(a -> insertions.add(a.source()));
            for (Point2D point : insertions) {
                if (MeshSide.findExactVertex(vertices, point) >= 0) continue;
                vertices.add(point);
                insertInteriorVertex(triangles, vertices, vertices.size() - 1);
                if (triangles.size() > MAXIMUM_MESH_TRIANGLES)
                    throw new IllegalArgumentException(
                            "The requested boundary exceeds the mesh detail limit");
            }
            if (side == retainedSide && !retainedChains.isEmpty())
                recoverRetainedEdges(triangles, vertices, base, retainedChains);
            final boolean hasRequestedMove = requestedMove;
            final Set<Integer> retainedBorder = new HashSet<>(retainedBaseVertices);
            if (hasRequestedMove) {
                // Sample fixed workspace edges as well as the interior. Otherwise
                // a single corner can fan across the entire image in thin triangles.
                for (var segment : domain.segments) {
                    final int pieces =
                            Math.max(
                                    1,
                                    (int)
                                            Math.ceil(
                                                    distance(segment.a(), segment.b())
                                                            / (diagonal * .035)));
                    if (pieces > MAXIMUM_MESH_TRIANGLES / 2)
                        throw new IllegalArgumentException(
                                "The requested placement exceeds the mesh detail capacity");
                    for (int k = 1; k < pieces; k++) {
                        final double f = (double) k / pieces;
                        final var point =
                                new Point2D(
                                        segment.a().x() + f * (segment.b().x() - segment.a().x()),
                                        segment.a().y() + f * (segment.b().y() - segment.a().y()));
                        if (MeshSide.findExactVertex(vertices, point) < 0) {
                            vertices.add(point);
                            insertInteriorVertex(triangles, vertices, vertices.size() - 1);
                        }
                    }
                }
            }
            if (locality != null && locality.side() == side && locality.reference().isEmpty()) {
                locality.captureReference(new SideSnapshot(side, imageSideFor(side, orientation),
                        domain.polygon, vertices.stream().map(p -> new VertexSnapshot(p, 0, 0,
                                domain.segments.stream().anyMatch(e ->
                                        distancePointSegment(p, e.a(), e.b()) <= MESH_EPSILON))).toList(),
                        triangles.stream().map(t -> new TriangleIndices(t.a(), t.b(), t.c())).toList(),
                        sideControls.stream().map(c -> new ManualWarpControl(c.id(), c.atlasSide(),
                                c.origin(), c.groupId(), c.structureAcronym(), c.sourcePoint(), c.sourcePoint())).toList(),
                        false));
            }
            // A new grid handle can subdivide an accepted arc. Its new
            // vertex inherits the approved interpolation, never a free target.
            for (int i = base.vertices().size(); i < vertices.size(); i++) {
                final var point = vertices.get(i);
                if (retainedEdges.stream()
                        .anyMatch(
                                e ->
                                        distancePointSegment(
                                                        point,
                                                        base.vertices().get(e.a()),
                                                        base.vertices().get(e.b()))
                                                <= 1e-8)) {
                    retainedBorder.add(i);
                    if (achievedAnchors.stream()
                            .noneMatch(a -> a.side() == side && distance(a.source(), point) < 1e-8))
                        achievedAnchors.add(
                                new ManualWarpConstraints.BoundaryAnchor(
                                        side, point, baseline.apply(point)));
                }
            }
            // Metadata-only edits preserve every affine patch. During an Interior
            // move, condition free patches while protecting every accepted arc edge.
            final boolean hasDenseBaseline = prior.isPresent()
                    && prior.get().constraintState != null
                    && prior.get().constraints().boundaryAnchors().stream().anyMatch(a -> a.side() == side);
            final boolean conditionTopology =
                    locality == null && hasRequestedMove && retainedEdges.isEmpty()
                            && !hasDenseBaseline && !continuationStep
                            && !(baseline != null && boundaryTolerance > 0);
            if (hasRequestedMove && boundaryTolerance == 0 && !retainedEdges.isEmpty()) {
                final Set<Long> protectedEdges = new HashSet<>();
                for (var edge : uniqueEdges(triangles))
                    if (retainedEdges.stream().anyMatch(retained ->
                            distancePointSegment(vertices.get(edge.a()), base.vertices().get(retained.a()),
                                    base.vertices().get(retained.b())) <= 1e-8
                            && distancePointSegment(vertices.get(edge.b()), base.vertices().get(retained.a()),
                                    base.vertices().get(retained.b())) <= 1e-8))
                        protectedEdges.add(edgeKey(edge.a(), edge.b()));
                if (allowRetainedRetopology && locality == null)
                    legalizeRequestedTopology(triangles, vertices, protectedEdges);
                final Map<Integer, Point2D> requestedTargets = new HashMap<>();
                for (var c : sideControls)
                    if (constraints.anchoredControlIds().contains(c.id()))
                        putConstraint(requestedTargets, MeshSide.findExactVertex(vertices, c.sourcePoint()), c.targetPoint());
                for (var a : achievedAnchors)
                    if (a.side() == side)
                        putConstraint(requestedTargets, MeshSide.findExactVertex(vertices, a.source()), a.target());
                refineConstrainedChords(vertices, triangles, requestedTargets, protectedEdges, false,
                        allowRetainedRetopology && locality == null);
            }
            if (conditionTopology) legalizeRequestedTopology(triangles, vertices);
            final boolean warmCurveRefinement = hasRequestedMove
                    && baseline != null && boundaryTolerance > 0;
            if (conditionTopology || (warmCurveRefinement && allowRetainedRetopology && locality == null)) {
                final Map<Integer, Point2D> requestedTargets = new HashMap<>();
                for (var c : sideControls)
                    if (constraints.anchoredControlIds().contains(c.id()))
                        putConstraint(
                                requestedTargets,
                                MeshSide.findExactVertex(vertices, c.sourcePoint()),
                                c.targetPoint());
                for (var a : achievedAnchors)
                    if (a.side() == side)
                        putConstraint(
                                requestedTargets,
                                MeshSide.findExactVertex(vertices, a.source()),
                                a.target());
                if (conditionTopology) {
                    refineConstrainedChords(vertices, triangles, requestedTargets);
                    legalizeRequestedTopology(triangles, vertices);
                } else {
                    // A new dense anchor can turn a free mesh triangle into
                    // three constrained corners. Supply free chord vertices
                    // so a concavity may change without reversing that triangle.
                    // First subdivide constrained chords. The achieved guide
                    // is then conditioned in both coordinate systems below.
                    for (int i = 0; i < vertices.size(); i++) {
                        final var point = vertices.get(i);
                        if (domain.segments.stream().anyMatch(edge ->
                                distancePointSegment(point, edge.a(), edge.b()) <= MESH_EPSILON))
                            putConstraint(requestedTargets, i, point);
                    }
                    refineConstrainedChords(vertices, triangles, requestedTargets,
                            Set.of(), false, false);
                }
            }
            if (locality != null && locality.side() == side && locality.usesConformingExterior()
                    && (hasRequestedMove || baseline == null)) {
                for (var path : locality.exteriorPaths()) for (var point : path) {
                    checkCancellation(cancelled);
                    if (MeshSide.findExactVertex(vertices, point) >= 0) continue;
                    if (triangles.size() + 2 > MAXIMUM_MESH_TRIANGLES)
                        throw new IllegalArgumentException("The requested boundary exceeds the mesh detail limit");
                    vertices.add(point);
                    insertInteriorVertex(triangles, vertices, vertices.size() - 1);
                }
                final Set<Long> protectedEdges = strictCoreEdges(vertices, triangles, locality, cancelled);
                for (var edge : uniqueEdges(triangles))
                    if (retainedEdges.stream().anyMatch(retained ->
                            distancePointSegment(vertices.get(edge.a()), base.vertices().get(retained.a()),
                                    base.vertices().get(retained.b())) <= 1e-8
                            && distancePointSegment(vertices.get(edge.b()), base.vertices().get(retained.a()),
                                    base.vertices().get(retained.b())) <= 1e-8))
                        protectedEdges.add(edgeKey(edge.a(), edge.b()));
                legalizeRequestedTopology(triangles, vertices, protectedEdges,
                        baseline == null ? null : vertices.stream().map(baseline::apply).toList());
                recoverStrictExterior(triangles, vertices, locality.exteriorPaths(), protectedEdges, cancelled);
                final Map<Integer, Point2D> requestedTargets = new HashMap<>();
                for (var c : sideControls) if (constraints.anchoredControlIds().contains(c.id()))
                    putConstraint(requestedTargets, MeshSide.findExactVertex(vertices, c.sourcePoint()), c.targetPoint());
                for (var a : achievedAnchors) if (a.side() == side)
                    putConstraint(requestedTargets, MeshSide.findExactVertex(vertices, a.source()), a.target());
                for (int i = 0; i < vertices.size(); i++) {
                    final var point = vertices.get(i);
                    if (locality.inCore(point)) putConstraint(requestedTargets, i, locality.originalMap(point));
                    if (domain.segments.stream().anyMatch(edge ->
                            distancePointSegment(point, edge.a(), edge.b()) <= MESH_EPSILON))
                        putConstraint(requestedTargets, i, point);
                }
                refineConstrainedChords(vertices, triangles, requestedTargets, protectedEdges, false, false);
                protectedEdges.addAll(strictCoreEdges(vertices, triangles, locality, cancelled));
                if (baseline == null) legalizeRequestedTopology(triangles, vertices, protectedEdges);
                else legalizeRequestedTopology(triangles, vertices.stream().map(baseline::apply).toList(),
                        protectedEdges, vertices);
            }
            final List<Edge> edges = uniqueEdges(triangles);
            final double[] baselineX = new double[vertices.size()],
                    baselineY = new double[vertices.size()];
            final List<Point2D> installed = new ArrayList<>();
            for (int i = 0; i < vertices.size(); i++) {
                final Point2D p = vertices.get(i);
                if (baseline != null) {
                    if (i < baseline.vertices.size()
                            && vertices.get(i).equals(baseline.vertices.get(i))) {
                        baselineX[i] = baseline.displacementX[i];
                        baselineY[i] = baseline.displacementY[i];
                    } else {
                        final Point2D q = baseline.apply(p);
                        baselineX[i] = q.x() - p.x();
                        baselineY[i] = q.y() - p.y();
                    }
                }
                installed.add(new Point2D(p.x() + baselineX[i], p.y() + baselineY[i]));
            }
            if (warmCurveRefinement && allowRetainedRetopology && retainedEdges.isEmpty()
                    && locality == null) {
                // Dense samples can create thin fans in an otherwise valid
                // endpoint guide. Flip only edges whose replacement triangles
                // remain positive in both source and achieved coordinates.
                legalizeRequestedTopology(triangles, installed, Set.of(), vertices);
            }
            final Map<Integer, Point2D> targets = new HashMap<>();
            for (var c : sideControls)
                if (constraints.anchoredControlIds().contains(c.id()))
                    putConstraint(
                            targets,
                            MeshSide.findExactVertex(vertices, c.sourcePoint()),
                            c.targetPoint());
            for (var a : achievedAnchors)
                if (a.side() == side)
                    putConstraint(
                            targets, MeshSide.findExactVertex(vertices, a.source()), a.target());
            final boolean[] soft = new boolean[vertices.size()];
            if (boundaryTolerance > 0)
                for (var a : constraints.boundaryAnchors())
                    if (a.side() == side)
                        soft[MeshSide.findExactVertex(vertices, a.source())] = true;
            for (var c : sideControls)
                if (constraints.anchoredControlIds().contains(c.id()))
                    soft[MeshSide.findExactVertex(vertices, c.sourcePoint())] = false;
            for (int i : retainedBorder) soft[i] = false;
            if (boundaryTolerance > 0 && !conditionTopology) {
                // Warm refinement starts from the achieved field. Reusing the
                // original tangential targets here would undo its valid local fit.
                final double[] px = new double[vertices.size()], py = new double[vertices.size()];
                for (int i = 0; i < px.length; i++) {
                    px[i] = installed.get(i).x();
                    py[i] = installed.get(i).y();
                }
                final Map<Integer, Point2D> hardTargets = new HashMap<>();
                targets.forEach((i, target) -> { if (!soft[i]) hardTargets.put(i, target); });
                targetProjector.project(side, vertices, px, py, soft, targets, boundaryTolerance);
                targets.putAll(hardTargets);
            }
            ManualWarpProgress.report(18, "Mesh topology and fixed Border constraints prepared");
            final boolean[] permanent = new boolean[vertices.size()];
            final boolean[] protectedCore = new boolean[vertices.size()];
            if (locality != null && locality.side() == side) {
                // Reuse the original core; a later mesh must not reclassify a
                // moving transition vertex or release a formerly fixed patch.
                for (int i = 0; i < vertices.size(); i++)
                    protectedCore[i] = locality.inCore(vertices.get(i));
                for (int i = 0; i < vertices.size(); i++) if (protectedCore[i]) {
                    final var expected = locality.originalMap(vertices.get(i));
                    if (distance(expected, installed.get(i)) > 1e-6)
                        throw new IllegalArgumentException(
                                "The strict Border cannot move deep internal outlines; adjust the outer points or Setup placement");
                    final var requested = targets.get(i);
                    if (requested != null && distance(expected, requested) > 1e-6)
                        throw new IllegalArgumentException(
                                "A Border constraint conflicts with the protected deep interior");
                }
            }
            final List<Point2D> moved = new ArrayList<>();
            for (int i = 0; i < vertices.size(); i++) {
                final Point2D point = vertices.get(i);
                permanent[i] =
                        domain.segments.stream()
                                .anyMatch(
                                        e ->
                                                distancePointSegment(point, e.a(), e.b())
                                                        <= MESH_EPSILON);
                if (permanent[i]) {
                    putConstraint(targets, i, point);
                    soft[i] = false;
                }
                if (targets.containsKey(i)) {
                    permanent[i] = true;
                    if ((hasRequestedMove || boundaryTolerance > 0)
                            && distance(installed.get(i), targets.get(i)) > 1e-9)
                        moved.add(installed.get(i));
                }
            }
            RuntimeException failure = null;
            MeshSide solved = null;
            final Set<java.util.BitSet> attemptedSupports = new HashSet<>();
            influenceSearch:
            for (double fraction : new double[] {0.08, 0.14, 0.25, 0.50, 1.0}) {
                checkCancellation(cancelled);
                final boolean[] fixed = permanent.clone();
                for (int i = 0; i < fixed.length; i++) if (protectedCore[i]) fixed[i] = true;
                final double[] rx = new double[vertices.size()], ry = new double[vertices.size()];
                for (int i = 0; i < vertices.size(); i++) {
                    final Point2D point = installed.get(i);
                    if (targets.containsKey(i)) {
                        rx[i] = targets.get(i).x() - point.x();
                        ry[i] = targets.get(i).y() - point.y();
                    } else if (fraction < 1.0
                            && moved.stream()
                                    .noneMatch(p -> distance(p, point) <= fraction * diagonal)) {
                        fixed[i] = true;
                    }
                }
                final var support = new java.util.BitSet(fixed.length);
                for (int i = 0; i < fixed.length; i++) if (fixed[i]) support.set(i);
                if (!attemptedSupports.add(support)) continue;
                try {
                    if (conditionTopology)
                        for (int i = 0; i < vertices.size(); i++) {
                            rx[i] += baselineX[i];
                            ry[i] += baselineY[i];
                        }
                    final double[][] residual =
                            moved.isEmpty()
                                    ? new double[2][vertices.size()]
                                    : solveHarmonic(
                                            HarmonicSystem.finiteElement(
                                                    conditionTopology ? vertices : installed,
                                                    triangles, fixed),
                                            rx,
                                            ry);
                    if (conditionTopology && !moved.isEmpty())
                        for (int i = 0; i < vertices.size(); i++) {
                            residual[0][i] -= baselineX[i];
                            residual[1][i] -= baselineY[i];
                        }
                    if (!moved.isEmpty())
                        relaxFreeVertices(
                                vertices,
                                triangles,
                                installed,
                                residual,
                                fixed,
                                soft,
                                targets,
                                boundaryTolerance,
                                domain,
                                side,
                                targetProjector,
                                boundaryTolerance > 0 || retainedEdges.isEmpty() || allowRetainedRetopology,
                                boundaryTolerance == 0 || !allowRetainedRetopology, cancelled);
                    for (var target : targets.entrySet()) {
                        final int i = target.getKey();
                        final double error =
                                Math.hypot(
                                        installed.get(i).x()
                                                + residual[0][i]
                                                - target.getValue().x(),
                                        installed.get(i).y()
                                                + residual[1][i]
                                                - target.getValue().y());
                        if (error > (soft[i] ? boundaryTolerance : 0) + 1e-6)
                            throw new IllegalArgumentException(
                                    "The requested constraint at " + vertices.get(i)
                                            + " has residual " + error + " (allowed "
                                            + (soft[i] ? boundaryTolerance : 0) + ")");
                    }
                    final List<VertexSnapshot> saved = new ArrayList<>();
                    for (int i = 0; i < vertices.size(); i++)
                        saved.add(
                                new VertexSnapshot(
                                        vertices.get(i),
                                        baselineX[i] + residual[0][i],
                                        baselineY[i] + residual[1][i],
                                        permanent[i]));
            final List<ManualWarpControl> effective = new ArrayList<>();
                    for (var c : sideControls) {
                        int v = MeshSide.findExactVertex(vertices, c.sourcePoint());
                        var value = saved.get(v);
                        effective.add(
                                new ManualWarpControl(
                                        c.id(),
                                        c.atlasSide(),
                                        c.origin(),
                                        c.groupId(),
                                        c.structureAcronym(),
                                        c.sourcePoint(),
                                        new Point2D(
                                                c.sourcePoint().x() + value.displacementX(),
                                                c.sourcePoint().y() + value.displacementY())));
                    }
                    final var candidateAnchors =
                            new ArrayList<ManualWarpConstraints.BoundaryAnchor>();
                    for (var a : achievedAnchors) {
                        if (a.side() != side) {
                            candidateAnchors.add(a);
                            continue;
                        }
                        final int i = MeshSide.findExactVertex(vertices, a.source());
                        final var target =
                                new Point2D(
                                        a.source().x() + saved.get(i).displacementX(),
                                        a.source().y() + saved.get(i).displacementY());
                        candidateAnchors.add(
                                new ManualWarpConstraints.BoundaryAnchor(side, a.source(), target));
                    }
                    solved =
                            new MeshSide(
                                    new SideSnapshot(
                                            side,
                                            imageSideFor(side, orientation),
                                            domain.polygon,
                                            saved,
                                            triangles.stream()
                                                    .map(
                                                            t ->
                                                                    new TriangleIndices(
                                                                            t.a(), t.b(), t.c()))
                                                    .toList(),
                                            effective,
                                            false),
                                    midline,
                                    diagonal,
                                    new ManualWarpConstraints(
                                            constraints.anchoredControlIds(),
                                            candidateAnchors,
                                            constraints.releasedBorderControlIds()),
                                    ManualWarpValidationPolicy.FLEXIBLE_NONFOLDING);
                    solved.audit(diagonal);
                    auditRetainedEdges(baseline, solved, retainedEdges);
                    achievedAnchors.clear();
                    achievedAnchors.addAll(candidateAnchors);
                    break influenceSearch;
                } catch (RuntimeException unsafe) {
                    if (unsafe instanceof java.util.concurrent.CancellationException) throw unsafe;
                    failure = unsafe;
                    solved = null;
                }
            }
            if (solved == null) throw Objects.requireNonNull(failure);
            meshes.put(side, solved);
            completedSides++;
            ManualWarpProgress.report(18 + 70 * completedSides / Math.max(1, sidesToFit),
                    side.name().toLowerCase() + " mesh passed fold, overlap, inverse, and retained-edge checks");
        }
        final List<ManualWarpControl> effective =
                meshes.values().stream().flatMap(m -> m.controls.stream()).toList();
        final MeshState state =
                outline == null
                        ? new MeshState(
                                width,
                                height,
                                orientation,
                                mode,
                                midline,
                                midlinePath,
                                meshes,
                                effective)
                        : new MeshState(
                                outline, orientation, midline, midlinePath, meshes, effective);
        if (state.triangleCount() > MAXIMUM_MESH_TRIANGLES)
            throw new IllegalArgumentException("Warp mesh exceeds its detail limit");
        ManualWarpProgress.report(95, "Checking complete mesh coverage and inverse mapping");
        final MeshAudit audit = state.audit(diagonal);
        final var achievedConstraints =
                new ManualWarpConstraints(
                        constraints.anchoredControlIds(),
                        achievedAnchors,
                        constraints.releasedBorderControlIds());
        final Diagnostics diagnostics =
                new Diagnostics(
                        FLEXIBLE_ALGORITHM_REVISION,
                        PIXEL_CENTER_CONVENTION,
                        orientation,
                        midline,
                        width,
                        height,
                        1.0,
                        (int)
                                effective.stream()
                                        .filter(c -> c.atlasSide() == AtlasSide.LEFT)
                                        .count(),
                        (int)
                                effective.stream()
                                        .filter(c -> c.atlasSide() == AtlasSide.RIGHT)
                                        .count(),
                        audit.minimumDeterminant(),
                        audit.minimumSingularValue(),
                        audit.maximumSingularValue(),
                        audit.maximumAnisotropy(),
                        audit.maximumDisplacement(),
                        audit.maximumRoundTripError(),
                        constraintHash(state.contentSha256(), achievedConstraints, ManualWarpValidationPolicy.FLEXIBLE_NONFOLDING),
                        state.triangleCount(),
                        outline == null ? "" : outline.contentSha256(),
                        System.nanoTime() - start);
        final var result = new ManualHemisphereWarp2D(
                orientation,
                mode,
                midline,
                midlinePath,
                width,
                height,
                1.0,
                diagnostics,
                state,
                achievedConstraints);
        if (locality != null) auditStrictBorderCore(result, locality, cancelled);
        return result;
    }

    private static List<List<Point2D>> splitRetainedChains(
            final MeshSide baseline, final List<List<Point2D>> chains) {
        if (baseline == null) throw new IllegalArgumentException("No installed side to retain");
        final List<List<Point2D>> result = new ArrayList<>();
        for (var chain : chains) {
            final List<Point2D> split = new ArrayList<>();
            for (int k = 1; k < chain.size(); k++) {
                final var a = chain.get(k-1); final var b = chain.get(k);
                final List<Double> fractions = new ArrayList<>(List.of(0.0,1.0));
                for (var edge : baseline.edges) {
                    final var c = baseline.vertices.get(edge.a());
                    final var d = baseline.vertices.get(edge.b());
                    if (Math.max(c.x(),d.x()) < Math.min(a.x(),b.x()) - MESH_EPSILON
                            || Math.min(c.x(),d.x()) > Math.max(a.x(),b.x()) + MESH_EPSILON
                            || Math.max(c.y(),d.y()) < Math.min(a.y(),b.y()) - MESH_EPSILON
                            || Math.min(c.y(),d.y()) > Math.max(a.y(),b.y()) + MESH_EPSILON) continue;
                    addSegmentIntersection(fractions,a,b,c,d);
                }
                fractions.sort(Double::compareTo);
                for (double fraction : uniqueParameters(fractions)) {
                    final var point = fraction == 0 ? a : fraction == 1 ? b : interpolate(a,b,fraction);
                    if (split.isEmpty() || distance(split.get(split.size()-1),point)>MESH_EPSILON)
                        split.add(point);
                }
            }
            result.add(List.copyOf(split));
        }
        return List.copyOf(result);
    }

    /** Recover contour edges only inside one original affine triangle. Flipping a
     * diagonal there preserves the entire installed field, including its inverse. */
    private static void recoverRetainedEdges(
            final List<Triangle> triangles, final List<Point2D> vertices,
            final MeshTopology baseline, final List<List<Point2D>> chains) {
        final var index = TriangleSpatialIndex.source(baseline.vertices(), baseline.triangles());
        final Map<Triangle, List<Integer>> patches = new HashMap<>();
        for (int i = 0; i < triangles.size(); i++) {
            final var t = triangles.get(i);
            final var a = vertices.get(t.a()); final var b = vertices.get(t.b()); final var c = vertices.get(t.c());
            final var patch = index.locate(new Point2D((a.x()+b.x()+c.x())/3, (a.y()+b.y()+c.y())/3));
            if (patch == null) throw new IllegalArgumentException("Retained border left the installed mesh");
            for (var point : List.of(a, b, c))
                if (!withinAffinePatch(point, patch, baseline.vertices()))
                    throw new IllegalArgumentException("A retained contour subdivision crosses an installed affine patch");
            patches.computeIfAbsent(patch, ignored -> new ArrayList<>()).add(i);
        }
        final Set<Long> protectedEdges = new HashSet<>();
        final Set<Long> edges = new HashSet<>();
        for (var e : uniqueEdges(triangles)) edges.add(edgeKey(e.a(), e.b()));
        for (var chain : chains) for (int k = 1; k < chain.size(); k++) {
            final int first = MeshSide.findExactVertex(vertices, chain.get(k-1));
            final int last = MeshSide.findExactVertex(vertices, chain.get(k));
            if (first == last) continue;
            final var a = vertices.get(first); final var b = vertices.get(last);
            final List<Integer> along = new ArrayList<>();
            for (int v = 0; v < vertices.size(); v++)
                if (distancePointSegment(vertices.get(v), a, b) <= MESH_EPSILON) along.add(v);
            along.sort(java.util.Comparator.comparingDouble(v -> distance(a, vertices.get(v))));
            for (int j = 1; j < along.size(); j++) {
                final int u = along.get(j-1), v = along.get(j);
                final long wanted = edgeKey(u, v);
                if (!edges.contains(wanted)) {
                    final var p = vertices.get(u); final var q = vertices.get(v);
                    final var patch = index.locate(new Point2D((p.x()+q.x())/2, (p.y()+q.y())/2));
                    final var local = patches.get(patch);
                    if (local == null) throw new IllegalArgumentException("No affine patch contains the accepted border");
                    recoverRetainedEdge(triangles, vertices, local, protectedEdges, edges, u, v);
                }
                protectedEdges.add(wanted);
            }
        }
    }

    private static boolean withinAffinePatch(
            final Point2D point, final Triangle patch, final List<Point2D> vertices) {
        final var a = vertices.get(patch.a());
        final var b = vertices.get(patch.b());
        final var c = vertices.get(patch.c());
        return containsTriangle(a, b, c, point, 0)
                || distancePointSegment(point, a, b) <= MESH_EPSILON
                || distancePointSegment(point, b, c) <= MESH_EPSILON
                || distancePointSegment(point, c, a) <= MESH_EPSILON;
    }

    private static void recoverRetainedEdge(
            final List<Triangle> triangles, final List<Point2D> points,
            final List<Integer> local, final Set<Long> protectedEdges,
            final Set<Long> edges, final int u, final int v) {
        recoverRetainedEdge(triangles, points, local, protectedEdges, edges, u, v, () -> false);
    }

    private static void recoverRetainedEdge(
            final List<Triangle> triangles, final List<Point2D> points,
            final List<Integer> local, final Set<Long> protectedEdges,
            final Set<Long> edges, final int u, final int v,
            final java.util.function.BooleanSupplier cancelled) {
        final long wanted = edgeKey(u,v);
        final var p = points.get(u); final var q = points.get(v);
        // Bound work even for a highly detailed crossed strip. The complete
        // request fails closed if edge recovery exceeds this traversal budget.
        final long maximumPasses = Math.min(Math.max(16L, 2L * local.size() * local.size()),
                Math.max(16L, 2_000_000L / Math.max(1, local.size())));
        boolean preferredFlips = true;
        for (long pass=0; pass < maximumPasses; pass++) {
            if ((pass & 15) == 0) checkCancellation(cancelled);
            if (edges.contains(wanted)) return;
            final Map<Long,List<Integer>> incident = new TreeMap<>();
            for (int i : local) {
                if ((i & 1023) == 0) checkCancellation(cancelled);
                final var t = triangles.get(i);
                for (var e : List.of(new Edge(t.a(),t.b()),new Edge(t.b(),t.c()),new Edge(t.c(),t.a())))
                    incident.computeIfAbsent(edgeKey(e.a(),e.b()), ignored -> new ArrayList<>()).add(i);
            }
            boolean changed = false;
            for (var entry : incident.entrySet()) {
                if (entry.getValue().size()!=2 || protectedEdges.contains(entry.getKey())) continue;
                final int i=entry.getValue().get(0), j=entry.getValue().get(1);
                final var shared=sharedEdge(triangles.get(i),triangles.get(j));
                final var a=points.get(shared.a()); final var b=points.get(shared.b());
                if (!strictlyCrosses(p,q,a,b)) continue;
                final int x=oppositeVertex(triangles.get(i),shared), y=oppositeVertex(triangles.get(j),shared);
                final var c=points.get(x); final var d=points.get(y);
                if (!strictlyCrosses(a,b,c,d)
                        || Math.abs(cross(c,d,a))<=MESH_MIN_TRIANGLE_AREA
                        || Math.abs(cross(c,d,b))<=MESH_MIN_TRIANGLE_AREA) continue;
                // Prefer a flip that removes the crossing; later passes also
                // allow intermediate flips for a non-convex crossed strip.
                if (preferredFlips && strictlyCrosses(p,q,c,d)) continue;
                triangles.set(i,orientedByGeometry(x,y,shared.a(),points));
                triangles.set(j,orientedByGeometry(y,x,shared.b(),points));
                edges.remove(entry.getKey()); edges.add(edgeKey(x,y));
                changed=true; break;
            }
            if (!changed) {
                if (!preferredFlips) break;
                // The preferred-flip scan found no change. Repeating that same
                // scan cannot help; advance directly to the general-flip phase.
                preferredFlips = false;
            }
        }
        if (!edges.contains(wanted)) throw new IllegalArgumentException(
                "Could not preserve the complete accepted border as mesh edges");
    }

    /** The actual exterior is a mesh edge, so its two sides can bend independently. */
    private static void recoverStrictExterior(List<Triangle> triangles, List<Point2D> vertices,
            List<List<Point2D>> paths, Set<Long> protectedEdges,
            java.util.function.BooleanSupplier cancelled) {
        final Set<Long> edges = new HashSet<>();
        for (var e : uniqueEdges(triangles)) edges.add(edgeKey(e.a(), e.b()));
        for (var path : paths) for (int k = 1; k < path.size(); k++) {
            checkCancellation(cancelled);
            final var a = path.get(k - 1);
            final var b = path.get(k);
            final var along = new ArrayList<Integer>();
            for (int v = 0; v < vertices.size(); v++)
                if (distancePointSegment(vertices.get(v), a, b) <= MESH_EPSILON) along.add(v);
            along.sort(java.util.Comparator.comparingDouble(v -> distance(a, vertices.get(v))));
            for (int j = 1; j < along.size(); j++) {
                final int u = along.get(j - 1), v = along.get(j);
                if (!edges.contains(edgeKey(u, v))) {
                    final var strip = new ArrayList<Integer>();
                    final var p = vertices.get(u); final var q = vertices.get(v);
                    for (int t = 0; t < triangles.size(); t++) {
                        if ((t & 255) == 0) checkCancellation(cancelled);
                        final var triangle = triangles.get(t);
                        final var x = vertices.get(triangle.a());
                        final var y = vertices.get(triangle.b());
                        final var z = vertices.get(triangle.c());
                        if (withinAffinePatch(p, triangle, vertices) || withinAffinePatch(q, triangle, vertices)
                                || strictlyCrosses(p, q, x, y) || strictlyCrosses(p, q, y, z)
                                || strictlyCrosses(p, q, z, x)) strip.add(t);
                    }
                    recoverRetainedEdge(triangles, vertices, strip, protectedEdges, edges, u, v, cancelled);
                }
                protectedEdges.add(edgeKey(u, v));
            }
        }
    }

    private static boolean strictlyCrosses(Point2D a, Point2D b, Point2D c, Point2D d) {
        return cross(a,b,c)*cross(a,b,d)<0 && cross(c,d,a)*cross(c,d,b)<0;
    }

    /** Improve the requested field's topology only during a real geometry edit.
     * Metadata changes and snapshot reconstruction retain the installed patches. */
    private static void legalizeRequestedTopology(
            List<Triangle> triangles, List<Point2D> points) {
        legalizeRequestedTopology(triangles, points, Set.of());
    }

    private static void legalizeRequestedTopology(
            List<Triangle> triangles, List<Point2D> points, Set<Long> protectedEdges) {
        legalizeRequestedTopology(triangles, points, protectedEdges, null);
    }

    private static void legalizeRequestedTopology(
            List<Triangle> triangles, List<Point2D> points, Set<Long> protectedEdges,
            List<Point2D> source) {
        for (int pass = 0; pass < 256; pass++) {
            final Map<Long, List<Integer>> incident = new TreeMap<>();
            for (int i = 0; i < triangles.size(); i++) {
                final var t = triangles.get(i);
                for (var e :
                        List.of(
                                new Edge(t.a(), t.b()),
                                new Edge(t.b(), t.c()),
                                new Edge(t.c(), t.a())))
                    incident.computeIfAbsent(edgeKey(e.a(), e.b()), ignored -> new ArrayList<>())
                            .add(i);
            }
            final Set<Integer> changed = new HashSet<>();
            for (var adjacent : incident.values()) {
                if (adjacent.size() != 2
                        || changed.contains(adjacent.get(0))
                        || changed.contains(adjacent.get(1))) continue;
                final int first = adjacent.get(0), second = adjacent.get(1);
                final var shared = sharedEdge(triangles.get(first), triangles.get(second));
                if (protectedEdges.contains(edgeKey(shared.a(), shared.b()))) continue;
                final int a = oppositeVertex(triangles.get(first), shared),
                        b = oppositeVertex(triangles.get(second), shared);
                if (source != null
                        && (!strictlyCrosses(source.get(shared.a()), source.get(shared.b()),
                                source.get(a), source.get(b))
                            || Math.abs(cross(source.get(a), source.get(b), source.get(shared.a())))
                                <= MESH_MIN_TRIANGLE_AREA
                            || Math.abs(cross(source.get(a), source.get(b), source.get(shared.b())))
                                <= MESH_MIN_TRIANGLE_AREA)) continue;
                final var u = points.get(shared.a());
                final var v = points.get(shared.b());
                final var pa = points.get(a);
                final var pb = points.get(b);
                if (cross(u, v, pa) * cross(u, v, pb) >= -MESH_MIN_TRIANGLE_AREA
                        || cross(pa, pb, u) * cross(pa, pb, v) >= -MESH_MIN_TRIANGLE_AREA
                        || !insideCircumcircle(u, v, pa, pb)) continue;
                final var orientation = source == null ? points : source;
                triangles.set(first, orientedByGeometry(a, b, shared.a(), orientation));
                triangles.set(second, orientedByGeometry(b, a, shared.b(), orientation));
                changed.add(first);
                changed.add(second);
            }
            if (changed.isEmpty()) return;
        }
        throw new IllegalArgumentException("The requested mesh could not be conditioned safely");
    }

    /** Both fields are affine between mesh crossings, so these samples bound the whole arc. */
    private static void auditRetainedEdges(
            MeshSide baseline, MeshSide candidate, List<Edge> retained) {
        final List<SegmentBounds> candidateSegments = candidate.sourceEdgeBounds();
        for (var edge : retained) {
            final var a = baseline.vertices.get(edge.a());
            final var b = baseline.vertices.get(edge.b());
            final SegmentBounds retainedSegment = SegmentBounds.of(a, b);
            final List<Double> fractions = new ArrayList<>(List.of(0.0, 1.0));
            for (final SegmentBounds crossing : candidateSegments) {
                if (!retainedSegment.mayIntersect(crossing)) continue;
                addSegmentIntersection(
                        fractions,
                        a,
                        b,
                        crossing.start(),
                        crossing.end());
            }
            fractions.sort(Double::compareTo);
            for (double fraction : uniqueParameters(fractions)) {
                final var point = interpolate(a, b, fraction);
                if (distance(baseline.apply(point), candidate.apply(point)) > 1e-6)
                    throw new IllegalArgumentException(
                            "The Interior request would change an accepted Border arc");
            }
        }
    }

    /** A contour corner can straighten only if chords between its anchors can bend. */
    private static void refineConstrainedChords(
            List<Point2D> vertices,
            List<Triangle> triangles,
            Map<Integer, Point2D> targets) {
        refineConstrainedChords(vertices, triangles, targets, Set.of(), true, true);
    }

    private static void refineConstrainedChords(
            List<Point2D> vertices, List<Triangle> triangles, Map<Integer, Point2D> targets,
            Set<Long> protectedEdges, boolean improveQuality, boolean legalize) {
        for (int pass = 0; pass < 8; pass++) {
            final Map<Long, Point2D> splits = new TreeMap<>();
            if (legalize) legalizeRequestedTopology(triangles, vertices, protectedEdges);
            for (var t : triangles) {
                final int fixedCount =
                        (targets.containsKey(t.a()) ? 1 : 0)
                                + (targets.containsKey(t.b()) ? 1 : 0)
                                + (targets.containsKey(t.c()) ? 1 : 0);
                if (fixedCount < 3) {
                    if (!improveQuality) continue;
                    // Supply nearby support for a thin fan, including fans
                    // with only one constrained vertex. A longest-edge midpoint
                    // alone leaves the narrow end poorly supported.
                    final int[] ids = {t.a(), t.b(), t.c()};
                    int shortestEdge = 0;
                    double shortest = Double.POSITIVE_INFINITY, longest = 0;
                    for (int k = 0; k < 3; k++) {
                        final double length = distance(
                                vertices.get(ids[k]), vertices.get(ids[(k + 1) % 3]));
                        if (length < shortest) {
                            shortest = length;
                            shortestEdge = k;
                        }
                        longest = Math.max(longest, length);
                    }
                    final double doubleArea = Math.abs(cross(
                            vertices.get(t.a()), vertices.get(t.b()), vertices.get(t.c())));
                    if (longest > 4 && longest * longest > 8 * doubleArea) {
                        final var u = vertices.get(ids[shortestEdge]);
                        final var v = vertices.get(ids[(shortestEdge + 1) % 3]);
                        final var opposite = vertices.get(ids[(shortestEdge + 2) % 3]);
                        final var mid = new Point2D((u.x() + v.x()) / 2, (u.y() + v.y()) / 2);
                        final double fraction = Math.min(.5, .7 * shortest / distance(mid, opposite));
                        // Required three-anchor chord splits sort before optional
                        // quality points when the bounded mesh budget is nearly full.
                        splits.put(Long.MAX_VALUE / 2 + splits.size(), new Point2D(
                                mid.x() + fraction * (opposite.x() - mid.x()),
                                mid.y() + fraction * (opposite.y() - mid.y())));
                    }
                    continue;
                }
                final var a = vertices.get(t.a());
                final var b = vertices.get(t.b());
                final var c = vertices.get(t.c());
                final var ta = targets.get(t.a());
                final var tb = targets.get(t.b());
                final var tc = targets.get(t.c());
                final double d = cross(a, b, c),
                        i00 = (c.y() - a.y()) / d,
                        i01 = -(c.x() - a.x()) / d,
                        i10 = -(b.y() - a.y()) / d,
                        i11 = (b.x() - a.x()) / d;
                final var j =
                        new Jacobian2D(
                                (tb.x() - ta.x()) * i00 + (tc.x() - ta.x()) * i10,
                                (tb.x() - ta.x()) * i01 + (tc.x() - ta.x()) * i11,
                                (tb.y() - ta.y()) * i00 + (tc.y() - ta.y()) * i10,
                                (tb.y() - ta.y()) * i01 + (tc.y() - ta.y()) * i11);
                final var singular = singularValues(j);
                if (cross(ta, tb, tc) / d >= .2
                        && singular.minimum >= .3
                        && singular.maximum <= 3
                        && singular.anisotropy <= 3) continue;
                for (var edge :
                        List.of(
                                new Edge(t.a(), t.b()),
                                new Edge(t.b(), t.c()),
                                new Edge(t.c(), t.a()))) {
                    if (protectedEdges.contains(edgeKey(edge.a(), edge.b()))) continue;
                    final var u = vertices.get(edge.a());
                    final var v = vertices.get(edge.b());
                    splits.put(
                            edgeKey(edge.a(), edge.b()),
                            new Point2D((u.x() + v.x()) / 2, (u.y() + v.y()) / 2));
                }
            }
            if (splits.isEmpty()) break;
            for (var split : splits.entrySet()) {
                final var point = split.getValue();
                // Reserve mesh capacity for whole-contour audit refinement and
                // the exact retained Border chain installed after acceptance.
                if (split.getKey() >= Long.MAX_VALUE / 2
                        && triangles.size() + 2 > MAXIMUM_QUALITY_TRIANGLES) continue;
                if (MeshSide.findExactVertex(vertices, point) < 0) {
                    if (triangles.size() + 2 > MAXIMUM_MESH_TRIANGLES) {
                        return;
                    }
                    vertices.add(point);
                    insertInteriorVertex(triangles, vertices, vertices.size() - 1);
                    if (triangles.size() > MAXIMUM_MESH_TRIANGLES)
                        throw new IllegalArgumentException(
                                "The requested contour exceeds the mesh detail limit");
                }
            }
        }
    }

    /** Alternating local feasibility projections. Hard vertices are never moved.
     * This is a candidate recovery only: the independent complete audit decides acceptance. */
    private static void checkCancellation(final java.util.function.BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean()) throw new java.util.concurrent.CancellationException("Boundary fitting cancelled");
    }

    private static void relaxFreeVertices(
            List<Point2D> source,
            List<Triangle> triangles,
            List<Point2D> installed,
            double[][] residual,
            boolean[] fixed,
            boolean[] soft,
            Map<Integer, Point2D> targets,
            double tolerance,
            Domain domain,
            AtlasSide side,
            BoundaryArcConstraints.TargetProjector targetProjector,
            boolean allowGlobalProjection,
            boolean preferInitialQuality,
            java.util.function.BooleanSupplier cancelled) {
        final double[] x = new double[source.size()], y = new double[source.size()];
        for (int i = 0; i < x.length; i++) {
            x[i] = installed.get(i).x() + residual[0][i];
            y[i] = installed.get(i).y() + residual[1][i];
        }
        // No amount of relaxation can repair a triangle whose three corners
        // are hard constraints. Let the unchanged complete audit report it.
        for (var t : triangles) {
            if (fixed[t.a()] && fixed[t.b()] && fixed[t.c()]
                    && !soft[t.a()] && !soft[t.b()] && !soft[t.c()]
                    && (x[t.b()] - x[t.a()]) * (y[t.c()] - y[t.a()])
                            - (y[t.b()] - y[t.a()]) * (x[t.c()] - x[t.a()]) <= MESH_MIN_TRIANGLE_AREA)
                return;
        }
        // A Border projector may update soft centers only. Preserve all hard
        // endpoints and support pins independently of its correspondence search.
        final double[] hardX = x.clone(), hardY = y.clone();
        final Map<Integer, Point2D> hardTargets = new HashMap<>();
        targets.forEach((i, target) -> { if (!soft[i]) hardTargets.put(i, target); });
        final var globalSystem = HarmonicSystem.finiteElement(source, triangles, fixed);
        // Source triangles stay fixed throughout relaxation. Cache their exact
        // inverse bases once and reuse the small projection scratch arrays.
        // Arithmetic, visit order, iteration limits and final audits stay the same.
        final double[] sourceBases = new double[triangles.size() * 5];
        for (int triangleIndex = 0; triangleIndex < triangles.size(); triangleIndex++) {
            final var t = triangles.get(triangleIndex);
            final Point2D a = source.get(t.a()), b = source.get(t.b()), c = source.get(t.c());
            final double bx = b.x() - a.x(), by = b.y() - a.y(),
                    cx = c.x() - a.x(), cy = c.y() - a.y();
            final double det = bx * cy - cx * by;
            final int offset = triangleIndex * 5;
            sourceBases[offset] = det;
            sourceBases[offset + 1] = cy / det;
            sourceBases[offset + 2] = -cx / det;
            sourceBases[offset + 3] = -by / det;
            sourceBases[offset + 4] = bx / det;
        }
        // A passing triangle keeps the same Jacobian until one of its corners moves.
        // Visit pending triangles in the original order, including later neighbours
        // in this sweep and earlier neighbours in the next one.
        final int[][] incidentTriangles = incidentTriangles(source.size(), triangles);
        final BitSet pending = new BitSet(triangles.size());
        pending.set(0, triangles.size());
        final double[] beforeProjectionX = tolerance > 0 ? new double[x.length] : null;
        final double[] beforeProjectionY = tolerance > 0 ? new double[y.length] : null;
        final int[] ids = new int[3];
        final double[] gx = new double[3], gy = new double[3];
        for (int iteration = 0; iteration < 12000; iteration++) {
            if (iteration % 10 == 0) checkCancellation(cancelled);
            if (iteration == 800 && preferInitialQuality) pending.set(0, triangles.size());
            if (iteration % 10 == 0 && tolerance > 0) {
                // Projectors receive the whole coordinate field. Check every vertex after restoring hard pins.
                System.arraycopy(x, 0, beforeProjectionX, 0, x.length);
                System.arraycopy(y, 0, beforeProjectionY, 0, y.length);
                targetProjector.project(side, source, x, y, soft, targets, tolerance);
                targets.putAll(hardTargets);
                for (int i = 0; i < x.length; i++) {
                    if (fixed[i] && !soft[i]) {
                        x[i] = hardX[i];
                        y[i] = hardY[i];
                    }
                    markMovedVertex(incidentTriangles[i], pending, beforeProjectionX[i], beforeProjectionY[i], x[i], y[i]);
                }
            }
            int violations = 0;
            for (int index = pending.nextSetBit(0); index >= 0; index = pending.nextSetBit(index + 1)) {
                final Triangle t = triangles.get(index);
                int sourceBasisOffset = index * 5;
                final double det = sourceBases[sourceBasisOffset++];
                final double i00 = sourceBases[sourceBasisOffset++],
                        i01 = sourceBases[sourceBasisOffset++],
                        i10 = sourceBases[sourceBasisOffset++],
                        i11 = sourceBases[sourceBasisOffset++];
                final double j00 = (x[t.b()] - x[t.a()]) * i00 + (x[t.c()] - x[t.a()]) * i10;
                final double j01 = (x[t.b()] - x[t.a()]) * i01 + (x[t.c()] - x[t.a()]) * i11;
                final double j10 = (y[t.b()] - y[t.a()]) * i00 + (y[t.c()] - y[t.a()]) * i10;
                final double j11 = (y[t.b()] - y[t.a()]) * i01 + (y[t.c()] - y[t.a()]) * i11;
                // Prefer a gently deformed initial mesh for ordinary moves. These are
                // temporary quality preferences: after the warmup only positive area
                // is projected, and neither phase changes any hard endpoint.
                final boolean qualityWarmup = iteration < 800 && preferInitialQuality;
                if (!qualityWarmup) {
                    final double trace = j00 * j00 + j01 * j01 + j10 * j10 + j11 * j11;
                    // The largest singular value is at most sqrt(trace). Below
                    // 1e4, the rounding-dependent determinant floor is below
                    // 0.02, and a determinant of at least 0.02 also guarantees
                    // a positive smallest singular value. This is the same
                    // feasibility decision without allocating or computing the
                    // singular values. Nonfinite/extreme cases fall through to
                    // the original calculation; the complete audit still runs.
                    if (trace < 1e8 && j00 * j11 - j01 * j10 >= Math.max(.02,
                            32 * MESH_MIN_TRIANGLE_AREA / Math.abs(det))) {
                        pending.clear(index);
                        continue;
                    }
                }
                final var values = singularValues(new Jacobian2D(j00, j01, j10, j11),
                        ManualWarpValidationPolicy.FLEXIBLE_NONFOLDING);
                final double determinantFloor = numericalDeterminantFloor(det, values.maximum);
                if (qualityWarmup
                        ? j00 * j11 - j01 * j10 >= .20001 && values.minimum >= .30001
                            && values.maximum <= 2.99999 && values.anisotropy <= 2.99999
                        : j00 * j11 - j01 * j10 >= determinantFloor && values.minimum > 0) {
                    pending.clear(index);
                    continue;
                }
                violations++;
                ids[0] = t.a(); ids[1] = t.b(); ids[2] = t.c();
                final double step;
                if (qualityWarmup) {
                    final double angle =
                            .5
                                    * Math.atan2(
                                            2 * (j00 * j01 + j10 * j11),
                                            j00 * j00 + j10 * j10 - j01 * j01 - j11 * j11);
                    final double vx = Math.cos(angle), vy = Math.sin(angle);
                    final double ux0 = j00 * vx + j01 * vy,
                            uy0 = j10 * vx + j11 * vy,
                            length = Math.hypot(ux0, uy0);
                    if (length < 1e-12) continue;
                    final double ux = ux0 / length, uy = uy0 / length;
                    final var projected = ConstrainedSingularValues.nearest(
                            length, (j00 * j11 - j01 * j10) / length, .2001, .3001, 2.99, 2.99);
                    final double s1 = projected.major(), s2 = projected.minor();
                    final double e00 = j00 - (ux * s1 * vx + uy * s2 * vy),
                            e01 = j01 - (ux * s1 * vy - uy * s2 * vx);
                    final double e10 = j10 - (uy * s1 * vx - ux * s2 * vy),
                            e11 = j11 - (uy * s1 * vy + ux * s2 * vx);
                    final double gbx = e00 * i00 + e01 * i01, gby = e10 * i00 + e11 * i01;
                    final double gcx = e00 * i10 + e01 * i11, gcy = e10 * i10 + e11 * i11;
                    gx[0] = -gbx - gcx; gx[1] = gbx; gx[2] = gcx;
                    gy[0] = -gby - gcy; gy[1] = gby; gy[2] = gcy;
                    double norm = 0;
                    for (int k = 0; k < 3; k++)
                        if (!fixed[ids[k]] || soft[ids[k]]) norm += gx[k] * gx[k] + gy[k] * gy[k];
                    if (norm < 1e-24) continue;
                    step = (.5 / (1 + iteration / 4000.0)) * (e00 * e00 + e01 * e01 + e10 * e10 + e11 * e11) / norm;
                } else {
                    // Project signed area directly. Its gradient is linear in each vertex,
                    // so a triangle with one free vertex has an exact linear area correction.
                    // A spectral projection can stall near zero area in a thin constrained fan.
                    gx[0] = y[t.b()] - y[t.c()];
                    gx[1] = y[t.c()] - y[t.a()];
                    gx[2] = y[t.a()] - y[t.b()];
                    gy[0] = x[t.c()] - x[t.b()];
                    gy[1] = x[t.a()] - x[t.c()];
                    gy[2] = x[t.b()] - x[t.a()];
                    double norm = 0;
                    for (int k = 0; k < 3; k++)
                        if (!fixed[ids[k]] || soft[ids[k]]) norm += gx[k] * gx[k] + gy[k] * gy[k];
                    if (norm < 1e-24) continue;
                    final double signedArea = (x[t.b()] - x[t.a()]) * (y[t.c()] - y[t.a()])
                            - (y[t.b()] - y[t.a()]) * (x[t.c()] - x[t.a()]);
                    step = -.8 * (determinantFloor * det - signedArea) / norm;
                }
                for (int k = 0; k < 3; k++)
                    if (!fixed[ids[k]] || soft[ids[k]]) {
                        final int i = ids[k];
                        final double previousX = x[i], previousY = y[i];
                        x[i] -= step * gx[k];
                        y[i] -= step * gy[k];
                        if (soft[i]) {
                            final var target = targets.get(i);
                            final double lengthFromTarget =
                                    Math.hypot(x[i] - target.x(), y[i] - target.y());
                            if (lengthFromTarget > tolerance) {
                                x[i] =
                                        target.x()
                                                + (x[i] - target.x())
                                                        * tolerance
                                                        / lengthFromTarget;
                                y[i] =
                                        target.y()
                                                + (y[i] - target.y())
                                                        * tolerance
                                                        / lengthFromTarget;
                            }
                        }
                        if (!containsDuringRelaxation(domain.polygon, new Point2D(x[i], y[i]))) {
                            final Point2D original = source.get(i);
                            double lower = 0, upper = 1;
                            for (int bisect = 0; bisect < 24; bisect++) {
                                double f = (lower + upper) / 2;
                                if (containsDuringRelaxation(
                                        domain.polygon,
                                        new Point2D(
                                                original.x() + (x[i] - original.x()) * f,
                                                original.y() + (y[i] - original.y()) * f)))
                                    lower = f;
                                else upper = f;
                            }
                            x[i] = original.x() + (x[i] - original.x()) * lower;
                            y[i] = original.y() + (y[i] - original.y()) * lower;
                        }
                        markMovedVertex(incidentTriangles[i], pending, previousX, previousY, x[i], y[i]);
                    }
            }
            if (violations == 0) break;
            if (allowGlobalProjection && preferInitialQuality && iteration < 800 && iteration % 80 == 79) {
                projectGlobalGradients(source, triangles, x, y, globalSystem);
                pending.set(0, triangles.size());
            }
            if (iteration % 250 == 249)
                ManualWarpProgress.report(18 + (iteration + 1) * 58 / 12000,
                        "Checking positive-area mesh constraints (" + (iteration + 1)
                                + " of 12000 relaxation iterations maximum)");
        }
        for (int i = 0; i < x.length; i++)
            if (!fixed[i] || soft[i]) {
                residual[0][i] = x[i] - installed.get(i).x();
                residual[1][i] = y[i] - installed.get(i).y();
            }
    }

    private static void markMovedVertex(int[] incident, BitSet pending,
            double previousX, double previousY, double x, double y) {
        if (Double.doubleToRawLongBits(previousX) == Double.doubleToRawLongBits(x)
                && Double.doubleToRawLongBits(previousY) == Double.doubleToRawLongBits(y)) return;
        for (int neighbour : incident) pending.set(neighbour);
    }

    private static int[][] incidentTriangles(int vertexCount, List<Triangle> triangles) {
        final int[] counts = new int[vertexCount];
        for (Triangle triangle : triangles) {
            counts[triangle.a()]++;
            counts[triangle.b()]++;
            counts[triangle.c()]++;
        }
        final int[][] incident = new int[vertexCount][];
        for (int vertex = 0; vertex < vertexCount; vertex++) {
            incident[vertex] = new int[counts[vertex]];
        }
        Arrays.fill(counts, 0);
        for (int index = 0; index < triangles.size(); index++) {
            final Triangle triangle = triangles.get(index);
            incident[triangle.a()][counts[triangle.a()]++] = index;
            incident[triangle.b()][counts[triangle.b()]++] = index;
            incident[triangle.c()][counts[triangle.c()]++] = index;
        }
        return incident;
    }

    // A small positive target keeps feasibility relaxation away from a numerically collapsed
    // triangle. This is an optimization bias, not an acceptance threshold: the final audit
    // accepts every finite positive-area triangle with an accurate inverse.
    private static double numericalDeterminantFloor(double sourceDoubleArea, double major) {
        return Math.max(.02, Math.max(32 * MESH_MIN_TRIANGLE_AREA / Math.abs(sourceDoubleArea),
                32 * Math.ulp(Math.max(1.0, major)) * Math.max(1.0, major)));
    }

    private static ConstrainedSingularValues.Pair positiveAreaProjection(
            double major, double signedMinor, double determinantFloor) {
        final double positiveMajor = Math.max(major, Math.sqrt(determinantFloor));
        return new ConstrainedSingularValues.Pair(positiveMajor,
                Math.max(signedMinor, determinantFloor / positiveMajor));
    }

    /** Reconcile triangle projections over all free vertices at once. */
    private static void projectGlobalGradients(
            List<Point2D> source,
            List<Triangle> triangles,
            double[] x,
            double[] y,
            HarmonicSystem system) {
        final int[] free = system.freeIndex;
        final var adjacency = system.adjacency;
        final double[] rhsX = new double[system.diagonal.length],
                rhsY = new double[system.diagonal.length];
        if (rhsX.length == 0) return;
        for (var t : triangles) {
            final int[] ids = {t.a(), t.b(), t.c()};
            final var a = source.get(t.a());
            final var b = source.get(t.b());
            final var c = source.get(t.c());
            final double det = cross(a, b, c), area = Math.abs(det) / 2;
            final double[] gx = {
                (b.y() - c.y()) / det, (c.y() - a.y()) / det, (a.y() - b.y()) / det
            };
            final double[] gy = {
                (c.x() - b.x()) / det, (a.x() - c.x()) / det, (b.x() - a.x()) / det
            };
            double j00 = 0, j01 = 0, j10 = 0, j11 = 0;
            for (int k = 0; k < 3; k++) {
                j00 += x[ids[k]] * gx[k];
                j01 += x[ids[k]] * gy[k];
                j10 += y[ids[k]] * gx[k];
                j11 += y[ids[k]] * gy[k];
            }
            final var values = singularValues(new Jacobian2D(j00, j01, j10, j11), ManualWarpValidationPolicy.FLEXIBLE_NONFOLDING);
            final double determinantFloor = numericalDeterminantFloor(det, values.maximum);
            if (j00 * j11 - j01 * j10 < determinantFloor || !(values.minimum > 0)) {
                final double angle =
                        .5
                                * Math.atan2(
                                        2 * (j00 * j01 + j10 * j11),
                                        j00 * j00 + j10 * j10 - j01 * j01 - j11 * j11);
                final double vx = Math.cos(angle),
                        vy = Math.sin(angle),
                        ux0 = j00 * vx + j01 * vy,
                        uy0 = j10 * vx + j11 * vy,
                        length = Math.hypot(ux0, uy0);
                if (length > 1e-12) {
                    final double ux = ux0 / length, uy = uy0 / length;
                    final var projected = positiveAreaProjection(
                            length, (j00 * j11 - j01 * j10) / length, determinantFloor);
                    final double s1 = projected.major(), s2 = projected.minor();
                    j00 = ux * s1 * vx + uy * s2 * vy;
                    j01 = ux * s1 * vy - uy * s2 * vx;
                    j10 = uy * s1 * vx - ux * s2 * vy;
                    j11 = uy * s1 * vy + ux * s2 * vx;
                }
            }
            for (int k = 0; k < 3; k++)
                if (free[ids[k]] >= 0) {
                    rhsX[free[ids[k]]] += area * (j00 * gx[k] + j01 * gy[k]);
                    rhsY[free[ids[k]]] += area * (j10 * gx[k] + j11 * gy[k]);
                }
        }
        for (int i = 0; i < free.length; i++)
            if (free[i] >= 0)
                for (var n : adjacency.get(i))
                    if (free[n.vertex()] < 0) {
                        rhsX[free[i]] += n.weight() * x[n.vertex()];
                        rhsY[free[i]] += n.weight() * y[n.vertex()];
                    }
        final double[] resultX = conjugateGradient(free, adjacency, system.diagonal, rhsX);
        final double[] resultY = conjugateGradient(free, adjacency, system.diagonal, rhsY);
        for (int i = 0; i < free.length; i++)
            if (free[i] >= 0) {
                x[i] = resultX[free[i]];
                y[i] = resultY[free[i]];
            }
    }

    private static void putConstraint(Map<Integer, Point2D> targets, int vertex, Point2D target) {
        if (vertex < 0) throw new IllegalArgumentException("A constraint is outside the mesh");
        Point2D existing = targets.putIfAbsent(vertex, target);
        if (existing != null && distance(existing, target) > 1e-6)
            throw new IllegalArgumentException(
                    "Two constraints request different positions at the same point");
    }

    /**
     * Compatibility overload for review states that already contain an exact
     * outline map. New reviewer-controlled workflows use the preview-domain
     * overload and do not construct or require this map.
     *
     * <p>Controls are reviewer geometry only. They are not landmark evidence
     * and are deliberately kept in a separate typed value from
     * {@code LandmarkPair}.</p>
     */
    public static ManualHemisphereWarp2D fit(
            final List<ManualWarpControl> controls,
            final AtlasOrientation orientation,
            final BoundaryAuthoritativeTransform2D outline) {
        Objects.requireNonNull(orientation, "orientation");
        Objects.requireNonNull(outline, "outline");
        if (!orientation.confirmed()) {
            throw new IllegalArgumentException(
                    "Boundary-pinned hemisphere warp requires confirmed orientation");
        }
        if (outline.previewWidth() <= 1 || outline.previewHeight() <= 1) {
            throw new IllegalArgumentException(
                    "Reviewed outline preview dimensions must exceed one pixel");
        }
        final List<ManualWarpControl> requested = List.copyOf(
                Objects.requireNonNull(controls, "controls"));
        final EnumMap<AtlasSide, List<ManualWarpControl>> bySide =
                new EnumMap<>(AtlasSide.class);
        final Set<String> ids = new HashSet<>();
        for (final ManualWarpControl control : requested) {
            final ManualWarpControl checked = Objects.requireNonNull(
                    control, "control");
            if (!ids.add(checked.id())) {
                throw new IllegalArgumentException(
                        "Manual warp control IDs must be unique");
            }
            bySide.computeIfAbsent(checked.atlasSide(), ignored ->
                    new ArrayList<>()).add(checked);
        }
        for (final Map.Entry<AtlasSide, List<ManualWarpControl>> entry
                : bySide.entrySet()) {
            final int count = entry.getValue().size();
            if (count < MINIMUM_CONTROLS_PER_SIDE
                    || count > MAXIMUM_CONTROLS_PER_SIDE) {
                throw new IllegalArgumentException(
                        "Each active atlas side requires between "
                                + MINIMUM_CONTROLS_PER_SIDE + " and "
                                + MAXIMUM_CONTROLS_PER_SIDE + " controls");
            }
            requireTypedCapacity(entry.getKey(), entry.getValue());
        }

        final ReviewedOutlineTransform2D.MidlineEndpoints endpoints =
                outline.hemisphereMidline();
        final MidlineSegment midline = new MidlineSegment(
                endpoints.dorsal(), endpoints.ventral());
        final List<Point2D> midlinePath = outline.hemisphereMidlinePath();
        final double seamWidth = Math.max(1.0, Math.min(
                0.02 * Math.hypot(outline.previewWidth(),
                        outline.previewHeight()), 4.0));
        final double diagonal = Math.hypot(outline.previewWidth(),
                outline.previewHeight());
        final long solveStartNanos = System.nanoTime();
        final EnumMap<AtlasSide, MeshSide> meshes = new EnumMap<>(
                AtlasSide.class);
        for (final AtlasSide side : AtlasSide.values()) {
            final List<ManualWarpControl> sideControls = bySide.getOrDefault(
                    side, List.of());
            final ImageSide imageSide = imageSideFor(side, orientation);
            meshes.put(side, MeshSide.fit(side, imageSide, sideControls,
                    outline.tissueHemisphereBoundary(
                            imageSide == ImageSide.IMAGE_LEFT), midline,
                    outline.previewWidth(), outline.previewHeight(), diagonal,
                    outline.contentSha256()));
        }
        final MeshState state = new MeshState(outline, orientation, midline,
                midlinePath, meshes, requested);
        if (state.triangleCount() > MAXIMUM_MESH_TRIANGLES) {
            throw new IllegalArgumentException(
                    "Boundary-pinned hemisphere mesh exceeds the hard triangle cap: "
                            + state.triangleCount() + " > "
                            + MAXIMUM_MESH_TRIANGLES);
        }
        final MeshAudit audit = state.audit(diagonal);
        final long solveNanos = Math.max(0, System.nanoTime()
                - solveStartNanos);
        final Diagnostics diagnostics = new Diagnostics(
                ALGORITHM_REVISION, PIXEL_CENTER_CONVENTION, orientation,
                midline, outline.previewWidth(), outline.previewHeight(),
                seamWidth,
                bySide.getOrDefault(AtlasSide.LEFT, List.of()).size(),
                bySide.getOrDefault(AtlasSide.RIGHT, List.of()).size(),
                audit.minimumDeterminant(), audit.minimumSingularValue(),
                audit.maximumSingularValue(), audit.maximumAnisotropy(),
                audit.maximumDisplacement(), audit.maximumRoundTripError(),
                state.contentSha256(), state.triangleCount(),
                outline.contentSha256(), solveNanos);
        return new ManualHemisphereWarp2D(orientation, ReviewSectionMode.FULL,
                midline, midlinePath,
                outline.previewWidth(), outline.previewHeight(), seamWidth,
                diagnostics, state);
    }

    /**
     * Fits the normal reviewer-controlled field directly in immutable tissue
     * preview coordinates. No exact outline map is constructed or required.
     * Suggested boundary points are ordinary movable controls; only the
     * anatomical seam, preview edge, and opposite side are fixed identity.
     */
    public static ManualHemisphereWarp2D fit(
            final List<ManualWarpControl> controls,
            final AtlasOrientation orientation,
            final int previewWidth,
            final int previewHeight) {
        return fit(controls, orientation, ReviewSectionMode.FULL,
                previewWidth, previewHeight);
    }

    /** Fits the selected reviewer section contract in preview coordinates. */
    public static ManualHemisphereWarp2D fit(
            final List<ManualWarpControl> controls,
            final AtlasOrientation orientation,
            final ReviewSectionMode reviewSectionMode,
            final int previewWidth,
            final int previewHeight) {
        Objects.requireNonNull(orientation, "orientation");
        Objects.requireNonNull(reviewSectionMode, "reviewSectionMode");
        if (!orientation.confirmed()) {
            throw new IllegalArgumentException(
                    "Manual side-local warp requires confirmed orientation");
        }
        final double centreX = (previewWidth - 1.0) * 0.5;
        return fitPreviewDomain(controls, orientation, reviewSectionMode,
                new MidlineSegment(new Point2D(centreX, 0),
                        new Point2D(centreX, previewHeight - 1.0)),
                previewWidth, previewHeight);
    }

    /**
     * Fits the reviewer-controlled field around the anatomical midline after
     * the joined atlas has been translated, rotated, and uniformly scaled in
     * preview space. Full and Half reviews must use this overload after coarse
     * placement so their immutable seam follows the placed atlas rather than
     * the centre of the preview window. Disjoined domains retain the same
     * recorded line for deterministic side provenance but do not constrain
     * either independent side to it.
     */
    public static ManualHemisphereWarp2D fit(
            final List<ManualWarpControl> controls,
            final AtlasOrientation orientation,
            final ReviewSectionMode reviewSectionMode,
            final MidlineSegment mappedAtlasMidline,
            final int previewWidth,
            final int previewHeight) {
        Objects.requireNonNull(orientation, "orientation");
        Objects.requireNonNull(reviewSectionMode, "reviewSectionMode");
        if (!orientation.confirmed()) {
            throw new IllegalArgumentException(
                    "Manual side-local warp requires confirmed orientation");
        }
        return fitPreviewDomain(controls, orientation, reviewSectionMode,
                Objects.requireNonNull(mappedAtlasMidline,
                        "mappedAtlasMidline"),
                previewWidth, previewHeight);
    }

    /**
     * Fits one or two independently bounded atlas-side fields.
     *
     * @param controls one entry per fitted atlas side
     * @param orientation explicit confirmed atlas-to-image orientation
     * @param dorsalMidline confirmed post-outline dorsal midline anchor
     * @param ventralMidline confirmed post-outline ventral midline anchor
     */
    public static ManualHemisphereWarp2D fit(
            final List<SideControls> controls,
            final AtlasOrientation orientation,
            final Point2D dorsalMidline,
            final Point2D ventralMidline,
            final int previewWidth,
            final int previewHeight) {
        Objects.requireNonNull(orientation, "orientation");
        if (!orientation.confirmed()) {
            throw new IllegalArgumentException(
                    "Hemisphere warp requires an explicit confirmed orientation");
        }
        if (previewWidth <= 1 || previewHeight <= 1) {
            throw new IllegalArgumentException(
                    "Preview width and height must exceed one pixel");
        }
        final MidlineSegment midline = new MidlineSegment(
                Objects.requireNonNull(dorsalMidline, "dorsalMidline"),
                Objects.requireNonNull(ventralMidline, "ventralMidline"));
        final List<ManualWarpControl> typed = new ArrayList<>();
        for (final SideControls sideControls : Objects.requireNonNull(
                controls, "controls")) {
            final List<Point2D> sources = sideControls.sourcePoints();
            final List<Point2D> targets = sideControls.targetPoints();
            if (sources.size() != targets.size()) {
                throw new IllegalArgumentException(
                        "Legacy source and target control counts must match");
            }
            for (int index = 0; index < sources.size(); index++) {
                typed.add(new ManualWarpControl(
                        "legacy-" + sideControls.atlasSide() + "-" + index,
                        sideControls.atlasSide(),
                        ManualWarpControlOrigin.USER_PLACED_INTERIOR,
                        "legacy", "", sources.get(index), targets.get(index)));
            }
        }
        return fitPreviewDomain(typed, orientation, ReviewSectionMode.FULL,
                midline,
                previewWidth, previewHeight);
    }

    private static ManualHemisphereWarp2D fitPreviewDomain(
            final List<ManualWarpControl> controls,
            final AtlasOrientation orientation,
            final ReviewSectionMode reviewSectionMode,
            final MidlineSegment midline,
            final int previewWidth,
            final int previewHeight) {
        final EnumMap<AtlasSide, List<ManualWarpControl>> bySide =
                new EnumMap<>(AtlasSide.class);
        for (final ManualWarpControl control : controls) {
            bySide.computeIfAbsent(control.atlasSide(), ignored ->
                    new ArrayList<>()).add(control);
        }
        for (final Map.Entry<AtlasSide, List<ManualWarpControl>> entry
                : bySide.entrySet()) {
            if (entry.getValue().size() < MINIMUM_CONTROLS_PER_SIDE
                    || entry.getValue().size() > MAXIMUM_CONTROLS_PER_SIDE) {
                final int count = entry.getValue().size();
                final ManualWarpFailureKind kind = count
                        < MINIMUM_CONTROLS_PER_SIDE
                        ? ManualWarpFailureKind.TOO_FEW_CONTROLS
                        : ManualWarpFailureKind.CONTROL_LIMIT;
                throw new ManualWarpException(kind,
                        count < MINIMUM_CONTROLS_PER_SIDE
                                ? "Set at least 4 points on this side before warping."
                                : "This side supports at most 304 points: 48 border and 256 interior/structure points.",
                        "controlCount=" + count + "; side="
                                + entry.getKey());
            }
            requireTypedCapacity(entry.getKey(), entry.getValue());
        }
        final long start = System.nanoTime();
        final MeshState state = MeshState.previewDomain(
                controls, orientation, reviewSectionMode, midline,
                previewWidth, previewHeight);
        if (state.triangleCount() > MAXIMUM_MESH_TRIANGLES) {
            throw new IllegalArgumentException(
                    "Hemisphere mesh exceeds the hard triangle cap");
        }
        final MeshAudit audit = state.audit(Math.hypot(previewWidth,
                previewHeight));
        final Diagnostics diagnostics = new Diagnostics(
                ALGORITHM_REVISION, PIXEL_CENTER_CONVENTION, orientation,
                midline, previewWidth, previewHeight, 1.0,
                bySide.getOrDefault(AtlasSide.LEFT, List.of()).size(),
                bySide.getOrDefault(AtlasSide.RIGHT, List.of()).size(),
                audit.minimumDeterminant(), audit.minimumSingularValue(),
                audit.maximumSingularValue(), audit.maximumAnisotropy(),
                audit.maximumDisplacement(), audit.maximumRoundTripError(),
                state.contentSha256(), state.triangleCount(), "",
                Math.max(0, System.nanoTime() - start));
        return new ManualHemisphereWarp2D(orientation, reviewSectionMode,
                midline,
                List.of(midline.dorsal(), midline.ventral()),
                previewWidth, previewHeight, 1.0, diagnostics, state);
    }

    private static void requireTypedCapacity(
            final AtlasSide side,
            final List<ManualWarpControl> controls) {
        final long boundary = controls.stream().filter(control ->
                control.origin()
                        == ManualWarpControlOrigin.ATLAS_TISSUE_BOUNDARY_PAIR)
                .count();
        final long refinement = controls.size() - boundary;
        if (boundary > MAXIMUM_BOUNDARY_CONTROLS_PER_SIDE) {
            throw new ManualWarpException(
                    ManualWarpFailureKind.CONTROL_LIMIT,
                    "This side supports at most 48 outer-border points. Choose a lower Border density or restart the border.",
                    "boundaryControlCount=" + boundary + "; side=" + side);
        }
        if (refinement > MAXIMUM_REFINEMENT_CONTROLS_PER_SIDE) {
            throw new ManualWarpException(
                    ManualWarpFailureKind.CONTROL_LIMIT,
                    "This side supports at most 256 interior and structure points. Reduce a group or reset the side.",
                    "refinementControlCount=" + refinement + "; side="
                            + side);
        }
        final Map<String, Long> groups = controls.stream()
                .filter(control -> control.origin()
                        != ManualWarpControlOrigin.ATLAS_TISSUE_BOUNDARY_PAIR)
                .collect(java.util.stream.Collectors.groupingBy(
                        ManualWarpControl::groupId,
                        java.util.stream.Collectors.counting()));
        groups.forEach((group, count) -> {
            if (count > MAXIMUM_CONTROLS_PER_GROUP) {
                throw new ManualWarpException(
                        ManualWarpFailureKind.CONTROL_LIMIT,
                        "A refinement group supports at most 64 points. Choose a lower density or replace that group.",
                        "group=" + group + "; count=" + count
                                + "; side=" + side);
            }
        });
    }

    /** Convenience overload preserving ordered left and right point lists. */
    public static ManualHemisphereWarp2D fit(
            final List<Point2D> atlasLeftSources,
            final List<Point2D> atlasLeftTargets,
            final List<Point2D> atlasRightSources,
            final List<Point2D> atlasRightTargets,
            final AtlasOrientation orientation,
            final Point2D dorsalMidline,
            final Point2D ventralMidline,
            final int previewWidth,
            final int previewHeight) {
        final List<SideControls> controls = new ArrayList<>(2);
        if (!Objects.requireNonNull(
                atlasLeftSources, "atlasLeftSources").isEmpty()
                || !Objects.requireNonNull(
                atlasLeftTargets, "atlasLeftTargets").isEmpty()) {
            controls.add(new SideControls(AtlasSide.LEFT,
                    atlasLeftSources, atlasLeftTargets));
        }
        if (!Objects.requireNonNull(
                atlasRightSources, "atlasRightSources").isEmpty()
                || !Objects.requireNonNull(
                atlasRightTargets, "atlasRightTargets").isEmpty()) {
            controls.add(new SideControls(AtlasSide.RIGHT,
                    atlasRightSources, atlasRightTargets));
        }
        return fit(controls, orientation, dorsalMidline, ventralMidline,
                previewWidth, previewHeight);
    }

    /** Applies the complete preview-pixel to preview-pixel warp. */
    public Point2D apply(final Point2D previewPixelCenter) {
        final Point2D point = Objects.requireNonNull(
                previewPixelCenter, "previewPixelCenter");
        return meshState.apply(point);
    }

    /**
     * Applies a field while checking the caller's atlas-side identity. This
     * prevents a reflected rendering path from accidentally swapping sides.
     */
    public Point2D apply(
            final AtlasSide atlasSide,
            final Point2D previewPixelCenter) {
        Objects.requireNonNull(atlasSide, "atlasSide");
        final Point2D point = Objects.requireNonNull(
                previewPixelCenter, "previewPixelCenter");
        return meshState.apply(atlasSide, point);
    }

    /** Returns the analytic forward Jacobian. */
    public Jacobian2D jacobian(final Point2D previewPixelCenter) {
        final Point2D point = Objects.requireNonNull(
                previewPixelCenter, "previewPixelCenter");
        return meshState.jacobian(point);
    }

    /** Inverts one warped preview coordinate with bounded damped Newton steps. */
    public Point2D inverse(final Point2D warpedPreviewPixelCenter) {
        final Point2D target = Objects.requireNonNull(
                warpedPreviewPixelCenter, "warpedPreviewPixelCenter");
        return meshState.inverse(target);
    }

    /**
     * Inverts a field selected from the raw anatomical atlas side. Callers
     * that render atlas geometry should preserve the raw atlas X side and use
     * this overload rather than reclassifying a deformed preview coordinate.
     */
    public Point2D inverse(
            final AtlasSide atlasSide,
            final Point2D warpedPreviewPixelCenter) {
        Objects.requireNonNull(atlasSide, "atlasSide");
        final Point2D target = Objects.requireNonNull(
                warpedPreviewPixelCenter, "warpedPreviewPixelCenter");
        return meshState.inverse(atlasSide, target);
    }

    public CoordinateSpace2D sourceSpace() {
        return CoordinateSpace2D.PREVIEW_PIXEL;
    }

    public CoordinateSpace2D destinationSpace() {
        return CoordinateSpace2D.PREVIEW_PIXEL;
    }

    public String algorithmRevision() {
        return diagnostics.algorithmRevision();
    }

    public AtlasOrientation orientation() {
        return orientation;
    }

    public ReviewSectionMode reviewSectionMode() {
        return reviewSectionMode;
    }

    public MidlineSegment imageMidline() {
        return imageMidline;
    }

    /** Active anatomical-side seam in final tissue/preview coordinates. */
    public List<Point2D> imageMidlinePath() {
        return imageMidlinePath;
    }

    public int previewWidth() {
        return previewWidth;
    }

    public int previewHeight() {
        return previewHeight;
    }

    public double seamWidth() {
        return seamWidth;
    }

    public boolean hasControls(final AtlasSide atlasSide) {
        return meshState.hasControls(Objects.requireNonNull(
                atlasSide, "atlasSide"));
    }

    /**
     * Immutable typed controls for one anatomical side. The return type is an
     * immutable list; it additionally retains the small {@code isPresent} /
     * {@code orElseThrow} compatibility surface used by pre-mesh callers.
     */
    public ControlView controls(final AtlasSide atlasSide) {
        final AtlasSide checked = Objects.requireNonNull(
                atlasSide, "atlasSide");
        return new ControlView(checked, meshState.controls(checked), null);
    }

    /** Returns all typed controls in deterministic anatomical-side order. */
    public List<ManualWarpControl> controls() {
        return meshState.controls();
    }

    /** Explicitly named alias for callers migrating from the old API. */
    public List<ManualWarpControl> manualControls(final AtlasSide atlasSide) {
        return List.copyOf(controls(atlasSide));
    }

    /** Returns per-side fit evidence without exposing mutable solver arrays. */
    public Optional<SideDiagnostics> sideDiagnostics(
            final AtlasSide atlasSide) {
        return meshState.sideDiagnostics(Objects.requireNonNull(
                atlasSide, "atlasSide"));
    }

    public Diagnostics diagnostics() {
        return diagnostics;
    }

    /** Legacy exact-outline hash, or blank for the normal preview-domain field. */
    public String outlineContentSha256() {
        return diagnostics.outlineContentSha256();
    }

    /** Maps a preview path while inserting vertices at crossed mesh edges. */
    public List<Point2D> mapPath(
            final List<Point2D> path,
            final boolean closed) {
        final List<Point2D> checked = List.copyOf(
                Objects.requireNonNull(path, "path"));
        final int minimum = closed ? 3 : 2;
        if (checked.size() < minimum) {
            throw new IllegalArgumentException(
                    "The path requires at least " + minimum + " points");
        }
        return meshState.mapPath(checked, closed);
    }

    /** Maps a path through exactly one raw anatomical atlas-side field. */
    public List<Point2D> mapPath(
            final AtlasSide atlasSide,
            final List<Point2D> path,
            final boolean closed) {
        Objects.requireNonNull(atlasSide, "atlasSide");
        final List<Point2D> checked = List.copyOf(
                Objects.requireNonNull(path, "path"));
        final int minimum = closed ? 3 : 2;
        if (checked.size() < minimum) {
            throw new IllegalArgumentException(
                    "The path requires at least " + minimum + " points");
        }
        return meshState.mapPath(atlasSide, checked, closed);
    }

    /** Source vertices at every affine-patch crossing, without joining separate paths. */
    public List<Point2D> sourcePathAtMeshCrossings(
            final AtlasSide side, final List<Point2D> path, final boolean closed) {
        Objects.requireNonNull(side, "side");
        final List<Point2D> checked = List.copyOf(path);
        if (checked.size() < (closed ? 3 : 2))
            throw new IllegalArgumentException("Exterior path is too short");
        final MeshSide mesh = meshState.meshes.get(side);
        if (mesh == null) return checked;
        final List<SegmentBounds> meshSegments = mesh.sourceEdgeBounds();
        final List<Point2D> result = new ArrayList<>();
        for (int segment = 0; segment < (closed ? checked.size() : checked.size() - 1); segment++) {
            final Point2D start = checked.get(segment);
            final Point2D end = checked.get((segment + 1) % checked.size());
            final SegmentBounds pathSegment = SegmentBounds.of(start, end);
            final List<Double> fractions = new ArrayList<>(List.of(0.0, 1.0));
            for (final SegmentBounds edge : meshSegments) {
                if (!pathSegment.mayIntersect(edge)) continue;
                addSegmentIntersection(fractions, start, end,
                        edge.start(), edge.end());
            }
            fractions.sort(Double::compareTo);
            for (double fraction : uniqueParameters(fractions))
                MeshState.addDistinct(result, interpolate(start, end, fraction));
        }
        if (closed && distance(result.get(0), result.get(result.size() - 1)) <= MESH_EPSILON)
            result.remove(result.size() - 1);
        return List.copyOf(result);
    }

    public ImageSide imageSide(final AtlasSide atlasSide) {
        return imageSideFor(Objects.requireNonNull(
                atlasSide, "atlasSide"), orientation);
    }

    @Override
    public boolean equals(final Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof ManualHemisphereWarp2D warp)) {
            return false;
        }
        // Solve timing is diagnostic metadata and is intentionally not part
        // of deterministic transform identity.  The content hash covers the
        // immutable outline, controls, topology, and solved displacement;
        // using it here makes replay equality stable across runs.
        return diagnostics.contentSha256().equals(
                warp.diagnostics.contentSha256());
    }

    @Override
    public int hashCode() {
        return diagnostics.contentSha256().hashCode();
    }

    private static void updateString(
            final MessageDigest digest,
            final String value) {
        final byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        updateInt(digest, bytes.length);
        digest.update(bytes);
    }

    private static void updatePoint(
            final MessageDigest digest,
            final Point2D point) {
        updateDouble(digest, point.x());
        updateDouble(digest, point.y());
    }

    private static void updateInt(
            final MessageDigest digest,
            final int value) {
        digest.update(ByteBuffer.allocate(Integer.BYTES)
                .putInt(value).array());
    }

    private static void updateDouble(
            final MessageDigest digest,
            final double value) {
        final double canonical = value == 0 ? 0 : value;
        digest.update(ByteBuffer.allocate(Long.BYTES)
                .putLong(Double.doubleToLongBits(canonical)).array());
    }

    private static void requireDistinct(
            final List<Point2D> points,
            final String name) {
        final Set<Point2D> unique = new HashSet<>();
        for (final Point2D point : points) {
            if (!unique.add(Objects.requireNonNull(point, name + " point"))) {
                throw new IllegalArgumentException(
                        "Hemisphere " + name + " controls must be distinct");
            }
        }
    }

    private static void requireInsidePreview(
            final Point2D point,
            final int width,
            final int height,
            final String name) {
        if (point.x() < 0 || point.x() > width - 1.0
                || point.y() < 0 || point.y() > height - 1.0) {
            throw new IllegalArgumentException(
                    name + " must lie inside the preview");
        }
    }

    private static boolean onImageSide(
            final Point2D point,
            final ImageSide side,
            final MidlineSegment midline,
            final boolean allowMidline) {
        final double signed = midline.signedDistance(point);
        if (side == ImageSide.IMAGE_LEFT) {
            return allowMidline ? signed >= -SIDE_EPSILON
                    : signed > SIDE_EPSILON;
        }
        return allowMidline ? signed <= SIDE_EPSILON
                : signed < -SIDE_EPSILON;
    }

    private static ImageSide imageSideFor(
            final AtlasSide atlasSide,
            final AtlasOrientation orientation) {
        final boolean same = !orientation.reflected();
        if (atlasSide == AtlasSide.LEFT) {
            return same ? ImageSide.IMAGE_LEFT : ImageSide.IMAGE_RIGHT;
        }
        return same ? ImageSide.IMAGE_RIGHT : ImageSide.IMAGE_LEFT;
    }

    private static AtlasSide atlasSideFor(
            final ImageSide imageSide,
            final AtlasOrientation orientation) {
        if (!orientation.reflected()) {
            return imageSide == ImageSide.IMAGE_LEFT
                    ? AtlasSide.LEFT : AtlasSide.RIGHT;
        }
        return imageSide == ImageSide.IMAGE_LEFT
                ? AtlasSide.RIGHT : AtlasSide.LEFT;
    }

    private static boolean allFinite(final double... values) {
        for (final double value : values) {
            if (!Double.isFinite(value)) {
                return false;
            }
        }
        return true;
    }

    /** Geometry required by a fresh fit; installed meshes keep their original cage. */
    private static List<Point2D> domainExtentPoints(
            final List<ManualWarpControl> controls,
            final List<ManualWarpConstraints.BoundaryAnchor> anchors,
            final AtlasSide side) {
        final List<Point2D> points = new ArrayList<>(2 * controls.size() + 2 * anchors.size());
        for (final ManualWarpControl control : controls) {
            if (control.atlasSide() == side) {
                points.add(control.sourcePoint());
                points.add(control.targetPoint());
            }
        }
        for (final ManualWarpConstraints.BoundaryAnchor anchor : anchors) {
            if (anchor.side() == side) {
                points.add(anchor.source());
                points.add(anchor.target());
            }
        }
        return List.copyOf(points);
    }

    private static synchronized MeshTopology cachedTopology(
            final String key,
            final Supplier<MeshTopology> builder) {
        final MeshTopology cached = TOPOLOGY_CACHE.get(key);
        if (cached != null) {
            return cached;
        }
        final MeshTopology built = Objects.requireNonNull(
                builder.get(), "builtTopology");
        TOPOLOGY_CACHE.put(key, built);
        topologyBuildCount++;
        while (TOPOLOGY_CACHE.size() > TOPOLOGY_CACHE_CAPACITY) {
            final String eldest = TOPOLOGY_CACHE.keySet().iterator().next();
            TOPOLOGY_CACHE.remove(eldest);
        }
        return built;
    }

    static synchronized void clearTopologyCacheForTests() {
        TOPOLOGY_CACHE.clear();
        topologyBuildCount = 0;
    }

    static synchronized long topologyBuildCountForTests() {
        return topologyBuildCount;
    }

    /** Anatomical atlas side, independent of screen reflection. */
    public enum AtlasSide {
        LEFT,
        RIGHT
    }

    /** Image/display side after applying explicit orientation. */
    public enum ImageSide {
        IMAGE_LEFT,
        IMAGE_RIGHT
    }

    /** Ordered controls for one anatomical atlas side. */
    public record SideControls(
            AtlasSide atlasSide,
            List<Point2D> sourcePoints,
            List<Point2D> targetPoints) {

        public SideControls {
            atlasSide = Objects.requireNonNull(atlasSide, "atlasSide");
            sourcePoints = List.copyOf(Objects.requireNonNull(
                    sourcePoints, "sourcePoints"));
            targetPoints = List.copyOf(Objects.requireNonNull(
                    targetPoints, "targetPoints"));
        }
    }

    /**
     * Immutable list view for one side's typed controls. {@code isPresent()}
     * and {@code orElseThrow()} are retained as source-compatible helpers for
     * the pre-Phase-5L integration while the primary API is a list.
     */
    public static final class ControlView
            extends java.util.AbstractList<ManualWarpControl> {
        private final AtlasSide atlasSide;
        private final List<ManualWarpControl> values;
        private final SideControls legacy;

        private ControlView(
                final AtlasSide atlasSide,
                final List<ManualWarpControl> values,
                final SideControls legacy) {
            this.atlasSide = Objects.requireNonNull(atlasSide, "atlasSide");
            this.values = List.copyOf(Objects.requireNonNull(
                    values, "values"));
            this.legacy = legacy;
        }

        @Override
        public ManualWarpControl get(final int index) {
            return values.get(index);
        }

        @Override
        public int size() {
            return values.size();
        }

        public boolean isPresent() {
            return !values.isEmpty();
        }

        public SideControls orElseThrow() {
            if (values.isEmpty()) {
                throw new java.util.NoSuchElementException(
                        "No controls for atlas side " + atlasSide);
            }
            if (legacy != null) {
                return legacy;
            }
            final List<Point2D> sources = values.stream()
                    .map(ManualWarpControl::sourcePoint).toList();
            final List<Point2D> targets = values.stream()
                    .map(ManualWarpControl::targetPoint).toList();
            return new SideControls(atlasSide, sources, targets);
        }
    }

    /** Public immutable residual and support evidence for one fitted side. */
    public record SideDiagnostics(
            AtlasSide atlasSide,
            ImageSide imageSide,
            int controlCount,
            double supportRadius,
            double maximumRequestedDisplacement,
            double controlRms,
            int meshTriangleCount) {

        public SideDiagnostics(
                final AtlasSide atlasSide,
                final ImageSide imageSide,
                final int controlCount,
                final double supportRadius,
                final double maximumRequestedDisplacement,
                final double controlRms) {
            this(atlasSide, imageSide, controlCount, supportRadius,
                    maximumRequestedDisplacement, controlRms, 0);
        }

        public SideDiagnostics {
            atlasSide = Objects.requireNonNull(atlasSide, "atlasSide");
            imageSide = Objects.requireNonNull(imageSide, "imageSide");
            if (controlCount < MINIMUM_CONTROLS_PER_SIDE
                    || !allFinite(supportRadius,
                    maximumRequestedDisplacement, controlRms)
                    || supportRadius <= 0
                    || maximumRequestedDisplacement < 0
                    || controlRms < 0 || meshTriangleCount < 0) {
                throw new IllegalArgumentException(
                        "Side diagnostics must describe a valid fitted side");
            }
        }
    }

    /**
     * Directed confirmed post-outline dorsal-to-ventral image midline.
     * Positive signed distance is image-left for the D-to-V direction.
     */
    public record MidlineSegment(Point2D dorsal, Point2D ventral) {

        public MidlineSegment {
            dorsal = Objects.requireNonNull(dorsal, "dorsal");
            ventral = Objects.requireNonNull(ventral, "ventral");
            if (dorsal.equals(ventral)) {
                throw new IllegalArgumentException(
                        "Dorsal and ventral midline anchors must be distinct");
            }
        }

        public double length() {
            return Math.hypot(ventral.x() - dorsal.x(),
                    ventral.y() - dorsal.y());
        }

        public double normalX() {
            return -(ventral.y() - dorsal.y()) / length();
        }

        public double normalY() {
            return (ventral.x() - dorsal.x()) / length();
        }

        /** Positive is image-left, negative is image-right. */
        public double signedDistance(final Point2D point) {
            final Point2D checked = Objects.requireNonNull(point, "point");
            return normalX() * (checked.x() - dorsal.x())
                    + normalY() * (checked.y() - dorsal.y());
        }

        public Optional<ImageSide> imageSide(final Point2D point) {
            final double distance = signedDistance(point);
            if (Math.abs(distance) <= SIDE_EPSILON) {
                return Optional.empty();
            }
            return Optional.of(distance > 0
                    ? ImageSide.IMAGE_LEFT : ImageSide.IMAGE_RIGHT);
        }

        public Point2D pointAt(final double fraction) {
            if (!Double.isFinite(fraction)) {
                throw new IllegalArgumentException(
                        "Midline fraction must be finite");
            }
            return new Point2D(
                    dorsal.x() + fraction * (ventral.x() - dorsal.x()),
                    dorsal.y() + fraction * (ventral.y() - dorsal.y()));
        }
    }

    /** Immutable safety and provenance evidence for an accepted warp. */
    public record Diagnostics(
            String algorithmRevision,
            String pixelCenterConvention,
            AtlasOrientation orientation,
            MidlineSegment imageMidline,
            int previewWidth,
            int previewHeight,
            double seamWidth,
            int atlasLeftControlCount,
            int atlasRightControlCount,
            double minimumJacobianDeterminant,
            double minimumSingularValue,
            double maximumSingularValue,
            double maximumAnisotropy,
            double maximumDisplacement,
            double maximumInverseRoundTripError,
            String contentSha256,
            int meshTriangleCount,
            String outlineContentSha256,
            long solveNanos) {

        public Diagnostics(
                final String algorithmRevision,
                final String pixelCenterConvention,
                final AtlasOrientation orientation,
                final MidlineSegment imageMidline,
                final int previewWidth,
                final int previewHeight,
                final double seamWidth,
                final int atlasLeftControlCount,
                final int atlasRightControlCount,
                final double minimumJacobianDeterminant,
                final double minimumSingularValue,
                final double maximumSingularValue,
                final double maximumAnisotropy,
                final double maximumDisplacement,
                final double maximumInverseRoundTripError,
                final String contentSha256) {
            this(algorithmRevision, pixelCenterConvention, orientation,
                    imageMidline, previewWidth, previewHeight, seamWidth,
                    atlasLeftControlCount, atlasRightControlCount,
                    minimumJacobianDeterminant, minimumSingularValue,
                    maximumSingularValue, maximumAnisotropy,
                    maximumDisplacement, maximumInverseRoundTripError,
                    contentSha256, 0, "", 0);
        }

        public Diagnostics {
            algorithmRevision = Objects.requireNonNull(
                    algorithmRevision, "algorithmRevision");
            pixelCenterConvention = Objects.requireNonNull(
                    pixelCenterConvention, "pixelCenterConvention");
            orientation = Objects.requireNonNull(orientation, "orientation");
            imageMidline = Objects.requireNonNull(
                    imageMidline, "imageMidline");
            contentSha256 = Objects.requireNonNull(
                    contentSha256, "contentSha256");
            outlineContentSha256 = Objects.requireNonNull(
                    outlineContentSha256, "outlineContentSha256");
            if (!contentSha256.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException(
                        "contentSha256 must be lowercase SHA-256 hex");
            }
            if (previewWidth <= 1 || previewHeight <= 1
                    || atlasLeftControlCount < 0
                    || atlasRightControlCount < 0
                    || atlasLeftControlCount + atlasRightControlCount
                    < MINIMUM_CONTROLS_PER_SIDE
                    || !allFinite(seamWidth,
                    minimumJacobianDeterminant, minimumSingularValue,
                    maximumSingularValue, maximumAnisotropy,
                    maximumDisplacement, maximumInverseRoundTripError)
                    || seamWidth <= 0
                    || minimumJacobianDeterminant <= 0 || minimumSingularValue <= 0
                    || (policyForAlgorithm(algorithmRevision).bounded()
                        && (minimumJacobianDeterminant < MINIMUM_JACOBIAN_DETERMINANT
                            || minimumSingularValue < MINIMUM_SINGULAR_VALUE
                            || maximumSingularValue > MAXIMUM_SINGULAR_VALUE
                            || maximumAnisotropy > MAXIMUM_ANISOTROPY))
                    || maximumDisplacement < 0
                    || maximumInverseRoundTripError < 0
                    || meshTriangleCount < 0
                    || solveNanos < 0
                    || (!outlineContentSha256.isEmpty()
                    && !outlineContentSha256.matches("[0-9a-f]{64}"))) {
                throw new IllegalArgumentException(
                        "Diagnostics must describe a safely accepted hemisphere warp");
            }
        }

        public String contentHash() {
            return contentSha256;
        }

        public double solveMillis() {
            return solveNanos / 1_000_000.0;
        }
    }

    /** Row-major derivative of forward preview coordinates. */
    public record Jacobian2D(
            double m00,
            double m01,
            double m10,
            double m11) {

        private static final Jacobian2D IDENTITY =
                new Jacobian2D(1, 0, 0, 1);

        public Jacobian2D {
            if (!Double.isFinite(m00) || !Double.isFinite(m01)
                    || !Double.isFinite(m10) || !Double.isFinite(m11)) {
                throw new IllegalArgumentException(
                        "Jacobian entries must be finite");
            }
        }

        public double determinant() {
            return m00 * m11 - m01 * m10;
        }
    }

    private record SingularValues(
            double minimum,
            double maximum,
            double anisotropy) {
    }

    private static SingularValues singularValues(
            final Jacobian2D jacobian) {
        final double trace = jacobian.m00() * jacobian.m00()
                + jacobian.m01() * jacobian.m01()
                + jacobian.m10() * jacobian.m10()
                + jacobian.m11() * jacobian.m11();
        final double determinant = jacobian.determinant();
        final double discriminant = Math.max(0,
                trace * trace - 4 * determinant * determinant);
        final double maximumSquared = 0.5
                * (trace + Math.sqrt(discriminant));
        final double minimumSquared = 0.5
                * (trace - Math.sqrt(discriminant));
        final double maximum = Math.sqrt(Math.max(0, maximumSquared));
        final double minimum = Math.sqrt(Math.max(0, minimumSquared));
        final double anisotropy = minimum > 0
                ? maximum / minimum : Double.POSITIVE_INFINITY;
        return new SingularValues(minimum, maximum, anisotropy);
    }

    private static SingularValues singularValues(Jacobian2D jacobian, ManualWarpValidationPolicy policy) {
        final var legacy = singularValues(jacobian);
        if (policy.bounded()) return legacy;
        // Product of singular values equals abs(det); avoids cancellation under strong compression.
        final double minimum = legacy.maximum > 0 ? Math.abs(jacobian.determinant()) / legacy.maximum : 0;
        return new SingularValues(minimum, legacy.maximum,
                minimum > 0 ? legacy.maximum / minimum : Double.POSITIVE_INFINITY);
    }

    /* ---------------------------------------------------------------------
     * Shared hidden piecewise-affine field implementation. The optional
     * exact-outline domain is retained only for review-state compatibility.
     * ------------------------------------------------------------------ */

    private static final double MESH_EPSILON = 1e-8;
    private static final double MESH_CONTAINMENT_EPSILON = 1e-7;
    private static final double MESH_MIN_TRIANGLE_AREA = 1e-10;

    private static final class MeshState {
        private final BoundaryAuthoritativeTransform2D outline;
        private final AtlasOrientation orientation;
        private final ReviewSectionMode reviewSectionMode;
        private final MidlineSegment midline;
        private final List<Point2D> midlinePath;
        private final int previewWidth;
        private final int previewHeight;
        private final EnumMap<AtlasSide, MeshSide> meshes;
        private final List<ManualWarpControl> allControls;
        private final String contentSha256;

        private MeshState(
                final BoundaryAuthoritativeTransform2D outline,
                final AtlasOrientation orientation,
                final MidlineSegment midline,
                final List<Point2D> midlinePath,
                final EnumMap<AtlasSide, MeshSide> meshes,
                final List<ManualWarpControl> allControls) {
            this.outline = Objects.requireNonNull(outline, "outline");
            this.orientation = Objects.requireNonNull(orientation,
                    "orientation");
            this.reviewSectionMode = ReviewSectionMode.FULL;
            this.midline = Objects.requireNonNull(midline, "midline");
            this.midlinePath = List.copyOf(Objects.requireNonNull(
                    midlinePath, "midlinePath"));
            this.previewWidth = outline.previewWidth();
            this.previewHeight = outline.previewHeight();
            this.meshes = new EnumMap<>(meshes);
            this.allControls = List.copyOf(allControls);
            this.contentSha256 = meshContentHash();
        }

        private MeshState(
                final int previewWidth,
                final int previewHeight,
                final AtlasOrientation orientation,
                final ReviewSectionMode reviewSectionMode,
                final MidlineSegment midline,
                final List<Point2D> midlinePath,
                final EnumMap<AtlasSide, MeshSide> meshes,
                final List<ManualWarpControl> allControls) {
            this.outline = null;
            this.orientation = Objects.requireNonNull(orientation,
                    "orientation");
            this.reviewSectionMode = Objects.requireNonNull(
                    reviewSectionMode, "reviewSectionMode");
            this.midline = Objects.requireNonNull(midline, "midline");
            this.midlinePath = List.copyOf(Objects.requireNonNull(
                    midlinePath, "midlinePath"));
            this.previewWidth = previewWidth;
            this.previewHeight = previewHeight;
            this.meshes = new EnumMap<>(meshes);
            this.allControls = List.copyOf(allControls);
            this.contentSha256 = meshContentHash();
        }

        private static MeshState previewDomain(
                final List<ManualWarpControl> controls,
                final AtlasOrientation orientation,
                final ReviewSectionMode reviewSectionMode,
                final MidlineSegment midline,
                final int width,
                final int height) {
            final double diagonal = Math.hypot(width, height);
            final EnumMap<AtlasSide, MeshSide> meshes = new EnumMap<>(
                    AtlasSide.class);
            for (final AtlasSide side : AtlasSide.values()) {
                final ImageSide imageSide = imageSideFor(side, orientation);
                final List<ManualWarpControl> sideControls = controls.stream()
                        .filter(control -> control.atlasSide() == side).toList();
                final Domain domain;
                try {
                    domain = reviewSectionMode.hasJoinedSeam()
                            ? Domain.preview(width, height, midline, imageSide)
                            : Domain.disjoined(width, height, midline);
                } catch (final IllegalArgumentException emptyDomain) {
                    if (!sideControls.isEmpty()) {
                        throw emptyDomain;
                    }
                    // A coarse Half placement may put the anatomical seam
                    // beyond the padded preview. The absent, uncontrolled raw
                    // side is exact identity and needs no interactive mesh.
                    continue;
                }
                meshes.put(side, MeshSide.fitLocallySupportedDomain(
                        side, imageSide, midline, sideControls, domain,
                        width, height, diagonal));
            }
            return new MeshState(width, height, orientation,
                    reviewSectionMode, midline,
                    List.of(midline.dorsal(), midline.ventral()), meshes,
                    controls);
        }

        private Point2D apply(final Point2D point) {
            if (!containsPoint(point)) {
                return point;
            }
            final MeshSide side = sourceMesh(point);
            return side == null ? point : side.apply(point);
        }

        private Point2D apply(
                final AtlasSide atlasSide,
                final Point2D point) {
            if (!containsPoint(point)) {
                return point;
            }
            final MeshSide side = meshes.get(atlasSide);
            if (side == null || !side.strictlyContains(point)) {
                return point;
            }
            return side.apply(point);
        }

        private Point2D inverse(final Point2D point) {
            if (!containsPoint(point)) {
                return point;
            }
            final MeshSide side = targetMesh(point);
            return side == null ? point : side.inverse(point);
        }

        private Point2D inverse(
                final AtlasSide atlasSide,
                final Point2D point) {
            if (!containsPoint(point)) {
                return point;
            }
            final MeshSide side = meshes.get(atlasSide);
            if (side == null || !side.strictlyContains(point)) {
                return point;
            }
            return side.inverse(point);
        }

        private Jacobian2D jacobian(final Point2D point) {
            if (!containsPoint(point) || onMidlineOrBoundary(point)) {
                return Jacobian2D.IDENTITY;
            }
            final MeshSide side = sourceMesh(point);
            return side == null ? Jacobian2D.IDENTITY : side.jacobian(point);
        }

        private MeshSide sourceMesh(final Point2D point) {
            for (final MeshSide mesh : meshes.values()) {
                if (mesh.onBoundary(point)) {
                    return null;
                }
            }
            for (final MeshSide mesh : meshes.values()) {
                if (mesh.strictlyContains(point)) {
                    return mesh;
                }
            }
            return null;
        }

        private MeshSide targetMesh(final Point2D point) {
            // Fixed outer/seam boundaries make each safe target field cover
            // the same exact side polygon as its source field.
            return sourceMesh(point);
        }

        private boolean onMidlineOrBoundary(final Point2D point) {
            if (reviewSectionMode.hasJoinedSeam()) {
                for (int index = 0; index + 1 < midlinePath.size(); index++) {
                    if (distancePointSegment(point, midlinePath.get(index),
                            midlinePath.get(index + 1)) <= MESH_EPSILON) {
                        return true;
                    }
                }
            }
            if (outline == null) {
                return false;
            }
            return outline.tissueBoundary().stream().anyMatch(boundary ->
                    distancePointSegment(point, boundary,
                            outline.tissueBoundary().get(
                                    (outline.tissueBoundary().indexOf(boundary)
                                            + 1)
                                    % outline.tissueBoundary().size()))
                            <= MESH_EPSILON);
        }

        private boolean hasControls(final AtlasSide side) {
            final MeshSide mesh = meshes.get(side);
            return mesh != null && !mesh.controls.isEmpty();
        }

        private List<ManualWarpControl> controls(final AtlasSide side) {
            final MeshSide mesh = meshes.get(side);
            return mesh == null ? List.of() : mesh.controls;
        }

        private List<ManualWarpControl> controls() {
            final List<ManualWarpControl> result = new ArrayList<>();
            for (final AtlasSide side : AtlasSide.values()) {
                result.addAll(controls(side));
            }
            return List.copyOf(result);
        }

        private Optional<SideDiagnostics> sideDiagnostics(
                final AtlasSide side) {
            final MeshSide mesh = meshes.get(side);
            if (mesh == null || mesh.controls.isEmpty()) {
                return Optional.empty();
            }
            return Optional.of(mesh.sideDiagnostics());
        }

        private int triangleCount() {
            return meshes.values().stream()
                    .mapToInt(mesh -> mesh.triangles.size()).sum();
        }

        private String contentSha256() {
            return contentSha256;
        }

        private MeshAudit audit(final double diagonal) {
            double minimumDeterminant = Double.POSITIVE_INFINITY;
            double minimumSingular = Double.POSITIVE_INFINITY;
            double maximumSingular = 0;
            double maximumAnisotropy = 0;
            double maximumDisplacement = 0;
            double maximumRoundTrip = 0;
            for (final MeshSide mesh : meshes.values()) {
                final MeshAudit sideAudit = mesh.audit(diagonal);
                minimumDeterminant = Math.min(minimumDeterminant,
                        sideAudit.minimumDeterminant());
                minimumSingular = Math.min(minimumSingular,
                        sideAudit.minimumSingularValue());
                maximumSingular = Math.max(maximumSingular,
                        sideAudit.maximumSingularValue());
                maximumAnisotropy = Math.max(maximumAnisotropy,
                        sideAudit.maximumAnisotropy());
                maximumDisplacement = Math.max(maximumDisplacement,
                        sideAudit.maximumDisplacement());
                maximumRoundTrip = Math.max(maximumRoundTrip,
                        sideAudit.maximumRoundTripError());
            }
            if (!allFinite(minimumDeterminant, minimumSingular,
                    maximumSingular, maximumAnisotropy, maximumDisplacement,
                    maximumRoundTrip)
                    || minimumDeterminant <= 0 || minimumSingular <= 0
                    || maximumRoundTrip > ROUND_TRIP_TOLERANCE) {
                throw new IllegalArgumentException(
                        "Hemisphere mesh Jacobian/singular-value/displacement safety gate failed");
            }
            return new MeshAudit(minimumDeterminant, minimumSingular,
                    maximumSingular, maximumAnisotropy, maximumDisplacement,
                    maximumRoundTrip, Map.of());
        }

        private List<Point2D> mapPath(
                final List<Point2D> path,
                final boolean closed) {
            final List<Point2D> result = new ArrayList<>();
            final int edgeCount = closed ? path.size() : path.size() - 1;
            for (int edge = 0; edge < edgeCount; edge++) {
                final Point2D start = path.get(edge);
                final Point2D end = path.get((edge + 1) % path.size());
                final List<Double> parameters = new ArrayList<>();
                parameters.add(0.0);
                parameters.add(1.0);
                for (final MeshSide mesh : meshes.values()) {
                    for (final Edge edgeValue : mesh.edges) {
                        addSegmentIntersection(parameters, start, end,
                                mesh.vertices.get(edgeValue.a),
                                mesh.vertices.get(edgeValue.b));
                    }
                }
                parameters.sort(Double::compareTo);
                final List<Double> unique = uniqueParameters(parameters);
                for (int index = 0; index < unique.size(); index++) {
                    if (edge > 0 && index == 0) {
                        continue;
                    }
                    final Point2D source = interpolate(start, end,
                            unique.get(index));
                    addDistinct(result, apply(source));
                }
            }
            if (closed && result.size() > 1
                    && distance(result.get(0), result.get(result.size() - 1))
                    <= MESH_EPSILON) {
                result.remove(result.size() - 1);
            }
            return List.copyOf(result);
        }

        private List<Point2D> mapPath(
                final AtlasSide atlasSide,
                final List<Point2D> path,
                final boolean closed) {
            final MeshSide mesh = meshes.get(Objects.requireNonNull(
                    atlasSide, "atlasSide"));
            if (mesh == null) {
                return List.copyOf(path);
            }
            final List<Point2D> result = new ArrayList<>();
            final int edgeCount = closed ? path.size() : path.size() - 1;
            for (int edge = 0; edge < edgeCount; edge++) {
                final Point2D start = path.get(edge);
                final Point2D end = path.get((edge + 1) % path.size());
                final List<Double> parameters = new ArrayList<>();
                parameters.add(0.0);
                parameters.add(1.0);
                for (final Edge edgeValue : mesh.edges) {
                    addSegmentIntersection(parameters, start, end,
                            mesh.vertices.get(edgeValue.a),
                            mesh.vertices.get(edgeValue.b));
                }
                parameters.sort(Double::compareTo);
                final List<Double> unique = uniqueParameters(parameters);
                for (int index = 0; index < unique.size(); index++) {
                    if (edge > 0 && index == 0) {
                        continue;
                    }
                    final Point2D source = interpolate(start, end,
                            unique.get(index));
                    addDistinct(result, apply(atlasSide, source));
                }
            }
            if (closed && result.size() > 1
                    && distance(result.get(0), result.get(result.size() - 1))
                    <= MESH_EPSILON) {
                result.remove(result.size() - 1);
            }
            return List.copyOf(result);
        }

        private String meshContentHash() {
            final MessageDigest digest = sha256();
            updateString(digest, ALGORITHM_REVISION);
            updateString(digest, outline == null ? "legacy-preview-domain"
                    : outline.contentSha256());
            updateString(digest, orientation.name());
            updateString(digest, reviewSectionMode.name());
            updateInt(digest, midlinePath.size());
            for (final Point2D point : midlinePath) {
                updatePoint(digest, point);
            }
            for (final AtlasSide side : AtlasSide.values()) {
                updateString(digest, side.name());
                final MeshSide mesh = meshes.get(side);
                if (mesh == null) {
                    updateString(digest, "identity-no-preview-domain");
                } else {
                    mesh.updateHash(digest);
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        }

        private boolean containsPoint(final Point2D point) {
            if (outline != null) {
                return outline.containsTissuePoint(point);
            }
            for (final MeshSide mesh : meshes.values()) {
                if (mesh.strictlyContains(point) || mesh.onBoundary(point)) {
                    return true;
                }
            }
            return false;
        }

        private static void addDistinct(
                final List<Point2D> points,
                final Point2D point) {
            if (points.isEmpty() || distance(points.get(points.size() - 1),
                    point) > MESH_EPSILON) {
                points.add(point);
            }
        }
    }

    private static final class MeshSide {
        private final AtlasSide atlasSide;
        private final ImageSide imageSide;
        private final MidlineSegment midline;
        private final List<Point2D> polygon;
        private final List<Segment> boundarySegments;
        private final List<Point2D> vertices;
        private final List<Triangle> triangles;
        private final List<Edge> edges;
        private final List<ManualWarpControl> controls;
        private final boolean[] fixed;
        private final double[] displacementX;
        private final double[] displacementY;
        private final Map<PointKey, Point2D> sourceControlTargets;
        private final Map<PointKey, Point2D> targetControlSources;
        private final TriangleSpatialIndex sourceTriangleIndex;
        private final TriangleSpatialIndex targetTriangleIndex;
        private final boolean locallySupported;
        private final double maximumRequestedDisplacement;
        private final double previewDiagonal;
        private final ManualWarpValidationPolicy validationPolicy;
        // Immutable mesh: reuse the completed audit when rendering warning text.
        private volatile MeshAudit verifiedAudit;

        /** Direct restoration path; it deliberately never constructs a solver. */
        private MeshSide(final SideSnapshot saved,
                final MidlineSegment midline, final double diagonal) {
            this(saved, midline, diagonal, null);
        }

        private MeshSide(
                final SideSnapshot saved,
                final MidlineSegment midline,
                final double diagonal,
                final ManualWarpConstraints constraints) {
            this(saved, midline, diagonal, constraints, ManualWarpValidationPolicy.LEGACY_BOUNDED);
        }

        private MeshSide(final SideSnapshot saved, final MidlineSegment midline, final double diagonal,
                final ManualWarpConstraints constraints, final ManualWarpValidationPolicy validationPolicy) {
            this.validationPolicy = Objects.requireNonNull(validationPolicy);
            this.atlasSide = saved.atlasSide();
            this.imageSide = saved.imageSide();
            this.midline = midline;
            this.polygon = saved.polygon();
            final List<Segment> segments = new ArrayList<>();
            for (int index = 0; index < polygon.size(); index++) {
                segments.add(new Segment(polygon.get(index), polygon.get((index + 1) % polygon.size())));
            }
            this.boundarySegments = List.copyOf(segments);
            this.vertices = saved.vertices().stream().map(VertexSnapshot::source).toList();
            this.triangles = saved.triangles().stream()
                    .map(value -> new Triangle(value.a(), value.b(), value.c())).toList();
            this.edges = uniqueEdges(triangles);
            this.controls = saved.controls();
            this.locallySupported = saved.locallySupported();
            this.fixed = new boolean[vertices.size()];
            this.displacementX = new double[vertices.size()];
            this.displacementY = new double[vertices.size()];
            for (int index = 0; index < vertices.size(); index++) {
                final VertexSnapshot vertex = saved.vertices().get(index);
                fixed[index] = vertex.fixed();
                displacementX[index] = vertex.displacementX();
                displacementY[index] = vertex.displacementY();
            }
            final Map<PointKey, Point2D> targetsBySource = new HashMap<>();
            final Map<PointKey, Point2D> sourcesByTarget = new HashMap<>();
            final Set<Integer> controlVertices = new HashSet<>();
            double requested = 0;
            for (final ManualWarpControl control : controls) {
                if (!strictlyInside(polygon, control.sourcePoint())
                        || !strictlyInside(polygon, control.targetPoint())) {
                    throw new IllegalArgumentException("Saved controls must remain inside their side domain");
                }
                final int vertex = findExactVertex(vertices, control.sourcePoint());
                if (vertex < 0
                        || (constraints == null && !fixed[vertex])
                        || !controlVertices.add(vertex)
                        || distance(displaced(vertices.get(vertex), vertex), control.targetPoint())
                                > MESH_CONTAINMENT_EPSILON
                        || targetsBySource.put(
                                        PointKey.of(control.sourcePoint()), control.targetPoint())
                                != null
                        || sourcesByTarget.put(
                                        PointKey.of(control.targetPoint()), control.sourcePoint())
                                != null) {
                    throw new IllegalArgumentException("Saved controls do not match their solved mesh vertices");
                }
                requested = Math.max(requested, distance(control.sourcePoint(), control.targetPoint()));
            }
            this.maximumRequestedDisplacement = requested;
            this.previewDiagonal = diagonal;
            this.sourceControlTargets = Map.copyOf(targetsBySource);
            this.targetControlSources = Map.copyOf(sourcesByTarget);
            final Set<Integer> constrainedVertices = new HashSet<>();
            if (constraints == null) constrainedVertices.addAll(controlVertices);
            else {
                for (var c : controls)
                    if (constraints.anchoredControlIds().contains(c.id()))
                        constrainedVertices.add(findExactVertex(vertices, c.sourcePoint()));
                for (var a : constraints.boundaryAnchors())
                    if (a.side() == atlasSide)
                        constrainedVertices.add(findExactVertex(vertices, a.source()));
            }
            for (int index = 0; index < vertices.size(); index++) {
                final boolean boundary = onBoundary(vertices.get(index));
                final boolean constrained = constrainedVertices.contains(index);
                if (fixed[index] != (boundary || constrained)
                        || (boundary && (displacementX[index] != 0 || displacementY[index] != 0))) {
                    throw new IllegalArgumentException("Saved fixed vertices must preserve the boundary and control constraints");
                }
            }
            if (constraints != null) {
                for (var anchor : constraints.boundaryAnchors()) {
                    if (anchor.side() != atlasSide) continue;
                    int index = findExactVertex(vertices, anchor.source());
                    if (index < 0 || !fixed[index]
                            || distance(displaced(vertices.get(index), index), anchor.target())
                                    > 1e-6)
                        throw new IllegalArgumentException(
                                "Saved boundary constraint does not match the mesh");
                }
            }
            auditSourceTopology(controlVertices);
            this.sourceTriangleIndex = TriangleSpatialIndex.source(vertices, triangles);
            this.targetTriangleIndex = TriangleSpatialIndex.target(vertices, triangles, displacementX, displacementY);
        }

        private SideSnapshot snapshot() {
            final List<VertexSnapshot> savedVertices = new ArrayList<>(vertices.size());
            for (int index = 0; index < vertices.size(); index++) {
                savedVertices.add(new VertexSnapshot(vertices.get(index),
                        displacementX[index], displacementY[index], fixed[index]));
            }
            return new SideSnapshot(atlasSide, imageSide, polygon, savedVertices,
                    triangles.stream().map(value -> new TriangleIndices(value.a(), value.b(), value.c())).toList(),
                    controls, locallySupported);
        }

        /** Imported topology has not passed through the normal triangulator. */
        private void auditSourceTopology(final Set<Integer> controlVertices) {
            final double area = polygonArea(polygon);
            if (!Double.isFinite(area) || area <= MESH_MIN_TRIANGLE_AREA) {
                throw new IllegalArgumentException("Saved side polygon must have finite positive area");
            }
            for (int first = 0; first < boundarySegments.size(); first++) {
                final Segment a = boundarySegments.get(first);
                if (distance(a.a(), a.b()) <= MESH_MIN_TRIANGLE_AREA) {
                    throw new IllegalArgumentException("Saved side polygon contains a zero-length edge");
                }
                for (int second = first + 1; second < boundarySegments.size(); second++) {
                    if (second == first + 1 || (first == 0 && second == boundarySegments.size() - 1)) {
                        continue;
                    }
                    final Segment b = boundarySegments.get(second);
                    if (properSegmentIntersection(a.a(), a.b(), b.a(), b.b())
                            || distancePointSegment(a.a(), b.a(), b.b()) <= MESH_EPSILON
                            || distancePointSegment(a.b(), b.a(), b.b()) <= MESH_EPSILON
                            || distancePointSegment(b.a(), a.a(), a.b()) <= MESH_EPSILON
                            || distancePointSegment(b.b(), a.a(), a.b()) <= MESH_EPSILON) {
                        throw new IllegalArgumentException("Saved side polygon must be simple and unpinched");
                    }
                }
            }
            final Set<Point2D> uniqueVertices = new HashSet<>();
            for (final Point2D point : vertices) {
                if (!uniqueVertices.add(point) || !containsInclusive(polygon, point)) {
                    throw new IllegalArgumentException("Saved source mesh vertices must be distinct and inside the side domain");
                }
            }
            final Set<TriangleIndices> uniqueFaces = new HashSet<>();
            final Map<Long, Integer> edgeCounts = new HashMap<>();
            final Map<Long, Integer> edgeDirections = new HashMap<>();
            final boolean[] used = new boolean[vertices.size()];
            final List<TargetTriangle> sourceTriangles = new ArrayList<>(triangles.size());
            double meshArea = 0;
            for (final Triangle triangle : triangles) {
                final int[] ordered = {triangle.a(), triangle.b(), triangle.c()};
                Arrays.sort(ordered);
                if (!uniqueFaces.add(new TriangleIndices(ordered[0], ordered[1], ordered[2]))) {
                    throw new IllegalArgumentException("Saved source mesh has duplicate triangles");
                }
                final Point2D a = vertices.get(triangle.a());
                final Point2D b = vertices.get(triangle.b());
                final Point2D c = vertices.get(triangle.c());
                final double doubleArea = cross(a, b, c);
                if (!Double.isFinite(doubleArea) || doubleArea <= MESH_MIN_TRIANGLE_AREA
                        || !triangleContained(a, b, c)) {
                    throw new IllegalArgumentException("Saved source triangles must have positive area and remain inside the side domain");
                }
                meshArea += 0.5 * doubleArea;
                sourceTriangles.add(new TargetTriangle(triangle, a, b, c));
                for (final int vertex : ordered) {
                    used[vertex] = true;
                }
                for (final Edge edge : List.of(new Edge(triangle.a(), triangle.b()),
                        new Edge(triangle.b(), triangle.c()), new Edge(triangle.c(), triangle.a()))) {
                    final long key = edgeKey(edge.a(), edge.b());
                    if (edgeCounts.merge(key, 1, Integer::sum) > 2) {
                        throw new IllegalArgumentException("Saved source mesh has a non-manifold edge");
                    }
                    edgeDirections.merge(key, edge.a() < edge.b() ? 1 : -1, Integer::sum);
                }
            }
            if (Math.abs(meshArea - area) > Math.max(1e-6, area * 1e-8)) {
                throw new IllegalArgumentException("Saved source mesh does not cover its side polygon");
            }
            for (final Edge edge : edges) {
                final long key = edgeKey(edge.a(), edge.b());
                if (edgeCounts.get(key) == 2) {
                    if (edgeDirections.get(key) != 0) {
                        throw new IllegalArgumentException("Saved adjacent source triangles have inconsistent winding");
                    }
                } else if (!onBoundary(vertices.get(edge.a())) || !onBoundary(vertices.get(edge.b()))
                        || !onBoundary(interpolate(vertices.get(edge.a()), vertices.get(edge.b()), 0.5))) {
                    throw new IllegalArgumentException("Saved source mesh has an internal gap");
                }
            }
            for (final int control : controlVertices) {
                if (!used[control]) {
                    throw new IllegalArgumentException("Saved control is disconnected from the source mesh");
                }
            }
            // Conservative sweep bounds prune disjoint pairs; the same exact
            // overlap and containment predicates still audit every possible pair.
            sourceTriangles.sort(java.util.Comparator.comparingDouble(TargetTriangle::minimumX));
            for (int first = 0; first < sourceTriangles.size(); first++) {
                final TargetTriangle a = sourceTriangles.get(first);
                for (int second = first + 1; second < sourceTriangles.size(); second++) {
                    final TargetTriangle b = sourceTriangles.get(second);
                    if (b.minimumX() > a.maximumX() + MESH_CONTAINMENT_EPSILON) break;
                    if (b.minimumY() > a.maximumY() + MESH_CONTAINMENT_EPSILON
                            || a.minimumY() > b.maximumY() + MESH_CONTAINMENT_EPSILON) continue;
                    if (!shareEdge(a.source(), b.source()) && (positiveAreaOverlap(a, b)
                            || strictlyInsideTriangle(b.a(), b.b(), b.c(), triangleCentroid(a))
                            || strictlyInsideTriangle(a.a(), a.b(), a.c(), triangleCentroid(b)))) {
                        throw new IllegalArgumentException("Saved source mesh triangles overlap");
                    }
                }
            }
        }

        private static Point2D triangleCentroid(final TargetTriangle triangle) {
            return new Point2D((triangle.a().x() + triangle.b().x() + triangle.c().x()) / 3.0,
                    (triangle.a().y() + triangle.b().y() + triangle.c().y()) / 3.0);
        }

        private MeshSide(
                final AtlasSide atlasSide,
                final ImageSide imageSide,
                final MidlineSegment midline,
                final List<Point2D> polygon,
                final List<Segment> boundarySegments,
                final MeshTopology topology,
                final List<ManualWarpControl> controls,
                final double diagonal,
                final boolean locallySupported) {
            this(atlasSide, imageSide, midline, polygon, boundarySegments,
                    topology, controls, diagonal, locallySupported, null);
        }

        private MeshSide(
                final AtlasSide atlasSide,
                final ImageSide imageSide,
                final MidlineSegment midline,
                final List<Point2D> polygon,
                final List<Segment> boundarySegments,
                final MeshTopology topology,
                final List<ManualWarpControl> controls,
                final double diagonal,
                final boolean locallySupported,
                final MeshSide boundaryBaseline) {
            this.validationPolicy = ManualWarpValidationPolicy.LEGACY_BOUNDED;
            this.atlasSide = atlasSide;
            this.imageSide = imageSide;
            this.midline = midline;
            this.polygon = List.copyOf(polygon);
            this.boundarySegments = List.copyOf(boundarySegments);
            this.vertices = topology.vertices();
            this.triangles = topology.triangles();
            this.edges = topology.edges();
            this.controls = List.copyOf(controls);
            this.locallySupported = locallySupported;
            this.fixed = topology.fixed().clone();
            final Map<Integer, ManualWarpControl> controlsByVertex =
                    new HashMap<>();
            final Map<PointKey, Point2D> targetsBySource = new HashMap<>();
            final Map<PointKey, Point2D> sourcesByTarget = new HashMap<>();
            double maxRequested = 0;
            Point2D maxRequestedLocation = null;
            for (final ManualWarpControl control : controls) {
                targetsBySource.put(PointKey.of(control.sourcePoint()),
                        control.targetPoint());
                sourcesByTarget.put(PointKey.of(control.targetPoint()),
                        control.sourcePoint());
                final int vertex = findExactVertex(vertices,
                        control.sourcePoint());
                if (vertex >= 0) {
                    if (boundarySegments.stream().anyMatch(segment ->
                            distancePointSegment(control.sourcePoint(),
                                    segment.a(), segment.b())
                            <= MESH_EPSILON)) {
                        throw new IllegalArgumentException(
                                "Manual warp controls must be strictly interior and off the fixed boundary/seam");
                    }
                    if (controlsByVertex.put(vertex, control) != null) {
                        throw new IllegalArgumentException(
                                "Manual warp control sources must be unique");
                    }
                    if (!fixed[vertex]) {
                        throw new IllegalArgumentException(
                                "Cached manual-mesh topology omitted a control constraint");
                    }
                }
                final double requested = distance(control.sourcePoint(),
                        control.targetPoint());
                if (requested > maxRequested) {
                    maxRequested = requested;
                    maxRequestedLocation = control.targetPoint();
                }
            }
            if (maxRequested > MAXIMUM_SAMPLED_DISPLACEMENT_FRACTION * diagonal) {
                throw new ManualWarpException(
                        ManualWarpFailureKind.EXCESSIVE_DISPLACEMENT,
                        "That move is too far from the starting dot. Move it a shorter distance or add a nearby point.",
                        "maximumRequestedDisplacement=" + maxRequested
                                + "; previewDiagonal=" + diagonal,
                        ManualWarpSafetyReport.measured(
                                ManualWarpSafetyGate.DISPLACEMENT,
                                maxRequested,
                                MAXIMUM_SAMPLED_DISPLACEMENT_FRACTION
                                        * diagonal,
                                atlasSide, maxRequestedLocation,
                                "maximum requested control displacement"));
            }
            this.maximumRequestedDisplacement = maxRequested;
            this.previewDiagonal = diagonal;
            final double[] prescribedX = new double[vertices.size()];
            final double[] prescribedY = new double[vertices.size()];
            for (final Map.Entry<Integer, ManualWarpControl> entry
                    : controlsByVertex.entrySet()) {
                final int index = entry.getKey();
                prescribedX[index] = entry.getValue().targetPoint().x()
                        - entry.getValue().sourcePoint().x();
                prescribedY[index] = entry.getValue().targetPoint().y()
                        - entry.getValue().sourcePoint().y();
            }
            final double[][] solved = locallySupported
                    ? solveLocallySupported(vertices, fixed, controls,
                            boundarySegments, diagonal, boundaryBaseline)
                    : solveHarmonic(topology.harmonicSystem(),
                            prescribedX, prescribedY);
            this.displacementX = solved[0];
            this.displacementY = solved[1];
            this.sourceControlTargets = Map.copyOf(targetsBySource);
            this.targetControlSources = Map.copyOf(sourcesByTarget);
            this.sourceTriangleIndex = TriangleSpatialIndex.source(
                    vertices, triangles);
            this.targetTriangleIndex = TriangleSpatialIndex.target(
                    vertices, triangles, displacementX, displacementY);
        }

        private static MeshSide fit(
                final AtlasSide atlasSide,
                final ImageSide imageSide,
                final List<ManualWarpControl> controls,
                final List<Point2D> tissueSideBoundary,
                final MidlineSegment midline,
                final int width,
                final int height,
                final double diagonal,
                final String outlineContentSha256) {
            final Domain domain = Domain.exact(tissueSideBoundary, midline);
            return fitDomain(atlasSide, imageSide, midline, controls, domain,
                    width, height, diagonal,
                    topologyKey(outlineContentSha256, atlasSide, imageSide,
                            controls));
        }

        private static MeshSide fitDomain(
                final AtlasSide atlasSide,
                final ImageSide imageSide,
                final MidlineSegment midline,
                final List<ManualWarpControl> controls,
                final Domain domain,
                final int width,
                final int height,
                final double diagonal) {
            for (final ManualWarpControl control : controls) {
                validateControl(control, atlasSide, imageSide, domain,
                        width, height, diagonal);
            }
            return fitDomain(atlasSide, imageSide, midline, controls, domain,
                    width, height, diagonal, null);
        }

        private static MeshSide fitDomain(
                final AtlasSide atlasSide,
                final ImageSide imageSide,
                final MidlineSegment midline,
                final List<ManualWarpControl> controls,
                final Domain domain,
                final int width,
                final int height,
                final double diagonal,
                final String topologyKey) {
            for (final ManualWarpControl control : controls) {
                validateControl(control, atlasSide, imageSide, domain,
                        width, height, diagonal);
            }
            final Supplier<MeshTopology> builder = () ->
                    buildTopology(domain, controls, diagonal);
            final MeshTopology topology = topologyKey == null
                    ? builder.get() : cachedTopology(topologyKey, builder);
            return new MeshSide(atlasSide, imageSide, midline, domain.polygon,
                    domain.segments, topology, controls,
                    diagonal, false);
        }

        private static MeshSide fitLocallySupportedDomain(
                final AtlasSide atlasSide,
                final ImageSide imageSide,
                final MidlineSegment midline,
                final List<ManualWarpControl> controls,
                final Domain domain,
                final int width,
                final int height,
                final double diagonal) {
            for (final ManualWarpControl control : controls) {
                validateControl(control, atlasSide, imageSide, domain,
                        width, height, diagonal);
            }
            final List<ManualWarpControl> boundaryControls = controls.stream()
                    .filter(control -> control.origin()
                            == ManualWarpControlOrigin.ATLAS_TISSUE_BOUNDARY_PAIR)
                    .toList();
            if (!boundaryControls.isEmpty()
                    && boundaryControls.size() != controls.size()) {
                // Reconstruct exactly the installed boundary-only field. Splitting
                // its triangles retains every affine patch; re-Delaunay would
                // change the map even when every new control is unmoved.
                final MeshTopology baselineTopology = buildTopology(
                        domain, boundaryControls, diagonal);
                final MeshSide baseline = new MeshSide(atlasSide, imageSide,
                        midline, domain.polygon, domain.segments,
                        baselineTopology, boundaryControls, diagonal, true);
                final MeshTopology topology = refineTopology(
                        baselineTopology, controls);
                return new MeshSide(atlasSide, imageSide, midline,
                        domain.polygon, domain.segments, topology, controls,
                        diagonal, true, baseline);
            }
            final MeshTopology topology = buildTopology(
                    domain, controls, diagonal);
            return new MeshSide(atlasSide, imageSide, midline, domain.polygon,
                    domain.segments, topology, controls, diagonal, true);
        }

        /**
         * Compact positive-weight interpolation on the hidden lattice. A
         * control is exact at its own vertex, while vertices outside its
         * finite support radius receive zero displacement from it. This is
         * deliberately local: moving one dot cannot pull the whole side.
         */
        private static double[][] solveLocallySupported(
                final List<Point2D> vertices,
                final boolean[] fixed,
                final List<ManualWarpControl> controls,
                final List<Segment> boundarySegments,
                final double diagonal,
                final MeshSide boundaryBaseline) {
            final List<ManualWarpControl> boundaryControls = controls.stream()
                    .filter(control -> control.origin()
                            == ManualWarpControlOrigin
                                    .ATLAS_TISSUE_BOUNDARY_PAIR)
                    .toList();
            final List<ManualWarpControl> refinementControls = controls.stream()
                    .filter(control -> control.origin()
                            != ManualWarpControlOrigin
                                    .ATLAS_TISSUE_BOUNDARY_PAIR)
                    .toList();
            if (boundaryControls.isEmpty()
                    || refinementControls.isEmpty()) {
                return solveControlLayer(vertices, fixed, controls,
                        boundarySegments, diagonal);
            }

            final boolean[] domainFixed = new boolean[vertices.size()];
            final double[][] boundary = new double[2][vertices.size()];
            Objects.requireNonNull(boundaryBaseline,
                    "Mixed controls require the preserved boundary mesh");
            for (int index = 0; index < vertices.size(); index++) {
                final Point2D point = vertices.get(index);
                domainFixed[index] = boundarySegments.stream().anyMatch(
                        segment -> distancePointSegment(point,
                                segment.a(), segment.b()) <= MESH_EPSILON);
                final Point2D mapped = boundaryBaseline.apply(point);
                boundary[0][index] = mapped.x() - point.x();
                boundary[1][index] = mapped.y() - point.y();
            }

            final List<ManualWarpControl> residualControls =
                    new ArrayList<>(refinementControls.size());
            for (final ManualWarpControl control : refinementControls) {
                final int vertex = findExactVertex(
                        vertices, control.sourcePoint());
                if (vertex < 0) {
                    throw new IllegalArgumentException(
                            "Manual refinement control is not a mesh vertex");
                }
                final double requestedX = control.targetPoint().x()
                        - control.sourcePoint().x();
                final double requestedY = control.targetPoint().y()
                        - control.sourcePoint().y();
                residualControls.add(new ManualWarpControl(
                        control.id(), control.atlasSide(), control.origin(),
                        control.groupId(), control.structureAcronym(),
                        control.sourcePoint(), new Point2D(
                                control.sourcePoint().x() + requestedX
                                        - boundary[0][vertex],
                                control.sourcePoint().y() + requestedY
                                        - boundary[1][vertex])));
            }
            final boolean[] residualFixed = domainFixed.clone();
            markControlVerticesFixed(vertices, residualFixed,
                    boundaryControls);
            final double[][] residual = solveControlLayer(
                    vertices, residualFixed, residualControls,
                    boundarySegments, diagonal);
            for (int index = 0; index < vertices.size(); index++) {
                boundary[0][index] += residual[0][index];
                boundary[1][index] += residual[1][index];
            }
            return boundary;
        }

        private static void markControlVerticesFixed(
                final List<Point2D> vertices,
                final boolean[] fixed,
                final List<ManualWarpControl> controls) {
            for (final ManualWarpControl control : controls) {
                final int vertex = findExactVertex(
                        vertices, control.sourcePoint());
                if (vertex < 0) {
                    throw new IllegalArgumentException(
                            "Manual warp control is not a mesh vertex");
                }
                fixed[vertex] = true;
            }
        }

        private static double[][] solveControlLayer(
                final List<Point2D> vertices,
                final boolean[] fixed,
                final List<ManualWarpControl> controls,
                final List<Segment> boundarySegments,
                final double diagonal) {
            final double[] dx = new double[vertices.size()];
            final double[] dy = new double[vertices.size()];
            if (controls.isEmpty()) {
                return new double[][]{dx, dy};
            }
            final double radius = localSupportRadius(controls, diagonal);
            for (int vertex = 0; vertex < vertices.size(); vertex++) {
                final Point2D point = vertices.get(vertex);
                ManualWarpControl exact = null;
                for (final ManualWarpControl control : controls) {
                    if (distance(point, control.sourcePoint())
                            <= MESH_EPSILON) {
                        exact = control;
                        break;
                    }
                }
                if (exact != null) {
                    dx[vertex] = exact.targetPoint().x()
                            - exact.sourcePoint().x();
                    dy[vertex] = exact.targetPoint().y()
                            - exact.sourcePoint().y();
                    continue;
                }
                if (fixed[vertex]) {
                    continue;
                }
                double weightSum = 0;
                double weightedX = 0;
                double weightedY = 0;
                for (final ManualWarpControl control : controls) {
                    final double distance = distance(
                            point, control.sourcePoint());
                    final double normalized = distance / radius;
                    final double compact = wendlandC2(normalized);
                    final double weight = compact == 0 ? 0
                            : compact / Math.max(1e-6,
                                    normalized * normalized);
                    if (weight == 0) {
                        continue;
                    }
                    weightSum += weight;
                    weightedX += weight * (control.targetPoint().x()
                            - control.sourcePoint().x());
                    weightedY += weight * (control.targetPoint().y()
                            - control.sourcePoint().y());
                }
                if (weightSum > 0) {
                    // The unit identity weight makes influence taper to zero
                    // at the compact-support edge instead of creating a hard
                    // plateau when only one control is nearby.
                    final double scale = 1.0 + weightSum;
                    final double boundaryRamp = Math.max(4.0,
                            Math.min(radius * 0.35, diagonal * 0.04));
                    final double normalizedBoundaryDistance = Math.min(1.0,
                            nearestBoundaryDistance(point, boundarySegments)
                                    / boundaryRamp);
                    final double boundaryFade = normalizedBoundaryDistance
                            * normalizedBoundaryDistance
                            * (3.0 - 2.0
                                    * normalizedBoundaryDistance);
                    dx[vertex] = boundaryFade * weightedX / scale;
                    dy[vertex] = boundaryFade * weightedY / scale;
                }
            }
            return new double[][]{dx, dy};
        }

        private static double localSupportRadius(
                final List<ManualWarpControl> controls,
                final double diagonal) {
            final List<Double> nearest = new ArrayList<>();
            for (int first = 0; first < controls.size(); first++) {
                double best = Double.POSITIVE_INFINITY;
                for (int second = 0; second < controls.size(); second++) {
                    if (first == second) {
                        continue;
                    }
                    best = Math.min(best, distance(
                            controls.get(first).sourcePoint(),
                            controls.get(second).sourcePoint()));
                }
                if (Double.isFinite(best)) {
                    nearest.add(best);
                }
            }
            nearest.sort(Double::compareTo);
            final double spacing = nearest.isEmpty()
                    ? diagonal * MINIMUM_LOCAL_SUPPORT_FRACTION
                    : nearest.get(nearest.size() / 2);
            return Math.max(diagonal * MINIMUM_LOCAL_SUPPORT_FRACTION,
                    Math.min(diagonal * MAXIMUM_LOCAL_SUPPORT_FRACTION,
                            spacing * 1.75));
        }

        private static double wendlandC2(final double normalizedDistance) {
            if (!(normalizedDistance < 1.0)) {
                return 0;
            }
            final double remaining = 1.0 - Math.max(0,
                    normalizedDistance);
            return remaining * remaining * remaining * remaining
                    * (4.0 * normalizedDistance + 1.0);
        }

        private static MeshTopology buildTopology(
                final Domain domain,
                final List<ManualWarpControl> controls,
                final double diagonal) {
            return buildTopology(domain, controls, diagonal, 0, 0);
        }

        private static MeshTopology buildTopology(
                final Domain domain, final List<ManualWarpControl> controls,
                final double diagonal, final int width, final int height) {
            final VertexStore store = new VertexStore();
            final List<Integer> boundaryIndices = new ArrayList<>();
            for (final Point2D point : domain.polygon) {
                boundaryIndices.add(store.add(point));
            }
            for (final ManualWarpControl control : controls) {
                store.add(control.sourcePoint());
            }
            addInteriorGridPoints(store, domain.polygon, domain.segments,
                    diagonal);
            if (width > 0 && height > 0) {
                final double padding = Domain.previewPadding(width, height);
                final boolean expanded = domain.polygon.stream().anyMatch(p ->
                        p.x() < -padding - MESH_EPSILON
                        || p.x() > width - 1.0 + padding + MESH_EPSILON
                        || p.y() < -padding - MESH_EPSILON
                        || p.y() > height - 1.0 + padding + MESH_EPSILON);
                if (expanded) {
                    // An outlying affine placement must not coarsen the visible
                    // image lattice. This adds at most a preview-sized grid;
                    // the larger cage keeps its bounded coarse support grid.
                    addGridInBounds(store, domain.polygon, domain.segments,
                            0, width - 1.0, 0, height - 1.0,
                            Math.max(2.0, Math.sqrt((double) width * height / 700)));
                }
            }
            final List<Integer> triangulationBoundary =
                    simplifyCollinearBoundary(boundaryIndices, store.points);
            final List<Triangle> triangles = triangulateReduced(
                    triangulationBoundary, store.points, domain.polygon,
                    domain.segments, controls);
            final List<Point2D> vertices = List.copyOf(store.points);
            final List<Edge> edges = uniqueEdges(triangles);
            final boolean[] fixed = new boolean[vertices.size()];
            for (int index = 0; index < vertices.size(); index++) {
                final Point2D point = vertices.get(index);
                fixed[index] = domain.segments.stream().anyMatch(segment ->
                        distancePointSegment(point, segment.a(), segment.b())
                        <= MESH_EPSILON);
            }
            for (final ManualWarpControl control : controls) {
                final int vertex = findExactVertex(vertices,
                        control.sourcePoint());
                if (vertex < 0 || fixed[vertex]) {
                    throw new IllegalArgumentException(
                            "Manual warp control is not a free interior topology vertex");
                }
                fixed[vertex] = true;
            }
            return new MeshTopology(vertices, triangles, edges, fixed,
                    HarmonicSystem.create(vertices, edges, fixed));
        }

        /** Subdivide only: old mesh edges remain edges or collinear edge chains. */
        private static MeshTopology refineTopology(
                final MeshTopology baseline,
                final List<ManualWarpControl> controls) {
            final List<Point2D> vertices = new ArrayList<>(baseline.vertices());
            final List<Triangle> triangles = new ArrayList<>(baseline.triangles());
            for (final ManualWarpControl control : controls) {
                if (findExactVertex(vertices, control.sourcePoint()) >= 0) {
                    continue;
                }
                final int inserted = vertices.size();
                vertices.add(control.sourcePoint());
                insertInteriorVertex(triangles, vertices, inserted);
            }
            final boolean[] fixed = Arrays.copyOf(baseline.fixed(), vertices.size());
            markControlVerticesFixed(vertices, fixed, controls);
            final List<Edge> edges = uniqueEdges(triangles);
            return new MeshTopology(vertices, triangles, edges, fixed,
                    HarmonicSystem.create(vertices, edges, fixed));
        }

        private static List<Integer> simplifyCollinearBoundary(
                final List<Integer> boundaryIndices,
                final List<Point2D> points) {
            final List<Integer> result = new ArrayList<>(boundaryIndices);
            boolean changed;
            do {
                changed = false;
                for (int index = 0; index < result.size(); index++) {
                    final int previous = result.get(
                            (index - 1 + result.size()) % result.size());
                    final int current = result.get(index);
                    final int next = result.get((index + 1) % result.size());
                    if (Math.abs(cross(points.get(previous),
                            points.get(current), points.get(next)))
                            <= MESH_MIN_TRIANGLE_AREA
                            && distancePointSegment(points.get(current),
                                    points.get(previous), points.get(next))
                            <= MESH_CONTAINMENT_EPSILON) {
                        result.remove(index);
                        changed = true;
                        break;
                    }
                }
            } while (changed && result.size() > 3);
            if (result.size() < 3) {
                throw new IllegalArgumentException(
                        "Reviewed side boundary is collinear");
            }
            return List.copyOf(result);
        }

        private static String topologyKey(
                final String outlineContentSha256,
                final AtlasSide atlasSide,
                final ImageSide imageSide,
                final List<ManualWarpControl> controls) {
            final MessageDigest digest = sha256();
            updateString(digest, ALGORITHM_REVISION);
            updateString(digest, outlineContentSha256);
            updateString(digest, atlasSide.name());
            updateString(digest, imageSide.name());
            updateInt(digest, controls.size());
            for (final ManualWarpControl control : controls) {
                updatePoint(digest, control.sourcePoint());
            }
            return HexFormat.of().formatHex(digest.digest());
        }

        private static void validateControl(
                final ManualWarpControl control,
                final AtlasSide atlasSide,
                final ImageSide imageSide,
                final Domain domain,
                final int width,
                final int height,
                final double diagonal) {
            validateControl(control, atlasSide, imageSide, domain, width, height, diagonal,
                    ManualWarpValidationPolicy.LEGACY_BOUNDED);
        }

        private static void validateControl(final ManualWarpControl control, final AtlasSide atlasSide,
                final ImageSide imageSide, final Domain domain, final int width, final int height,
                final double diagonal, final ManualWarpValidationPolicy policy) {
            if (control.atlasSide() != atlasSide) {
                throw new IllegalArgumentException(
                        "Control side does not match the fitted mesh side");
            }
            if (!strictlyInside(domain.polygon, control.sourcePoint())
                    || !strictlyInside(domain.polygon,
                    control.targetPoint())) {
                throw new ManualWarpException(
                        ManualWarpFailureKind.OUTSIDE_WORKSPACE,
                        "That point left the editable image area or crossed the joined midline. Move it back inside, or choose Disjoined for separated tissue halves.",
                        "source=" + control.sourcePoint() + "; target="
                                + control.targetPoint() + "; side="
                                + atlasSide,
                        ManualWarpSafetyReport.unmeasured(
                                ManualWarpSafetyGate.WORKSPACE,
                                atlasSide, control.targetPoint(),
                                "control target is outside the editable side domain"));
            }
            final double displacement = distance(control.sourcePoint(),
                    control.targetPoint());
            if (policy.bounded() && displacement > MAXIMUM_SAMPLED_DISPLACEMENT_FRACTION * diagonal) {
                throw new ManualWarpException(
                        ManualWarpFailureKind.EXCESSIVE_DISPLACEMENT,
                        "That move is too far from the starting dot. Move it a shorter distance or add a nearby point.",
                        "displacement=" + displacement
                                + "; previewDiagonal=" + diagonal,
                        ManualWarpSafetyReport.measured(
                                ManualWarpSafetyGate.DISPLACEMENT,
                                displacement,
                                MAXIMUM_SAMPLED_DISPLACEMENT_FRACTION
                                        * diagonal,
                                atlasSide, control.targetPoint(),
                                "control displacement"));
            }
        }

        private Point2D apply(final Point2D point) {
            final Point2D exact = sourceControlTargets.get(
                    PointKey.of(point));
            if (exact != null) {
                return exact;
            }
            if (onBoundary(point)) {
                return point;
            }
            final Triangle triangle = locateSource(point);
            return triangle == null ? point : mapBarycentric(point, triangle);
        }

        private Point2D inverse(final Point2D point) {
            final Point2D exact = targetControlSources.get(
                    PointKey.of(point));
            if (exact != null) {
                return exact;
            }
            if (onBoundary(point)) {
                return point;
            }
            final Triangle triangle = locateTarget(point);
            if (triangle == null) {
                return point;
            }
            return inverseBarycentric(point, triangle);
        }

        private Jacobian2D jacobian(final Point2D point) {
            final Triangle triangle = locateSource(point);
            return triangle == null || onBoundary(point)
                    ? Jacobian2D.IDENTITY : jacobian(triangle);
        }

        private Jacobian2D jacobian(final Triangle triangle) {
            final Point2D p0 = vertices.get(triangle.a());
            final Point2D p1 = vertices.get(triangle.b());
            final Point2D p2 = vertices.get(triangle.c());
            final Point2D q0 = displaced(p0, triangle.a());
            final Point2D q1 = displaced(p1, triangle.b());
            final Point2D q2 = displaced(p2, triangle.c());
            final double bx0 = p1.x() - p0.x();
            final double by0 = p1.y() - p0.y();
            final double bx1 = p2.x() - p0.x();
            final double by1 = p2.y() - p0.y();
            final double determinant = bx0 * by1 - bx1 * by0;
            if (Math.abs(determinant) <= MESH_MIN_TRIANGLE_AREA) {
                throw new IllegalArgumentException(
                        "Mesh source triangle is degenerate: " + triangle
                                + " [" + p0 + ", " + p1 + ", " + p2
                                + "], doubleArea=" + determinant);
            }
            final double ax0 = q1.x() - q0.x();
            final double ay0 = q1.y() - q0.y();
            final double ax1 = q2.x() - q0.x();
            final double ay1 = q2.y() - q0.y();
            return new Jacobian2D(
                    (ax0 * by1 - ax1 * by0) / determinant,
                    (-ax0 * bx1 + ax1 * bx0) / determinant,
                    (ay0 * by1 - ay1 * by0) / determinant,
                    (-ay0 * bx1 + ay1 * bx0) / determinant);
        }

        private SideDiagnostics sideDiagnostics() {
            final MeshAudit audit = audit(previewDiagonal);
            return new SideDiagnostics(atlasSide, imageSide,
                    controls.size(), Math.max(1.0,
                    Math.sqrt(triangles.size())),
                    maximumRequestedDisplacement,
                    controlResidual(), triangles.size());
        }

        private double controlResidual() {
            double squared = 0;
            for (final ManualWarpControl control : controls) {
                final Point2D mapped = apply(control.sourcePoint());
                squared += squaredDistance(mapped, control.targetPoint());
            }
            return controls.isEmpty() ? 0
                    : Math.sqrt(squared / controls.size());
        }

        private MeshAudit audit(final double diagonal) {
            final MeshAudit cached = verifiedAudit;
            if (cached != null && diagonal == previewDiagonal) return cached;
            double minimumDeterminant = Double.POSITIVE_INFINITY;
            double minimumSingular = Double.POSITIVE_INFINITY;
            double maximumSingular = 0;
            double maximumAnisotropy = 0;
            double maximumDisplacement = 0;
            Triangle mostCompressed = null;
            Triangle leastDirectionalStretch = null;
            Triangle mostStretched = null;
            Triangle mostUnequal = null;
            Point2D maximumDisplacementLocation = null;
            for (int index = 0; index < vertices.size(); index++) {
                final Point2D source = vertices.get(index);
                final Point2D mapped = displaced(source, index);
                if (!containsInclusive(polygon, mapped)) {
                    throw new ManualWarpException(
                            ManualWarpFailureKind.OUTSIDE_WORKSPACE,
                            "That move left the editable image area or crossed the joined midline. Move it back inside, or choose Disjoined for separated tissue halves.",
                            "mappedVertex=" + mapped + "; side="
                                    + atlasSide,
                            ManualWarpSafetyReport.unmeasured(
                                    ManualWarpSafetyGate.WORKSPACE,
                                    atlasSide, mapped,
                                    "mapped mesh vertex left the editable side domain"));
                }
                final double displacement = distance(source, mapped);
                if (displacement > maximumDisplacement) {
                    maximumDisplacement = displacement;
                    maximumDisplacementLocation = mapped;
                }
            }
            for (final ManualWarpControl control : controls) {
                if (!strictlyInside(polygon, control.targetPoint())) {
                    throw new ManualWarpException(
                            ManualWarpFailureKind.OUTSIDE_WORKSPACE,
                            "That point left the editable image area or crossed the joined midline. Move it back inside, or choose Disjoined for separated tissue halves.",
                            "target=" + control.targetPoint() + "; side="
                                    + atlasSide,
                            ManualWarpSafetyReport.unmeasured(
                                    ManualWarpSafetyGate.WORKSPACE,
                                    atlasSide, control.targetPoint(),
                                    "control target left the editable side domain"));
                }
                final double displacement = distance(control.sourcePoint(),
                        control.targetPoint());
                if (displacement > maximumDisplacement) {
                    maximumDisplacement = displacement;
                    maximumDisplacementLocation = control.targetPoint();
                }
            }
            for (final Triangle triangle : triangles) {
                final Jacobian2D jacobian = jacobian(triangle);
                final SingularValues values = singularValues(jacobian, validationPolicy);
                final double targetDoubleArea = cross(displaced(vertices.get(triangle.a()), triangle.a()),
                        displaced(vertices.get(triangle.b()), triangle.b()), displaced(vertices.get(triangle.c()), triangle.c()));
                if (!allFinite(jacobian.determinant(), values.minimum, values.maximum, values.anisotropy)
                        || jacobian.determinant() <= 0
                        || (!validationPolicy.bounded() && targetDoubleArea <= MESH_MIN_TRIANGLE_AREA)
                        || values.minimum <= 0
                        || (validationPolicy.bounded() && (jacobian.determinant() < MINIMUM_JACOBIAN_DETERMINANT
                            || values.minimum < MINIMUM_SINGULAR_VALUE
                            || values.maximum > MAXIMUM_SINGULAR_VALUE
                            || values.anisotropy > MAXIMUM_ANISOTROPY))) {
                    final Point2D location = new Point2D(
                            (vertices.get(triangle.a()).x()
                                    + vertices.get(triangle.b()).x()
                                    + vertices.get(triangle.c()).x()) / 3.0,
                            (vertices.get(triangle.a()).y()
                                    + vertices.get(triangle.b()).y()
                                    + vertices.get(triangle.c()).y()) / 3.0);
                    final ManualWarpSafetyReport report;
                    if (!Double.isFinite(jacobian.determinant())
                            || !Double.isFinite(values.minimum)
                            || !Double.isFinite(values.maximum)
                            || !Double.isFinite(values.anisotropy)) {
                        report = ManualWarpSafetyReport.unmeasured(
                                ManualWarpSafetyGate.FINITE_GEOMETRY,
                                atlasSide, location,
                                "non-finite triangle Jacobian");
                    } else if (!validationPolicy.bounded()) {
                        report = ManualWarpSafetyReport.measured(ManualWarpSafetyGate.DETERMINANT,
                                jacobian.determinant(), MESH_MIN_TRIANGLE_AREA
                                        / Math.abs(cross(vertices.get(triangle.a()),
                                                vertices.get(triangle.b()), vertices.get(triangle.c()))),
                                atlasSide, location, "folded or numerically degenerate triangle");
                    } else if (jacobian.determinant()
                            < MINIMUM_JACOBIAN_DETERMINANT) {
                        report = ManualWarpSafetyReport.measured(
                                ManualWarpSafetyGate.DETERMINANT,
                                jacobian.determinant(),
                                MINIMUM_JACOBIAN_DETERMINANT,
                                atlasSide, location,
                                "minimum allowed determinant");
                    } else if (values.minimum < MINIMUM_SINGULAR_VALUE) {
                        report = ManualWarpSafetyReport.measured(
                                ManualWarpSafetyGate.MINIMUM_SINGULAR_VALUE,
                                values.minimum, MINIMUM_SINGULAR_VALUE,
                                atlasSide, location,
                                "minimum allowed singular value");
                    } else if (values.maximum > MAXIMUM_SINGULAR_VALUE) {
                        report = ManualWarpSafetyReport.measured(
                                ManualWarpSafetyGate.MAXIMUM_SINGULAR_VALUE,
                                values.maximum, MAXIMUM_SINGULAR_VALUE,
                                atlasSide, location,
                                "maximum allowed singular value");
                    } else {
                        report = ManualWarpSafetyReport.measured(
                                ManualWarpSafetyGate.ANISOTROPY,
                                values.anisotropy, MAXIMUM_ANISOTROPY,
                                atlasSide, location,
                                "maximum allowed anisotropy");
                    }
                    throw new ManualWarpException(
                            !validationPolicy.bounded() || jacobian.determinant() < MINIMUM_JACOBIAN_DETERMINANT
                                    ? ManualWarpFailureKind.FOLD_RISK
                                    : ManualWarpFailureKind.EXCESSIVE_STRETCH,
                            validationPolicy.bounded()
                                    ? "That move would fold or sharply distort the atlas. The dot stayed at its last safe position; try a smaller move or add a nearby point."
                                    : "The complete request could not be fitted without a folded or collapsed triangle. The alignment and requested points are unchanged. Check the points near the reported location.",
                            "Hemisphere mesh Jacobian/singular-value safety gate failed: det="
                                    + jacobian.determinant() + ", smin="
                                    + values.minimum + ", smax="
                                    + values.maximum + ", anisotropy="
                                    + values.anisotropy + ", side="
                                    + atlasSide + ", triangle=" + triangle
                                    + ", source=[" + vertices.get(triangle.a())
                                    + ", " + vertices.get(triangle.b())
                                    + ", " + vertices.get(triangle.c())
                                    + "]", report);
                }
                final Point2D q0 = displaced(vertices.get(triangle.a()),
                        triangle.a());
                final Point2D q1 = displaced(vertices.get(triangle.b()),
                        triangle.b());
                final Point2D q2 = displaced(vertices.get(triangle.c()),
                        triangle.c());
                if (!triangleContained(q0, q1, q2)) {
                    throw new ManualWarpException(
                            ManualWarpFailureKind.OUTSIDE_WORKSPACE,
                            "That move left the editable image area or crossed the joined midline. Move it back inside, or choose Disjoined for separated tissue halves.",
                            "Target triangle left the preview-domain cage: "
                                    + triangle,
                            ManualWarpSafetyReport.unmeasured(
                                    ManualWarpSafetyGate.WORKSPACE,
                                    atlasSide,
                                    new Point2D((q0.x() + q1.x() + q2.x())
                                            / 3.0,
                                            (q0.y() + q1.y() + q2.y())
                                                    / 3.0),
                                    "target triangle left the preview-domain cage"));
                }
                if (jacobian.determinant() < minimumDeterminant) {
                    minimumDeterminant = jacobian.determinant();
                    mostCompressed = triangle;
                }
                if (values.minimum < minimumSingular) {
                    minimumSingular = values.minimum;
                    leastDirectionalStretch = triangle;
                }
                if (values.maximum > maximumSingular) {
                    maximumSingular = values.maximum;
                    mostStretched = triangle;
                }
                if (values.anisotropy > maximumAnisotropy) {
                    maximumAnisotropy = values.anisotropy;
                    mostUnequal = triangle;
                }
            }
            auditCoverageAndOverlap();
            double maximumRoundTrip = 0;
            Point2D maximumRoundTripLocation = null;
            for (final Triangle triangle : triangles) {
                final Point2D[] samples = new Point2D[]{
                    vertices.get(triangle.a()), vertices.get(triangle.b()),
                    vertices.get(triangle.c()),
                    new Point2D((vertices.get(triangle.a()).x()
                            + vertices.get(triangle.b()).x()
                            + vertices.get(triangle.c()).x()) / 3.0,
                            (vertices.get(triangle.a()).y()
                            + vertices.get(triangle.b()).y()
                            + vertices.get(triangle.c()).y()) / 3.0)};
                for (final Point2D sample : samples) {
                    final Point2D mapped = apply(sample);
                    final Point2D recovered = inverse(mapped);
                    final double roundTrip = distance(sample, recovered);
                    if (roundTrip > maximumRoundTrip) {
                        maximumRoundTrip = roundTrip;
                        maximumRoundTripLocation = sample;
                    }
                }
            }
            if (!allFinite(minimumDeterminant, minimumSingular,
                    maximumSingular, maximumAnisotropy, maximumDisplacement,
                    maximumRoundTrip)
                    || (validationPolicy.bounded() && maximumDisplacement
                        > MAXIMUM_SAMPLED_DISPLACEMENT_FRACTION * diagonal)
                    || maximumRoundTrip > ROUND_TRIP_TOLERANCE) {
                final ManualWarpSafetyReport report;
                if (!allFinite(minimumDeterminant, minimumSingular,
                        maximumSingular, maximumAnisotropy,
                        maximumDisplacement, maximumRoundTrip)) {
                    report = ManualWarpSafetyReport.unmeasured(
                            ManualWarpSafetyGate.FINITE_GEOMETRY,
                            atlasSide, maximumRoundTripLocation != null
                                    ? maximumRoundTripLocation
                                    : maximumDisplacementLocation,
                            "non-finite complete-field audit metric");
                } else if (validationPolicy.bounded() && maximumDisplacement
                        > MAXIMUM_SAMPLED_DISPLACEMENT_FRACTION * diagonal) {
                    report = ManualWarpSafetyReport.measured(
                            ManualWarpSafetyGate.DISPLACEMENT,
                            maximumDisplacement,
                            MAXIMUM_SAMPLED_DISPLACEMENT_FRACTION * diagonal,
                            atlasSide, maximumDisplacementLocation,
                            "maximum complete-field displacement");
                } else {
                    report = ManualWarpSafetyReport.measured(
                            ManualWarpSafetyGate.ROUND_TRIP,
                            maximumRoundTrip, ROUND_TRIP_TOLERANCE,
                            atlasSide, maximumRoundTripLocation,
                            "maximum inverse round-trip error");
                }
                throw new ManualWarpException(
                        ManualWarpFailureKind.EXCESSIVE_DISPLACEMENT,
                        validationPolicy.bounded()
                                ? "That move is too far from its starting dot. Move it a shorter distance or add a nearby point."
                                : "The complete warp could not be mapped back accurately. The alignment and requested points are unchanged. Check closely spaced or conflicting points near the reported location.",
                        "Hemisphere mesh displacement or inverse safety gate failed: maximumDisplacement="
                                + maximumDisplacement + "; roundTrip="
                                + maximumRoundTrip, report);
            }
            final var locations = new java.util.EnumMap<ManualWarpSafetyGate, Point2D>(ManualWarpSafetyGate.class);
            if (minimumDeterminant < MINIMUM_JACOBIAN_DETERMINANT)
                locations.put(ManualWarpSafetyGate.DETERMINANT, mappedCentre(mostCompressed));
            if (minimumSingular < MINIMUM_SINGULAR_VALUE)
                locations.put(ManualWarpSafetyGate.MINIMUM_SINGULAR_VALUE, mappedCentre(leastDirectionalStretch));
            if (maximumSingular > MAXIMUM_SINGULAR_VALUE)
                locations.put(ManualWarpSafetyGate.MAXIMUM_SINGULAR_VALUE, mappedCentre(mostStretched));
            if (maximumAnisotropy > MAXIMUM_ANISOTROPY)
                locations.put(ManualWarpSafetyGate.ANISOTROPY, mappedCentre(mostUnequal));
            if (maximumDisplacement > MAXIMUM_SAMPLED_DISPLACEMENT_FRACTION * diagonal)
                locations.put(ManualWarpSafetyGate.DISPLACEMENT, maximumDisplacementLocation);
            final MeshAudit result = new MeshAudit(minimumDeterminant, minimumSingular,
                    maximumSingular, maximumAnisotropy, maximumDisplacement,
                    maximumRoundTrip, Map.copyOf(locations));
            if (diagonal == previewDiagonal) verifiedAudit = result;
            return result;
        }

        /** Position of the measured triangle in the preview the reviewer actually sees. */
        private Point2D mappedCentre(Triangle triangle) {
            final Point2D a = displaced(vertices.get(triangle.a()), triangle.a());
            final Point2D b = displaced(vertices.get(triangle.b()), triangle.b());
            final Point2D c = displaced(vertices.get(triangle.c()), triangle.c());
            return new Point2D((a.x() + b.x() + c.x()) / 3, (a.y() + b.y() + c.y()) / 3);
        }

        private boolean triangleContained(
                final Point2D a,
                final Point2D b,
                final Point2D c) {
            if (!containsInclusive(polygon, a)
                    || !containsInclusive(polygon, b)
                    || !containsInclusive(polygon, c)) {
                return false;
            }
            return !triangleCrossesBoundary(a, b, c, boundarySegments);
        }

        /**
         * Requires exact side-domain coverage and rejects positive-area
         * overlap between non-adjacent target triangles. Vertex sampling is
         * insufficient for a concave reviewed outline because a long edge can
         * leave and re-enter the polygon between samples.
         */
        private void auditCoverageAndOverlap() {
            final double domainArea = polygonArea(polygon);
            double sourceArea = 0;
            double targetArea = 0;
            double largestLocalAreaChange = Double.NEGATIVE_INFINITY;
            Point2D coverageFailureLocation = null;
            final List<TargetTriangle> targetTriangles = new ArrayList<>(
                    triangles.size());
            for (final Triangle triangle : triangles) {
                final Point2D sourceA = vertices.get(triangle.a());
                final Point2D sourceB = vertices.get(triangle.b());
                final Point2D sourceC = vertices.get(triangle.c());
                final double sourceTriangleArea = 0.5 * Math.abs(cross(
                        sourceA, sourceB, sourceC));
                sourceArea += sourceTriangleArea;
                final Point2D targetA = displaced(sourceA, triangle.a());
                final Point2D targetB = displaced(sourceB, triangle.b());
                final Point2D targetC = displaced(sourceC, triangle.c());
                final double targetTriangleArea = 0.5 * Math.abs(cross(
                        targetA, targetB, targetC));
                targetArea += targetTriangleArea;
                final double localAreaChange = Math.abs(
                        targetTriangleArea - sourceTriangleArea);
                if (localAreaChange > largestLocalAreaChange) {
                    largestLocalAreaChange = localAreaChange;
                    coverageFailureLocation = new Point2D(
                            (targetA.x() + targetB.x() + targetC.x()) / 3.0,
                            (targetA.y() + targetB.y() + targetC.y()) / 3.0);
                }
                targetTriangles.add(new TargetTriangle(
                        triangle, targetA, targetB, targetC));
            }
            final double areaTolerance = Math.max(1e-6,
                    domainArea * 1e-8);
            if (Math.abs(sourceArea - domainArea) > areaTolerance
                    || Math.abs(targetArea - domainArea) > areaTolerance) {
                throw new ManualWarpException(
                        ManualWarpFailureKind.FOLD_RISK,
                        "That move would leave a gap or overlap in the atlas mesh. Try a smaller move or add a nearby point.",
                        "Hemisphere mesh does not exactly cover and preserve the reviewed side area",
                        ManualWarpSafetyReport.unmeasured(
                                ManualWarpSafetyGate.CONTROL_TOPOLOGY,
                                atlasSide, coverageFailureLocation,
                                "source or target mesh coverage changed"));
            }
            targetTriangles.sort(java.util.Comparator.comparingDouble(TargetTriangle::minimumX));
            for (int first = 0; first < targetTriangles.size(); first++) {
                final TargetTriangle a = targetTriangles.get(first);
                for (int second = first + 1;
                        second < targetTriangles.size(); second++) {
                    final TargetTriangle b = targetTriangles.get(second);
                    if (b.minimumX() > a.maximumX() + MESH_CONTAINMENT_EPSILON) break;
                    if (b.minimumY() > a.maximumY() + MESH_CONTAINMENT_EPSILON
                            || a.minimumY() > b.maximumY() + MESH_CONTAINMENT_EPSILON) continue;
                    if (shareEdge(a.source(), b.source())) {
                        continue;
                    }
                    if (positiveAreaOverlap(a, b)) {
                        throw new ManualWarpException(
                                ManualWarpFailureKind.FOLD_RISK,
                                "That move would overlap distant atlas mesh regions. Try a smaller move or add a nearby point.",
                                "Non-adjacent warped mesh triangles overlap",
                                ManualWarpSafetyReport.unmeasured(
                                        ManualWarpSafetyGate.CONTROL_TOPOLOGY,
                                        atlasSide,
                                        new Point2D((a.a().x() + a.b().x()
                                                + a.c().x() + b.a().x()
                                                + b.b().x() + b.c().x())
                                                / 6.0,
                                                (a.a().y() + a.b().y()
                                                + a.c().y() + b.a().y()
                                                + b.b().y() + b.c().y())
                                                / 6.0),
                                        "non-adjacent target triangles overlap"));
                    }
                }
            }
        }

        private static boolean shareEdge(
                final Triangle first,
                final Triangle second) {
            int shared = 0;
            for (final int vertex : new int[]{
                    first.a(), first.b(), first.c()}) {
                if (vertex == second.a() || vertex == second.b()
                        || vertex == second.c()) {
                    shared++;
                }
            }
            return shared >= 2;
        }

        private static boolean positiveAreaOverlap(
                final TargetTriangle first,
                final TargetTriangle second) {
            if (!boundingBoxesOverlap(first, second)) {
                return false;
            }
            final Point2D[] a = first.points();
            final Point2D[] b = second.points();
            for (int firstEdge = 0; firstEdge < 3; firstEdge++) {
                for (int secondEdge = 0; secondEdge < 3; secondEdge++) {
                    if (properSegmentIntersection(
                            a[firstEdge], a[(firstEdge + 1) % 3],
                            b[secondEdge], b[(secondEdge + 1) % 3])) {
                        return true;
                    }
                }
            }
            for (final Point2D point : a) {
                if (strictlyInsideTriangle(b[0], b[1], b[2], point)) {
                    return true;
                }
            }
            for (final Point2D point : b) {
                if (strictlyInsideTriangle(a[0], a[1], a[2], point)) {
                    return true;
                }
            }
            return false;
        }

        private static boolean boundingBoxesOverlap(
                final TargetTriangle first,
                final TargetTriangle second) {
            return first.maximumX() > second.minimumX()
                    + MESH_CONTAINMENT_EPSILON
                    && second.maximumX() > first.minimumX()
                    + MESH_CONTAINMENT_EPSILON
                    && first.maximumY() > second.minimumY()
                    + MESH_CONTAINMENT_EPSILON
                    && second.maximumY() > first.minimumY()
                    + MESH_CONTAINMENT_EPSILON;
        }

        private record TargetTriangle(
                Triangle source,
                Point2D a,
                Point2D b,
                Point2D c) {

            private Point2D[] points() {
                return new Point2D[]{a, b, c};
            }

            private double minimumX() {
                return Math.min(a.x(), Math.min(b.x(), c.x()));
            }

            private double maximumX() {
                return Math.max(a.x(), Math.max(b.x(), c.x()));
            }

            private double minimumY() {
                return Math.min(a.y(), Math.min(b.y(), c.y()));
            }

            private double maximumY() {
                return Math.max(a.y(), Math.max(b.y(), c.y()));
            }
        }

        private boolean onBoundary(final Point2D point) {
            return boundarySegments.stream().anyMatch(segment ->
                    distancePointSegment(point, segment.a(), segment.b())
                    <= MESH_EPSILON);
        }

        private boolean strictlyContains(final Point2D point) {
            return strictlyInside(polygon, point);
        }

        private Triangle locateSource(final Point2D point) {
            return sourceTriangleIndex.locate(point);
        }

        private Triangle locateTarget(final Point2D point) {
            return targetTriangleIndex.locate(point);
        }

        private Point2D mapBarycentric(
                final Point2D point,
                final Triangle triangle) {
            final Point2D a = vertices.get(triangle.a());
            final Point2D b = vertices.get(triangle.b());
            final Point2D c = vertices.get(triangle.c());
            final double[] bary = barycentric(point, a, b, c);
            return new Point2D(
                    point.x() + bary[0] * displacementX[triangle.a()]
                            + bary[1] * displacementX[triangle.b()]
                            + bary[2] * displacementX[triangle.c()],
                    point.y() + bary[0] * displacementY[triangle.a()]
                            + bary[1] * displacementY[triangle.b()]
                            + bary[2] * displacementY[triangle.c()]);
        }

        private Point2D inverseBarycentric(
                final Point2D point,
                final Triangle triangle) {
            final Point2D a = displaced(vertices.get(triangle.a()),
                    triangle.a());
            final Point2D b = displaced(vertices.get(triangle.b()),
                    triangle.b());
            final Point2D c = displaced(vertices.get(triangle.c()),
                    triangle.c());
            final double[] bary = barycentric(point, a, b, c);
            return new Point2D(
                    bary[0] * vertices.get(triangle.a()).x()
                            + bary[1] * vertices.get(triangle.b()).x()
                            + bary[2] * vertices.get(triangle.c()).x(),
                    bary[0] * vertices.get(triangle.a()).y()
                            + bary[1] * vertices.get(triangle.b()).y()
                            + bary[2] * vertices.get(triangle.c()).y());
        }

        private Point2D displaced(final Point2D point, final int index) {
            return new Point2D(point.x() + displacementX[index],
                    point.y() + displacementY[index]);
        }

        private void updateHash(final MessageDigest digest) {
            updateString(digest, atlasSide.name());
            updateString(digest, imageSide.name());
            updateInt(digest, vertices.size());
            for (int index = 0; index < vertices.size(); index++) {
                updatePoint(digest, vertices.get(index));
                updateDouble(digest, displacementX[index]);
                updateDouble(digest, displacementY[index]);
            }
            updateInt(digest, triangles.size());
            for (final Triangle triangle : triangles) {
                updateInt(digest, triangle.a());
                updateInt(digest, triangle.b());
                updateInt(digest, triangle.c());
            }
            for (final ManualWarpControl control : controls) {
                updateString(digest, control.id());
                updateString(digest, control.groupId());
                updateString(digest, control.structureAcronym());
                updateString(digest, control.origin().name());
            }
        }

        private List<SegmentBounds> sourceEdgeBounds() {
            return edges.stream().map(edge -> SegmentBounds.of(vertices.get(edge.a()), vertices.get(edge.b())))
                    .toList();
        }

        private static int findExactVertex(
                final List<Point2D> points,
                final Point2D target) {
            for (int index = 0; index < points.size(); index++) {
                final Point2D point = points.get(index);
                // The generous axis bound leaves all near-threshold cases to the exact distance test.
                if (Math.abs(point.x() - target.x()) > 2 * MESH_EPSILON
                        || Math.abs(point.y() - target.y()) > 2 * MESH_EPSILON) continue;
                if (distance(point, target) <= MESH_EPSILON) {
                    return index;
                }
            }
            return -1;
        }
    }

    private record Domain(
            List<Point2D> polygon,
            List<Segment> segments,
            MidlineSegment midline) {

        private record Padding(double left, double right, double top, double bottom) {
            private Padding(double x, double y) { this(x, x, y, y); }
        }

        private static Domain preview(
                final int width,
                final int height,
                final MidlineSegment midline,
                final ImageSide imageSide) {
            final double padding = previewPadding(width, height);
            return previewWithPadding(width, height, midline, imageSide,
                    new Padding(padding, padding));
        }

        /** Fresh flexible fits expand only enough to contain all requested geometry. */
        private static Domain previewFlexible(
                final int width,
                final int height,
                final MidlineSegment midline,
                final ImageSide imageSide,
                final List<Point2D> extentPoints) {
            return previewWithPadding(width, height, midline, imageSide,
                    paddingFor(width, height, extentPoints));
        }

        private static Domain previewWithPadding(
                final int width,
                final int height,
                final MidlineSegment midline,
                final ImageSide imageSide,
                final Padding padding) {
            final double direction = imageSide == ImageSide.IMAGE_LEFT ? 1 : -1;
            final List<Point2D> corners = List.of(
                    new Point2D(-padding.left(), -padding.top()),
                    new Point2D(width - 1.0 + padding.right(), -padding.top()),
                    new Point2D(width - 1.0 + padding.right(),
                            height - 1.0 + padding.bottom()),
                    new Point2D(-padding.left(), height - 1.0 + padding.bottom()));
            final List<Point2D> polygon = clipToMidlineHalfPlane(
                    corners, midline, direction);
            if (polygon.size() < 3) {
                throw new IllegalArgumentException(
                        "The placed atlas midline leaves no editable preview domain on this side");
            }
            final List<Segment> segments = new ArrayList<>();
            for (int index = 0; index + 1 < polygon.size(); index++) {
                segments.add(new Segment(polygon.get(index),
                        polygon.get(index + 1)));
            }
            segments.add(new Segment(polygon.get(polygon.size() - 1),
                    polygon.get(0)));
            return new Domain(List.copyOf(polygon), List.copyOf(segments),
                    midline);
        }

        /** Clips the padded preview rectangle by the placed anatomical seam. */
        private static List<Point2D> clipToMidlineHalfPlane(
                final List<Point2D> rectangle,
                final MidlineSegment midline,
                final double direction) {
            final List<Point2D> clipped = new ArrayList<>();
            Point2D previous = rectangle.get(rectangle.size() - 1);
            double previousDistance = direction
                    * midline.signedDistance(previous);
            boolean previousInside = previousDistance
                    >= -MESH_CONTAINMENT_EPSILON;
            for (final Point2D current : rectangle) {
                final double currentDistance = direction
                        * midline.signedDistance(current);
                final boolean currentInside = currentDistance
                        >= -MESH_CONTAINMENT_EPSILON;
                if (currentInside != previousInside) {
                    final double fraction = previousDistance
                            / (previousDistance - currentDistance);
                    clipped.add(new Point2D(
                            previous.x() + fraction
                                    * (current.x() - previous.x()),
                            previous.y() + fraction
                                    * (current.y() - previous.y())));
                }
                if (currentInside) {
                    clipped.add(current);
                }
                previous = current;
                previousDistance = currentDistance;
                previousInside = currentInside;
            }
            final List<Point2D> unique = new ArrayList<>();
            for (final Point2D point : clipped) {
                if (unique.isEmpty()
                        || distance(unique.get(unique.size() - 1), point)
                                > MESH_EPSILON) {
                    unique.add(point);
                }
            }
            if (unique.size() > 1
                    && distance(unique.get(0),
                            unique.get(unique.size() - 1)) <= MESH_EPSILON) {
                unique.remove(unique.size() - 1);
            }
            return List.copyOf(unique);
        }

        /** Independent side cage with no shared midline constraint. */
        private static Domain disjoined(
                final int width,
                final int height,
                final MidlineSegment midline) {
            final double padding = previewPadding(width, height);
            return disjoinedWithPadding(width, height, midline,
                    new Padding(padding, padding));
        }

        private static Domain disjoinedFlexible(
                final int width,
                final int height,
                final MidlineSegment midline,
                final List<Point2D> extentPoints) {
            return disjoinedWithPadding(width, height, midline,
                    paddingFor(width, height, extentPoints));
        }

        private static Domain disjoinedWithPadding(
                final int width,
                final int height,
                final MidlineSegment midline,
                final Padding padding) {
            final List<Point2D> polygon = List.of(
                    new Point2D(-padding.left(), -padding.top()),
                    new Point2D(width - 1.0 + padding.right(), -padding.top()),
                    new Point2D(width - 1.0 + padding.right(),
                            height - 1.0 + padding.bottom()),
                    new Point2D(-padding.left(), height - 1.0 + padding.bottom()));
            final List<Segment> segments = new ArrayList<>();
            for (int index = 0; index < polygon.size(); index++) {
                segments.add(new Segment(polygon.get(index),
                        polygon.get((index + 1) % polygon.size())));
            }
            return new Domain(polygon, List.copyOf(segments), midline);
        }

        private static double previewPadding(
                final int width,
                final int height) {
            return Math.max(8.0, Math.min(32.0,
                    Math.hypot(width, height) * 0.04));
        }

        private static Padding paddingFor(
                final int width,
                final int height,
                final List<Point2D> extentPoints) {
            final double base = previewPadding(width, height);
            double left = base, right = base, top = base, bottom = base;
            for (final Point2D point : extentPoints) {
                if (!Double.isFinite(point.x()) || !Double.isFinite(point.y())) {
                    throw new IllegalArgumentException(
                            "Fresh flexible-fit geometry must be finite");
                }
                // Keep the ordinary cage stable while it already contains the
                // request. Expand before a point reaches its fixed outer edge.
                final double margin = Math.min(8.0, base / 2);
                if (-point.x() >= base - margin) left = Math.max(left, base - point.x());
                if (point.x() - (width - 1.0) >= base - margin)
                    right = Math.max(right, base + point.x() - (width - 1.0));
                if (-point.y() >= base - margin) top = Math.max(top, base - point.y());
                if (point.y() - (height - 1.0) >= base - margin)
                    bottom = Math.max(bottom, base + point.y() - (height - 1.0));
            }
            if (!allFinite(left, right, top, bottom,
                    width - 1.0 + right, height - 1.0 + bottom)) {
                throw new IllegalArgumentException(
                        "Fresh flexible-fit geometry exceeds the finite preview-domain range");
            }
            return new Padding(left, right, top, bottom);
        }

        private static Domain exact(
                final List<Point2D> sideBoundary,
                final MidlineSegment midline) {
            final List<Point2D> polygon = List.copyOf(
                    Objects.requireNonNull(sideBoundary,
                            "tissueSideBoundary"));
            if (polygon.size() < 3) {
                throw new IllegalArgumentException(
                        "Reviewed tissue side boundary must have at least three vertices");
            }
            final List<Segment> segments = new ArrayList<>();
            for (int index = 0; index < polygon.size(); index++) {
                segments.add(new Segment(polygon.get(index),
                        polygon.get((index + 1) % polygon.size())));
            }
            return new Domain(polygon, List.copyOf(segments),
                    midline);
        }

    }

    /** Immutable target-independent mesh and harmonic-system factorization. */
    private record MeshTopology(
            List<Point2D> vertices,
            List<Triangle> triangles,
            List<Edge> edges,
            boolean[] fixed,
            HarmonicSystem harmonicSystem) {

        private MeshTopology {
            vertices = List.copyOf(vertices);
            triangles = List.copyOf(triangles);
            edges = List.copyOf(edges);
            fixed = fixed.clone();
            harmonicSystem = Objects.requireNonNull(
                    harmonicSystem, "harmonicSystem");
        }

        @Override
        public boolean[] fixed() {
            return fixed.clone();
        }
    }

    private static final class VertexStore {
        private final List<Point2D> points = new ArrayList<>();
        private final Map<PointKey, Integer> byPoint = new HashMap<>();

        private int add(final Point2D point) {
            final PointKey key = PointKey.of(point);
            final Integer existing = byPoint.get(key);
            if (existing != null) {
                return existing;
            }
            final int index = points.size();
            points.add(point);
            byPoint.put(key, index);
            return index;
        }

    }

    private record PointKey(long x, long y) {
        private static PointKey of(final Point2D point) {
            return new PointKey(Double.doubleToLongBits(point.x()),
                    Double.doubleToLongBits(point.y()));
        }
    }

    /**
     * Immutable uniform-grid lookup for piecewise-affine source or target
     * triangles. Export may invert millions of source-pixel centres, so a
     * linear scan of every hidden triangle is not an acceptable query path.
     */
    private static final class TriangleSpatialIndex {
        private static final int MAXIMUM_GRID_AXIS = 128;

        private final List<Triangle> triangles;
        private final List<TriangleGeometry> geometry;
        private final int columns;
        private final int rows;
        private final double minimumX;
        private final double minimumY;
        private final double maximumX;
        private final double maximumY;
        private final double cellWidth;
        private final double cellHeight;
        private final int[][] candidates;

        private TriangleSpatialIndex(
                final List<Triangle> triangles,
                final List<TriangleGeometry> geometry) {
            this.triangles = List.copyOf(triangles);
            this.geometry = List.copyOf(geometry);
            if (this.triangles.isEmpty()
                    || this.triangles.size() != this.geometry.size()) {
                throw new IllegalArgumentException(
                        "Triangle index requires matching non-empty geometry");
            }
            double minX = Double.POSITIVE_INFINITY;
            double minY = Double.POSITIVE_INFINITY;
            double maxX = Double.NEGATIVE_INFINITY;
            double maxY = Double.NEGATIVE_INFINITY;
            for (final TriangleGeometry triangle : this.geometry) {
                minX = Math.min(minX, triangle.minimumX());
                minY = Math.min(minY, triangle.minimumY());
                maxX = Math.max(maxX, triangle.maximumX());
                maxY = Math.max(maxY, triangle.maximumY());
            }
            this.minimumX = minX;
            this.minimumY = minY;
            this.maximumX = maxX;
            this.maximumY = maxY;
            final double spanX = Math.max(MESH_EPSILON, maxX - minX);
            final double spanY = Math.max(MESH_EPSILON, maxY - minY);
            final double aspect = spanX / spanY;
            this.columns = Math.max(1, Math.min(MAXIMUM_GRID_AXIS,
                    (int) Math.ceil(Math.sqrt(
                            this.triangles.size() * aspect))));
            this.rows = Math.max(1, Math.min(MAXIMUM_GRID_AXIS,
                    (int) Math.ceil((double) this.triangles.size()
                            / columns)));
            this.cellWidth = spanX / columns;
            this.cellHeight = spanY / rows;
            final List<List<Integer>> mutableCells = new ArrayList<>(
                    Math.multiplyExact(columns, rows));
            for (int cell = 0; cell < columns * rows; cell++) {
                mutableCells.add(new ArrayList<>());
            }
            for (int index = 0; index < this.geometry.size(); index++) {
                final TriangleGeometry triangle = this.geometry.get(index);
                final int firstColumn = column(
                        triangle.minimumX() - MESH_CONTAINMENT_EPSILON);
                final int lastColumn = column(
                        triangle.maximumX() + MESH_CONTAINMENT_EPSILON);
                final int firstRow = row(
                        triangle.minimumY() - MESH_CONTAINMENT_EPSILON);
                final int lastRow = row(
                        triangle.maximumY() + MESH_CONTAINMENT_EPSILON);
                for (int row = firstRow; row <= lastRow; row++) {
                    for (int column = firstColumn;
                            column <= lastColumn; column++) {
                        mutableCells.get(row * columns + column).add(index);
                    }
                }
            }
            this.candidates = new int[mutableCells.size()][];
            for (int cell = 0; cell < mutableCells.size(); cell++) {
                this.candidates[cell] = mutableCells.get(cell).stream()
                        .mapToInt(Integer::intValue).toArray();
            }
        }

        private static TriangleSpatialIndex source(
                final List<Point2D> vertices,
                final List<Triangle> triangles) {
            return new TriangleSpatialIndex(triangles,
                    geometry(vertices, triangles, null, null));
        }

        private static TriangleSpatialIndex target(
                final List<Point2D> vertices,
                final List<Triangle> triangles,
                final double[] displacementX,
                final double[] displacementY) {
            return new TriangleSpatialIndex(triangles,
                    geometry(vertices, triangles,
                            Objects.requireNonNull(
                                    displacementX, "displacementX"),
                            Objects.requireNonNull(
                                    displacementY, "displacementY")));
        }

        private Triangle locate(final Point2D point) {
            if (point.x() < minimumX - MESH_CONTAINMENT_EPSILON
                    || point.x() > maximumX + MESH_CONTAINMENT_EPSILON
                    || point.y() < minimumY - MESH_CONTAINMENT_EPSILON
                    || point.y() > maximumY + MESH_CONTAINMENT_EPSILON) {
                return null;
            }
            final int[] nearby = candidates[
                    row(point.y()) * columns + column(point.x())];
            // Prefer a true containing triangle before using the roundoff
            // fallback. An absolute cross-product tolerance can otherwise pick
            // a neighboring narrow triangle and extrapolate its affine field.
            for (int pass = 0; pass < 2; pass++) {
                for (final int index : nearby) {
                    final TriangleGeometry triangle = geometry.get(index);
                    if (containsTriangle(triangle.a(), triangle.b(), triangle.c(), point,
                            pass == 0 ? 0 : MESH_CONTAINMENT_EPSILON))
                        return triangles.get(index);
                }
            }
            return null;
        }

        private int column(final double x) {
            return Math.max(0, Math.min(columns - 1,
                    (int) Math.floor((x - minimumX) / cellWidth)));
        }

        private int row(final double y) {
            return Math.max(0, Math.min(rows - 1,
                    (int) Math.floor((y - minimumY) / cellHeight)));
        }

        private static List<TriangleGeometry> geometry(
                final List<Point2D> vertices,
                final List<Triangle> triangles,
                final double[] displacementX,
                final double[] displacementY) {
            final List<TriangleGeometry> result = new ArrayList<>(
                    triangles.size());
            for (final Triangle triangle : triangles) {
                result.add(new TriangleGeometry(
                        displaced(vertices.get(triangle.a()), triangle.a(),
                                displacementX, displacementY),
                        displaced(vertices.get(triangle.b()), triangle.b(),
                                displacementX, displacementY),
                        displaced(vertices.get(triangle.c()), triangle.c(),
                                displacementX, displacementY)));
            }
            return List.copyOf(result);
        }

        private static Point2D displaced(
                final Point2D point,
                final int index,
                final double[] displacementX,
                final double[] displacementY) {
            return displacementX == null ? point : new Point2D(
                    point.x() + displacementX[index],
                    point.y() + displacementY[index]);
        }
    }

    private record TriangleGeometry(Point2D a, Point2D b, Point2D c) {
        private TriangleGeometry {
            Objects.requireNonNull(a, "a");
            Objects.requireNonNull(b, "b");
            Objects.requireNonNull(c, "c");
        }

        private double minimumX() {
            return Math.min(a.x(), Math.min(b.x(), c.x()));
        }

        private double maximumX() {
            return Math.max(a.x(), Math.max(b.x(), c.x()));
        }

        private double minimumY() {
            return Math.min(a.y(), Math.min(b.y(), c.y()));
        }

        private double maximumY() {
            return Math.max(a.y(), Math.max(b.y(), c.y()));
        }
    }

    private record Triangle(int a, int b, int c) {
    }

    private record Edge(int a, int b) {
        private Edge {
            if (a == b) {
                throw new IllegalArgumentException("Mesh edge endpoints must differ");
            }
        }
    }

    private record Segment(Point2D a, Point2D b) {
    }

    private record MeshAudit(
            double minimumDeterminant,
            double minimumSingularValue,
            double maximumSingularValue,
            double maximumAnisotropy,
            double maximumDisplacement,
            double maximumRoundTripError,
            Map<ManualWarpSafetyGate, Point2D> warningLocations) {
    }

    private static void addInteriorGridPoints(
            final VertexStore store,
            final List<Point2D> polygon,
            final List<Segment> boundarySegments,
            final double diagonal) {
        double minimumX = Double.POSITIVE_INFINITY;
        double maximumX = Double.NEGATIVE_INFINITY;
        double minimumY = Double.POSITIVE_INFINITY;
        double maximumY = Double.NEGATIVE_INFINITY;
        double area = 0;
        for (int index = 0; index < polygon.size(); index++) {
            final Point2D point = polygon.get(index);
            final Point2D next = polygon.get((index + 1) % polygon.size());
            minimumX = Math.min(minimumX, point.x());
            maximumX = Math.max(maximumX, point.x());
            minimumY = Math.min(minimumY, point.y());
            maximumY = Math.max(maximumY, point.y());
            area += point.x() * next.y() - next.x() * point.y();
        }
        area = Math.abs(area) * 0.5;
        // Approximately 700 triangles per active side before clipping keeps
        // the common two-sided mesh in the requested 1,000–3,000 range while
        // bounding memory and solve time for large reviewed outlines.
        final double spacing = Math.max(2.0,
                Math.sqrt(Math.max(1.0, area) / 350.0));
        addGridInBounds(store, polygon, boundarySegments,
                minimumX, maximumX, minimumY, maximumY, spacing);
    }

    private static void addGridInBounds(VertexStore store, List<Point2D> polygon,
            List<Segment> boundarySegments, double minimumX, double maximumX,
            double minimumY, double maximumY, double spacing) {
        final double startX = minimumX + 0.5 * spacing;
        final double startY = minimumY + 0.5 * spacing;
        for (double y = startY; y < maximumY; y += spacing) {
            for (double x = startX; x < maximumX; x += spacing) {
                final Point2D candidate = new Point2D(x, y);
                if (!strictlyInside(polygon, candidate)) {
                    continue;
                }
                final double boundaryDistance = nearestBoundaryDistance(
                        candidate, boundarySegments);
                if (boundaryDistance < 0.35 * spacing) {
                    continue;
                }
                boolean tooClose = false;
                for (final Point2D existing : store.points) {
                    if (distance(candidate, existing) < 0.45 * spacing) {
                        tooClose = true;
                        break;
                    }
                }
                if (tooClose) {
                    continue;
                }
                store.add(candidate);
            }
        }
    }

    private static List<Triangle> triangulateReduced(
            final List<Integer> boundaryIndices,
            final List<Point2D> points,
            final List<Point2D> polygon,
            final List<Segment> boundarySegments,
            final List<ManualWarpControl> controls) {
        if (points.size() < 3) {
            throw new IllegalArgumentException(
                    "Reduced mesh requires at least three vertices");
        }
        final List<Triangle> result = earClipBoundary(
                boundaryIndices, points);
        final Set<Integer> boundaryVertices = new HashSet<>(boundaryIndices);
        for (int inserted = 0; inserted < points.size(); inserted++) {
            final Point2D point = points.get(inserted);
            final boolean onReviewedBoundary = boundarySegments.stream()
                    .anyMatch(segment -> distancePointSegment(point,
                            segment.a(), segment.b()) <= MESH_EPSILON);
            if (!boundaryVertices.contains(inserted)
                    && !onReviewedBoundary) {
                insertInteriorVertex(result, points, inserted);
            }
        }
        legalizeInteriorEdges(result, points, boundaryIndices);
        final boolean controlsConnected = containsAllControls(
                result, points, controls);
        final boolean boundaryConnected = containsAllBoundaryEdges(
                result, boundaryIndices, points);
        final boolean crossesBoundary = result.stream().anyMatch(triangle ->
                        triangleCrossesBoundary(
                                points.get(triangle.a()),
                                points.get(triangle.b()),
                                points.get(triangle.c()), boundarySegments));
        if (result.isEmpty() || !controlsConnected
                || !boundaryConnected || crossesBoundary) {
            throw new IllegalArgumentException(
                    "Reduced constrained triangulation failed safely: controls="
                            + controlsConnected + ", boundary="
                            + boundaryConnected + ", crossing="
                            + crossesBoundary + ", triangles="
                            + result.size() + ", missingBoundary="
                            + missingBoundaryEdge(result, boundaryIndices,
                                    points));
        }
        return List.copyOf(result);
    }

    private static List<Triangle> earClipBoundary(
            final List<Integer> boundaryIndices,
            final List<Point2D> points) {
        final List<Integer> remaining = new ArrayList<>(boundaryIndices);
        final List<Triangle> triangles = new ArrayList<>();
        double signedDoubleArea = 0;
        for (int index = 0; index < remaining.size(); index++) {
            final Point2D point = points.get(remaining.get(index));
            final Point2D next = points.get(remaining.get(
                    (index + 1) % remaining.size()));
            signedDoubleArea += point.x() * next.y()
                    - next.x() * point.y();
        }
        final double orientation = Math.signum(signedDoubleArea);
        if (orientation == 0) {
            throw new IllegalArgumentException(
                    "Reviewed side boundary has zero area");
        }
        int guard = 0;
        while (remaining.size() > 3) {
            boolean clipped = false;
            for (int index = 0; index < remaining.size(); index++) {
                final int previous = remaining.get(
                        (index - 1 + remaining.size()) % remaining.size());
                final int current = remaining.get(index);
                final int next = remaining.get((index + 1)
                        % remaining.size());
                final Point2D a = points.get(previous);
                final Point2D b = points.get(current);
                final Point2D c = points.get(next);
                if (orientation * cross(a, b, c)
                        <= MESH_MIN_TRIANGLE_AREA) {
                    continue;
                }
                boolean containsVertex = false;
                for (final int candidate : remaining) {
                    if (candidate == previous || candidate == current
                            || candidate == next) {
                        continue;
                    }
                    if (strictlyInsideTriangle(a, b, c,
                            points.get(candidate))) {
                        containsVertex = true;
                        break;
                    }
                }
                if (containsVertex) {
                    continue;
                }
                triangles.add(orientedByGeometry(
                        previous, current, next, points));
                remaining.remove(index);
                clipped = true;
                break;
            }
            if (!clipped || ++guard > boundaryIndices.size()
                    * boundaryIndices.size()) {
                throw new IllegalArgumentException(
                        "Reduced constrained triangulation could not clip the reviewed concave boundary");
            }
        }
        triangles.add(orientedByGeometry(
                remaining.get(0), remaining.get(1), remaining.get(2),
                points));
        return triangles;
    }

    private static void insertInteriorVertex(
            final List<Triangle> triangles,
            final List<Point2D> points,
            final int inserted) {
        final Point2D point = points.get(inserted);
        Edge containingEdge = null;
        for (final Triangle triangle : triangles) {
            for (final Edge edge : List.of(
                    new Edge(triangle.a(), triangle.b()),
                    new Edge(triangle.b(), triangle.c()),
                    new Edge(triangle.c(), triangle.a()))) {
                if (distancePointSegment(point, points.get(edge.a()),
                        points.get(edge.b())) <= MESH_EPSILON) {
                    containingEdge = edge;
                    break;
                }
            }
            if (containingEdge != null) {
                break;
            }
        }
        if (containingEdge != null) {
            final Edge split = containingEdge;
            final List<Triangle> touching = triangles.stream()
                    .filter(triangle -> triangleHasEdge(triangle, split))
                    .toList();
            if (touching.isEmpty() || touching.size() > 2) {
                throw new IllegalArgumentException(
                        "Interior mesh point touches an invalid edge fan");
            }
            triangles.removeAll(touching);
            for (final Triangle triangle : touching) {
                final int opposite = oppositeVertex(triangle, split);
                addNonDegenerate(triangles, split.a(), inserted, opposite,
                        points);
                addNonDegenerate(triangles, inserted, split.b(), opposite,
                        points);
            }
            return;
        }
        for (int pass = 0; pass < 2; pass++) {
        for (int index = 0; index < triangles.size(); index++) {
            final Triangle triangle = triangles.get(index);
            if (!containsTriangle(points.get(triangle.a()),
                    points.get(triangle.b()), points.get(triangle.c()), point,
                    pass == 0 ? 0 : MESH_CONTAINMENT_EPSILON)) {
                continue;
            }
            triangles.remove(index);
            addNonDegenerate(triangles, triangle.a(), triangle.b(), inserted,
                    points);
            addNonDegenerate(triangles, triangle.b(), triangle.c(), inserted,
                    points);
            addNonDegenerate(triangles, triangle.c(), triangle.a(), inserted,
                    points);
            return;
        }
        }
        throw new IllegalArgumentException(
                "Interior mesh point is outside the constrained triangulation");
    }

    private static boolean triangleHasEdge(
            final Triangle triangle,
            final Edge edge) {
        return (triangle.a() == edge.a() || triangle.b() == edge.a()
                || triangle.c() == edge.a())
                && (triangle.a() == edge.b() || triangle.b() == edge.b()
                || triangle.c() == edge.b());
    }

    private static int oppositeVertex(
            final Triangle triangle,
            final Edge edge) {
        for (final int vertex : new int[]{
                triangle.a(), triangle.b(), triangle.c()}) {
            if (vertex != edge.a() && vertex != edge.b()) {
                return vertex;
            }
        }
        throw new IllegalArgumentException("Mesh edge has no opposite vertex");
    }

    private static void addNonDegenerate(
            final List<Triangle> triangles,
            final int a,
            final int b,
            final int c,
            final List<Point2D> points) {
        if (Math.abs(cross(points.get(a), points.get(b), points.get(c)))
                <= MESH_MIN_TRIANGLE_AREA) {
            throw new IllegalArgumentException(
                    "Interior mesh insertion created a degenerate triangle");
        }
        triangles.add(orientedByGeometry(a, b, c, points));
    }

    private static Triangle orientedByGeometry(
            final int a,
            final int b,
            final int c,
            final List<Point2D> points) {
        return cross(points.get(a), points.get(b), points.get(c)) > 0
                ? new Triangle(a, b, c) : new Triangle(a, c, b);
    }

    /** Deterministic constrained-Delaunay flips remove insertion-order slivers. */
    private static void legalizeInteriorEdges(
            final List<Triangle> triangles,
            final List<Point2D> points,
            final List<Integer> boundaryIndices) {
        final Set<Long> constrained = new HashSet<>();
        for (int index = 0; index < boundaryIndices.size(); index++) {
            constrained.add(edgeKey(boundaryIndices.get(index),
                    boundaryIndices.get((index + 1)
                            % boundaryIndices.size())));
        }
        final int maximumFlips = Math.max(1000, triangles.size() * 20);
        for (int flip = 0; flip < maximumFlips; flip++) {
            final Map<Long, List<Integer>> incident = new TreeMap<>();
            for (int triangleIndex = 0;
                    triangleIndex < triangles.size(); triangleIndex++) {
                final Triangle triangle = triangles.get(triangleIndex);
                for (final Edge edge : List.of(
                        new Edge(triangle.a(), triangle.b()),
                        new Edge(triangle.b(), triangle.c()),
                        new Edge(triangle.c(), triangle.a()))) {
                    incident.computeIfAbsent(edgeKey(edge.a(), edge.b()),
                            ignored -> new ArrayList<>()).add(triangleIndex);
                }
            }
            boolean changed = false;
            for (final Map.Entry<Long, List<Integer>> entry
                    : incident.entrySet()) {
                if (constrained.contains(entry.getKey())
                        || entry.getValue().size() != 2) {
                    continue;
                }
                final int firstIndex = entry.getValue().get(0);
                final int secondIndex = entry.getValue().get(1);
                final Triangle first = triangles.get(firstIndex);
                final Triangle second = triangles.get(secondIndex);
                final Edge shared = sharedEdge(first, second);
                final int firstOpposite = oppositeVertex(first, shared);
                final int secondOpposite = oppositeVertex(second, shared);
                final Point2D u = points.get(shared.a());
                final Point2D v = points.get(shared.b());
                final Point2D a = points.get(firstOpposite);
                final Point2D b = points.get(secondOpposite);
                if (cross(u, v, a) * cross(u, v, b)
                        >= -MESH_MIN_TRIANGLE_AREA
                        || cross(a, b, u) * cross(a, b, v)
                        >= -MESH_MIN_TRIANGLE_AREA) {
                    continue;
                }
                if (!insideCircumcircleForReducedDomain(u, v, a, b)) {
                    continue;
                }
                if (Math.abs(cross(a, b, u))
                        <= MESH_MIN_TRIANGLE_AREA
                        || Math.abs(cross(b, a, v))
                        <= MESH_MIN_TRIANGLE_AREA) {
                    continue;
                }
                triangles.set(firstIndex, orientedByGeometry(
                        firstOpposite, secondOpposite, shared.a(), points));
                triangles.set(secondIndex, orientedByGeometry(
                        secondOpposite, firstOpposite, shared.b(), points));
                changed = true;
                break;
            }
            if (!changed) {
                return;
            }
        }
        throw new IllegalArgumentException(
                "Reduced constrained triangulation did not legalize safely");
    }

    private static Edge sharedEdge(
            final Triangle first,
            final Triangle second) {
        final List<Integer> shared = new ArrayList<>(2);
        for (final int vertex : new int[]{
                first.a(), first.b(), first.c()}) {
            if (vertex == second.a() || vertex == second.b()
                    || vertex == second.c()) {
                shared.add(vertex);
            }
        }
        if (shared.size() != 2) {
            throw new IllegalArgumentException(
                    "Adjacent mesh triangles must share exactly one edge");
        }
        return new Edge(Math.min(shared.get(0), shared.get(1)),
                Math.max(shared.get(0), shared.get(1)));
    }

    private static boolean containsAllControls(
            final List<Triangle> triangles,
            final List<Point2D> points,
            final List<ManualWarpControl> controls) {
        for (final ManualWarpControl control : controls) {
            final int vertex = MeshSide.findExactVertex(points,
                    control.sourcePoint());
            if (vertex < 0 || triangles.stream().noneMatch(triangle ->
                    triangle.a() == vertex || triangle.b() == vertex
                    || triangle.c() == vertex)) {
                return false;
            }
        }
        return true;
    }

    private static boolean containsAllBoundaryEdges(
            final List<Triangle> triangles,
            final List<Integer> boundaryIndices,
            final List<Point2D> points) {
        final Set<Long> edges = new HashSet<>();
        for (final Triangle triangle : triangles) {
            edges.add(edgeKey(triangle.a(), triangle.b()));
            edges.add(edgeKey(triangle.b(), triangle.c()));
            edges.add(edgeKey(triangle.c(), triangle.a()));
        }
        for (int index = 0; index < boundaryIndices.size(); index++) {
            final int first = boundaryIndices.get(index);
            final int second = boundaryIndices.get(
                    (index + 1) % boundaryIndices.size());
            if (!edges.contains(edgeKey(first, second))) {
                return false;
            }
        }
        return true;
    }

    private static String missingBoundaryEdge(
            final List<Triangle> triangles,
            final List<Integer> boundaryIndices,
            final List<Point2D> points) {
        final Set<Long> edges = new HashSet<>();
        for (final Triangle triangle : triangles) {
            edges.add(edgeKey(triangle.a(), triangle.b()));
            edges.add(edgeKey(triangle.b(), triangle.c()));
            edges.add(edgeKey(triangle.c(), triangle.a()));
        }
        for (int index = 0; index < boundaryIndices.size(); index++) {
            final int first = boundaryIndices.get(index);
            final int second = boundaryIndices.get(
                    (index + 1) % boundaryIndices.size());
            if (!edges.contains(edgeKey(first, second))) {
                return points.get(first) + " -> " + points.get(second);
            }
        }
        return "none";
    }

    private static boolean triangleCrossesBoundary(
            final Point2D a,
            final Point2D b,
            final Point2D c,
            final List<Segment> boundarySegments) {
        return segmentCrossesBoundary(a, b, boundarySegments)
                || segmentCrossesBoundary(b, c, boundarySegments)
                || segmentCrossesBoundary(c, a, boundarySegments);
    }

    private static boolean segmentCrossesBoundary(
            final Point2D first,
            final Point2D second,
            final List<Segment> boundarySegments) {
        for (final Segment boundary : boundarySegments) {
            if (distancePointSegment(first, boundary.a(), boundary.b())
                    <= MESH_CONTAINMENT_EPSILON
                    || distancePointSegment(second, boundary.a(), boundary.b())
                    <= MESH_CONTAINMENT_EPSILON) {
                continue;
            }
            if (properSegmentIntersection(first, second, boundary.a(),
                    boundary.b())) {
                return true;
            }
        }
        return false;
    }

    private static boolean properSegmentIntersection(
            final Point2D a,
            final Point2D b,
            final Point2D c,
            final Point2D d) {
        final double abC = cross(a, b, c);
        final double abD = cross(a, b, d);
        final double cdA = cross(c, d, a);
        final double cdB = cross(c, d, b);
        return ((abC > MESH_CONTAINMENT_EPSILON
                && abD < -MESH_CONTAINMENT_EPSILON)
                || (abC < -MESH_CONTAINMENT_EPSILON
                && abD > MESH_CONTAINMENT_EPSILON))
                && ((cdA > MESH_CONTAINMENT_EPSILON
                && cdB < -MESH_CONTAINMENT_EPSILON)
                || (cdA < -MESH_CONTAINMENT_EPSILON
                && cdB > MESH_CONTAINMENT_EPSILON));
    }

    private static boolean insideCircumcircle(
            final Point2D a,
            final Point2D b,
            final Point2D c,
            final Point2D point) {
        return insideCircumcircle(a, b, c, point, false);
    }

    private static boolean insideCircumcircleForReducedDomain(
            final Point2D a,
            final Point2D b,
            final Point2D c,
            final Point2D point) {
        return insideCircumcircle(a, b, c, point, true);
    }

    private static boolean insideCircumcircle(
            final Point2D a,
            final Point2D b,
            final Point2D c,
            final Point2D point,
            final boolean scaleAwareRoundoff) {
        final double orientation = cross(a, b, c);
        if (Math.abs(orientation) <= MESH_MIN_TRIANGLE_AREA) {
            return false;
        }
        final double ax = a.x() - point.x();
        final double ay = a.y() - point.y();
        final double bx = b.x() - point.x();
        final double by = b.y() - point.y();
        final double cx = c.x() - point.x();
        final double cy = c.y() - point.y();
        final double aLift = ax * ax + ay * ay;
        final double bLift = bx * bx + by * by;
        final double cLift = cx * cx + cy * cy;
        final double bcDeterminant = bx * cy - by * cx;
        final double acDeterminant = ax * cy - ay * cx;
        final double abDeterminant = ax * by - ay * bx;
        final double aTerm = aLift * bcDeterminant;
        final double bTerm = bLift * acDeterminant;
        final double cTerm = cLift * abDeterminant;
        final double determinant = aTerm - bTerm + cTerm;
        double tolerance = MESH_CONTAINMENT_EPSILON;
        if (scaleAwareRoundoff) {
            // The in-circle determinant has units of distance to the fourth
            // power. Retain the old absolute floor for small, stable meshes,
            // while bounding arithmetic error against the absolute products
            // that formed the determinant at larger coordinate scales.
            final double permanent = aLift
                    * (Math.abs(bx * cy) + Math.abs(by * cx))
                    + bLift * (Math.abs(ax * cy) + Math.abs(ay * cx))
                    + cLift * (Math.abs(ax * by) + Math.abs(ay * bx));
            if (!Double.isFinite(determinant)
                    || !Double.isFinite(permanent)) {
                return false;
            }
            tolerance = Math.max(tolerance,
                    32.0 * Math.ulp(1.0) * permanent);
        }
        return orientation > 0
                ? determinant > tolerance
                : determinant < -tolerance;
    }

    private static List<Edge> uniqueEdges(final List<Triangle> triangles) {
        final Set<Long> seen = new HashSet<>();
        final List<Edge> result = new ArrayList<>();
        for (final Triangle triangle : triangles) {
            addEdge(result, seen, triangle.a(), triangle.b());
            addEdge(result, seen, triangle.b(), triangle.c());
            addEdge(result, seen, triangle.c(), triangle.a());
        }
        return List.copyOf(result);
    }

    private static long edgeKey(final int first, final int second) {
        final int a = Math.min(first, second);
        final int b = Math.max(first, second);
        return (((long) a) << 32) ^ (b & 0xffffffffL);
    }

    private static void addEdge(
            final List<Edge> edges,
            final Set<Long> seen,
            final int first,
            final int second) {
        final int a = Math.min(first, second);
        final int b = Math.max(first, second);
        final long key = edgeKey(first, second);
        if (seen.add(key)) {
            edges.add(new Edge(a, b));
        }
    }

    private static double[][] solveHarmonic(
            final HarmonicSystem system,
            final double[] prescribedX,
            final double[] prescribedY) {
        final int count = system.vertexCount();
        final int[] freeIndex = system.freeIndex();
        final List<List<Neighbor>> adjacency = system.adjacency();
        final double[] diagonal = system.diagonal();
        final int freeCount = diagonal.length;
        final double[] x = prescribedX.clone();
        final double[] y = prescribedY.clone();
        if (freeCount == 0) {
            return new double[][]{x, y};
        }
        final double[] rhsX = new double[freeCount];
        final double[] rhsY = new double[freeCount];
        for (int vertex = 0; vertex < count; vertex++) {
            final int free = freeIndex[vertex];
            if (free < 0) {
                continue;
            }
            for (final Neighbor neighbor : adjacency.get(vertex)) {
                if (freeIndex[neighbor.vertex()] < 0) {
                    rhsX[free] += neighbor.weight()
                            * prescribedX[neighbor.vertex()];
                    rhsY[free] += neighbor.weight()
                            * prescribedY[neighbor.vertex()];
                }
            }
        }
        final double[] solvedX = conjugateGradient(
                freeIndex, adjacency, diagonal, rhsX);
        final double[] solvedY = conjugateGradient(
                freeIndex, adjacency, diagonal, rhsY);
        for (int vertex = 0; vertex < count; vertex++) {
            if (freeIndex[vertex] >= 0) {
                x[vertex] = solvedX[freeIndex[vertex]];
                y[vertex] = solvedY[freeIndex[vertex]];
            }
        }
        return new double[][]{x, y};
    }

    private static double[] conjugateGradient(
            final int[] freeIndex,
            final List<List<Neighbor>> adjacency,
            final double[] diagonal,
            final double[] rhs) {
        final int count = rhs.length;
        final double[] result = new double[count];
        final double[] residual = rhs.clone();
        final double[] preconditioned = new double[count];
        final double[] direction = new double[count];
        for (int index = 0; index < count; index++) {
            preconditioned[index] = residual[index] / diagonal[index];
            direction[index] = preconditioned[index];
        }
        double rho = dot(residual, preconditioned);
        final double tolerance = 1e-11 * (1 + Math.sqrt(dot(rhs, rhs)));
        if (Math.sqrt(dot(residual, residual)) <= tolerance) {
            return result;
        }
        final int maximumIterations = Math.max(2000, count * 20);
        final double[] product = new double[count];
        for (int iteration = 0; iteration < maximumIterations; iteration++) {
            // The matrix-vector product starts from zero on every iteration.
            // Reuse its buffer instead of allocating one array per iteration;
            // this leaves the solver's arithmetic and convergence checks intact.
            Arrays.fill(product, 0.0);
            for (int vertex = 0; vertex < freeIndex.length; vertex++) {
                final int row = freeIndex[vertex];
                if (row < 0) {
                    continue;
                }
                product[row] += diagonal[row] * direction[row];
                for (final Neighbor neighbor : adjacency.get(vertex)) {
                    final int column = freeIndex[neighbor.vertex()];
                    if (column >= 0) {
                        product[row] -= neighbor.weight() * direction[column];
                    }
                }
            }
            final double denominator = dot(direction, product);
            if (!(denominator > 0) || !Double.isFinite(denominator)) {
                throw new IllegalArgumentException(
                        "Harmonic mesh solver became non-positive definite");
            }
            final double alpha = rho / denominator;
            for (int index = 0; index < count; index++) {
                result[index] += alpha * direction[index];
                residual[index] -= alpha * product[index];
            }
            if (Math.sqrt(dot(residual, residual)) <= tolerance) {
                return result;
            }
            for (int index = 0; index < count; index++) {
                preconditioned[index] = residual[index] / diagonal[index];
            }
            final double nextRho = dot(residual, preconditioned);
            final double beta = nextRho / rho;
            for (int index = 0; index < count; index++) {
                direction[index] = preconditioned[index]
                        + beta * direction[index];
            }
            rho = nextRho;
        }
        throw new IllegalArgumentException(
                "Harmonic mesh solver did not converge safely");
    }

    private record Neighbor(int vertex, double weight) {
    }

    /**
     * Cached graph, free-variable numbering, and Jacobi factorization for
     * repeated target drags with unchanged outline and control sources.
     */
    private record HarmonicSystem(
            int vertexCount,
            List<List<Neighbor>> adjacency,
            int[] freeIndex,
            double[] diagonal) {

        private HarmonicSystem {
            adjacency = adjacency.stream().map(List::copyOf).toList();
            freeIndex = freeIndex.clone();
            diagonal = diagonal.clone();
        }

        @Override
        public int[] freeIndex() {
            return freeIndex.clone();
        }

        @Override
        public double[] diagonal() {
            return diagonal.clone();
        }

        /** Linear finite elements reproduce affine motion even in thin triangles. */
        private static HarmonicSystem finiteElement(
                List<Point2D> vertices, List<Triangle> triangles, boolean[] fixed) {
            final var weights = new TreeMap<Long, Double>();
            for (var triangle : triangles) {
                final int[] ids = {triangle.a(), triangle.b(), triangle.c()};
                for (int k = 0; k < 3; k++) {
                    final var a = vertices.get(ids[k]);
                    final var b = vertices.get(ids[(k + 1) % 3]);
                    final var c = vertices.get(ids[(k + 2) % 3]);
                    final double area = Math.abs(cross(a, b, c));
                    final double weight =
                            ((a.x() - c.x()) * (b.x() - c.x()) + (a.y() - c.y()) * (b.y() - c.y()))
                                    / (2 * area);
                    weights.merge(edgeKey(ids[k], ids[(k + 1) % 3]), weight, Double::sum);
                }
            }
            final List<List<Neighbor>> adjacency = new ArrayList<>();
            for (int i = 0; i < vertices.size(); i++) adjacency.add(new ArrayList<>());
            for (var entry : weights.entrySet()) {
                final int a = (int) (entry.getKey() >>> 32), b = (int) (long) entry.getKey();
                adjacency.get(a).add(new Neighbor(b, entry.getValue()));
                adjacency.get(b).add(new Neighbor(a, entry.getValue()));
            }
            final int[] freeIndex = new int[vertices.size()];
            Arrays.fill(freeIndex, -1);
            int count = 0;
            for (int i = 0; i < vertices.size(); i++) if (!fixed[i]) freeIndex[i] = count++;
            final double[] diagonal = new double[count];
            for (int i = 0; i < vertices.size(); i++)
                if (freeIndex[i] >= 0) {
                    for (var neighbor : adjacency.get(i))
                        diagonal[freeIndex[i]] += neighbor.weight();
                    if (!(diagonal[freeIndex[i]] > 0) || !Double.isFinite(diagonal[freeIndex[i]]))
                        throw new IllegalArgumentException("Invalid finite-element mesh stiffness");
                }
            return new HarmonicSystem(vertices.size(), adjacency, freeIndex, diagonal);
        }

        private static HarmonicSystem create(
                final List<Point2D> vertices,
                final List<Edge> edges,
                final boolean[] fixed) {
            final int count = vertices.size();
            final List<List<Neighbor>> adjacency = new ArrayList<>(count);
            for (int index = 0; index < count; index++) {
                adjacency.add(new ArrayList<>());
            }
            for (final Edge edge : edges) {
                final double weight = 1.0 / Math.max(MESH_EPSILON,
                        distance(vertices.get(edge.a()),
                                vertices.get(edge.b())));
                adjacency.get(edge.a()).add(new Neighbor(edge.b(), weight));
                adjacency.get(edge.b()).add(new Neighbor(edge.a(), weight));
            }
            final int[] freeIndex = new int[count];
            Arrays.fill(freeIndex, -1);
            int freeCount = 0;
            for (int index = 0; index < count; index++) {
                if (!fixed[index]) {
                    freeIndex[index] = freeCount++;
                }
            }
            final double[] diagonal = new double[freeCount];
            for (int vertex = 0; vertex < count; vertex++) {
                final int free = freeIndex[vertex];
                if (free < 0) {
                    continue;
                }
                for (final Neighbor neighbor : adjacency.get(vertex)) {
                    diagonal[free] += neighbor.weight();
                }
                if (!(diagonal[free] > 0)
                        || !Double.isFinite(diagonal[free])) {
                    throw new IllegalArgumentException(
                            "Harmonic mesh graph has an isolated interior vertex");
                }
            }
            return new HarmonicSystem(count, adjacency, freeIndex, diagonal);
        }
    }

    private static double dot(
            final double[] first,
            final double[] second) {
        double result = 0;
        for (int index = 0; index < first.length; index++) {
            result += first[index] * second[index];
        }
        return result;
    }

    private static double cross(
            final Point2D a,
            final Point2D b,
            final Point2D c) {
        return (b.x() - a.x()) * (c.y() - a.y())
                - (b.y() - a.y()) * (c.x() - a.x());
    }

    private static boolean containsTriangle(
            final Point2D a,
            final Point2D b,
            final Point2D c,
            final Point2D point) {
        return containsTriangle(a, b, c, point, MESH_CONTAINMENT_EPSILON);
    }

    private static boolean containsTriangle(
            final Point2D a, final Point2D b, final Point2D c,
            final Point2D point, final double tolerance) {
        final double orientation = Math.signum(cross(a, b, c));
        if (orientation == 0) {
            return false;
        }
        return orientation * cross(a, b, point) >= -tolerance
                && orientation * cross(b, c, point)
                >= -tolerance
                && orientation * cross(c, a, point)
                >= -tolerance;
    }

    private static boolean strictlyInsideTriangle(
            final Point2D a,
            final Point2D b,
            final Point2D c,
            final Point2D point) {
        final double orientation = Math.signum(cross(a, b, c));
        return orientation != 0
                && orientation * cross(a, b, point)
                > MESH_CONTAINMENT_EPSILON
                && orientation * cross(b, c, point)
                > MESH_CONTAINMENT_EPSILON
                && orientation * cross(c, a, point)
                > MESH_CONTAINMENT_EPSILON;
    }

    private static double polygonArea(final List<Point2D> polygon) {
        double doubleArea = 0;
        for (int index = 0; index < polygon.size(); index++) {
            final Point2D point = polygon.get(index);
            final Point2D next = polygon.get((index + 1) % polygon.size());
            doubleArea += point.x() * next.y() - next.x() * point.y();
        }
        return 0.5 * Math.abs(doubleArea);
    }

    private static double[] barycentric(
            final Point2D point,
            final Point2D a,
            final Point2D b,
            final Point2D c) {
        final double denominator = cross(a, b, c);
        if (Math.abs(denominator) <= MESH_MIN_TRIANGLE_AREA) {
            throw new IllegalArgumentException("Mesh triangle is degenerate");
        }
        final double first = cross(point, b, c) / denominator;
        final double second = cross(a, point, c) / denominator;
        return new double[]{first, second, 1 - first - second};
    }

    private static double distance(
            final Point2D first,
            final Point2D second) {
        return Math.hypot(first.x() - second.x(), first.y() - second.y());
    }

    private static double distancePointSegment(
            final Point2D point,
            final Point2D start,
            final Point2D end) {
        final double dx = end.x() - start.x();
        final double dy = end.y() - start.y();
        final double lengthSquared = dx * dx + dy * dy;
        if (lengthSquared <= MESH_MIN_TRIANGLE_AREA) {
            return distance(point, start);
        }
        final double parameter = Math.max(0, Math.min(1,
                ((point.x() - start.x()) * dx
                        + (point.y() - start.y()) * dy) / lengthSquared));
        return distance(point, new Point2D(start.x() + parameter * dx,
                start.y() + parameter * dy));
    }

    private static double nearestBoundaryDistance(
            final Point2D point,
            final List<Segment> segments) {
        double result = Double.POSITIVE_INFINITY;
        for (final Segment segment : segments) {
            result = Math.min(result, distancePointSegment(point,
                    segment.a(), segment.b()));
        }
        return result;
    }

    /** Same inclusive predicate, avoiding edge distances for well-scaled interior points. */
    private static boolean containsDuringRelaxation(
            final List<Point2D> polygon, final Point2D point) {
        boolean inside = false;
        // This guards intermediate arithmetic only, never the editable domain.
        // Extreme coordinates retain the original predicate and failure behavior.
        boolean safeCoordinates = Math.abs(point.x()) <= 1e100
                && Math.abs(point.y()) <= 1e100;
        for (int index = 0, previous = polygon.size() - 1;
                index < polygon.size(); previous = index++) {
            final Point2D current = polygon.get(index);
            final Point2D prior = polygon.get(previous);
            safeCoordinates &= Math.abs(current.x()) <= 1e100
                    && Math.abs(current.y()) <= 1e100;
            if ((current.y() > point.y()) != (prior.y() > point.y())) {
                final double x = (prior.x() - current.x())
                        * (point.y() - current.y())
                        / (prior.y() - current.y()) + current.x();
                if (point.x() < x) inside = !inside;
            }
        }
        return (safeCoordinates && inside) || containsInclusive(polygon, point);
    }

    private static boolean containsInclusive(
            final List<Point2D> polygon,
            final Point2D point) {
        boolean inside = false;
        for (int index = 0, previous = polygon.size() - 1;
                index < polygon.size(); previous = index++) {
            final Point2D current = polygon.get(index);
            final Point2D prior = polygon.get(previous);
            if (distancePointSegment(point, prior, current)
                    <= MESH_CONTAINMENT_EPSILON) {
                return true;
            }
            final boolean intersects = (current.y() > point.y())
                    != (prior.y() > point.y());
            if (intersects) {
                final double x = (prior.x() - current.x())
                        * (point.y() - current.y())
                        / (prior.y() - current.y()) + current.x();
                if (point.x() < x) {
                    inside = !inside;
                }
            }
        }
        return inside;
    }

    private static boolean strictlyInside(
            final List<Point2D> polygon,
            final Point2D point) {
        if (!containsInclusive(polygon, point)) {
            return false;
        }
        for (int index = 0; index < polygon.size(); index++) {
            if (distancePointSegment(point, polygon.get(index),
                    polygon.get((index + 1) % polygon.size()))
                    <= MESH_EPSILON) {
                return false;
            }
        }
        return true;
    }

    private static Point2D interpolate(
            final Point2D first,
            final Point2D second,
            final double fraction) {
        return new Point2D(first.x() + fraction * (second.x() - first.x()),
                first.y() + fraction * (second.y() - first.y()));
    }

    private static double squaredDistance(
            final Point2D first,
            final Point2D second) {
        final double dx = first.x() - second.x();
        final double dy = first.y() - second.y();
        return dx * dx + dy * dy;
    }

    /** Cached segment endpoints and an epsilon-expanded box for exact crossing scans. */
    private record SegmentBounds(
            Point2D start, Point2D end, double minX, double maxX, double minY, double maxY,
            double coordinateTolerance) {
        private static SegmentBounds of(final Point2D start, final Point2D end) {
            final double dx = end.x() - start.x();
            final double dy = end.y() - start.y();
            final double length = Math.hypot(dx, dy);
            final double collinearTolerance = length * length > MESH_MIN_TRIANGLE_AREA
                    ? MESH_EPSILON / length : 0;
            return new SegmentBounds(start, end,
                    Math.min(start.x(), end.x()), Math.max(start.x(), end.x()),
                    Math.min(start.y(), end.y()), Math.max(start.y(), end.y()),
                    MESH_EPSILON + MESH_EPSILON * length + collinearTolerance);
        }

        private boolean mayIntersect(final SegmentBounds other) {
            final double tolerance = coordinateTolerance + other.coordinateTolerance;
            return !(maxX < other.minX - tolerance
                    || minX > other.maxX + tolerance
                    || maxY < other.minY - tolerance
                    || minY > other.maxY + tolerance);
        }
    }

    private static List<Double> uniqueParameters(
            final List<Double> values) {
        final List<Double> result = new ArrayList<>();
        for (final double value : values) {
            final double clamped = Math.max(0, Math.min(1, value));
            if (result.isEmpty() || Math.abs(result.get(result.size() - 1)
                    - clamped) > MESH_EPSILON) {
                result.add(clamped);
            }
        }
        return result;
    }

    private static void addSegmentIntersection(
            final List<Double> parameters,
            final Point2D start,
            final Point2D end,
            final Point2D edgeStart,
            final Point2D edgeEnd) {
        final double rx = end.x() - start.x();
        final double ry = end.y() - start.y();
        final double sx = edgeEnd.x() - edgeStart.x();
        final double sy = edgeEnd.y() - edgeStart.y();
        final double denominator = rx * sy - ry * sx;
        final double qx = edgeStart.x() - start.x();
        final double qy = edgeStart.y() - start.y();
        if (Math.abs(denominator) > MESH_EPSILON) {
            final double t = (qx * sy - qy * sx) / denominator;
            final double u = (qx * ry - qy * rx) / denominator;
            if (t >= -MESH_EPSILON && t <= 1 + MESH_EPSILON
                    && u >= -MESH_EPSILON && u <= 1 + MESH_EPSILON) {
                parameters.add(t);
            }
            return;
        }
        if (Math.abs(qx * ry - qy * rx) <= MESH_EPSILON) {
            final double lengthSquared = rx * rx + ry * ry;
            if (lengthSquared > MESH_MIN_TRIANGLE_AREA) {
                parameters.add(((edgeStart.x() - start.x()) * rx
                        + (edgeStart.y() - start.y()) * ry)
                        / lengthSquared);
                parameters.add(((edgeEnd.x() - start.x()) * rx
                        + (edgeEnd.y() - start.y()) * ry)
                        / lengthSquared);
            }
        }
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (final NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-256 is required by the JVM",
                    error);
        }
    }

}
