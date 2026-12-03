package org.atlasalign.plugin.export;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.atlasalign.application.RegistrationInput;
import org.atlasalign.application.export.ExportSelection;
import org.atlasalign.application.roi.ReviewerRoiSession;
import org.atlasalign.core.SourceImageSnapshot;

/** Versioned output identity, independent of editor selection, revision and visibility. */
public record ManualRoiExportIdentity(int version, SourceImageSnapshot source,
        RegistrationInput registration, String sectionId, String roiContentSha256,
        ExportSelection selection, boolean combinedUnion, String sourceName,
        ManualRoiExportService.ParentSourceContext parentSource) {
    public static final int VERSION = 1;

    public ManualRoiExportIdentity {
        if (version != VERSION) throw new IllegalArgumentException("Unsupported manual export identity");
        Objects.requireNonNull(source); Objects.requireNonNull(registration);
        sourceName = Objects.requireNonNull(sourceName);
        if (Objects.requireNonNull(sectionId).isBlank()
                || !Objects.requireNonNull(roiContentSha256).matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("Invalid manual export content identity");
        }
        Objects.requireNonNull(selection).validateAgainst(source.metadata());
        registration.validateAgainst(source.metadata());
    }

    public static ManualRoiExportIdentity capture(final SourceImageSnapshot source,
            final RegistrationInput registration, final ReviewerRoiSession.Snapshot rois,
            final ExportSelection selection, final boolean union) {
        if (rois.sourceWidth() != source.metadata().width() || rois.sourceHeight() != source.metadata().height()) {
            throw new IllegalArgumentException("ROI export identity belongs to a different source size");
        }
        return new ManualRoiExportIdentity(VERSION, source, registration, rois.sectionId(),
                roiHash(rois), selection, union, "", null);
    }

    public ManualRoiExportIdentity withCombinedUnion(final boolean union) {
        return new ManualRoiExportIdentity(version, source, registration, sectionId, roiContentSha256,
                selection, union, sourceName, parentSource);
    }

    public ManualRoiExportIdentity withSourceContext(final String name,
            final java.util.Optional<ManualRoiExportService.ParentSourceContext> parent) {
        return new ManualRoiExportIdentity(version, source, registration, sectionId, roiContentSha256,
                selection, combinedUnion, name, parent.orElse(null));
    }

    public static String roiHash(final ReviewerRoiSession.Snapshot snapshot) {
        // These are exactly the finished/included records supplied to the exporter.
        // The manifest includes names, sides, provenance and exact parts, not editor visibility.
        final List<Map<String, Object>> rois = snapshot.exportableRois().stream().map(roi -> {
            final Map<String, Object> value = new LinkedHashMap<>();
            value.put("id", roi.id()); value.put("name", roi.name()); value.put("side", roi.side());
            value.put("guide", roi.guideLink().orElse(null)); value.put("parts", roi.parts());
            return value;
        }).toList();
        final Map<String, Object> content = new LinkedHashMap<>();
        content.put("schema", "atlasalign-manual-roi-output-content-v1");
        content.put("sectionId", snapshot.sectionId());
        content.put("sourceWidth", snapshot.sourceWidth()); content.put("sourceHeight", snapshot.sourceHeight());
        content.put("rois", rois);
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(new ObjectMapper().writeValueAsBytes(content)));
        } catch (IOException | NoSuchAlgorithmException error) {
            throw new IllegalStateException("Could not identify exact ROI export content", error);
        }
    }
}
