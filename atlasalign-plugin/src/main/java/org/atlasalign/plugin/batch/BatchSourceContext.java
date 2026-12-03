package org.atlasalign.plugin.batch;

import ij.ImagePlus;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;
import org.atlasalign.core.SourceImageSnapshot;

/** Runtime source reference kept independently from accepted section markers. */
public record BatchSourceContext(
        String id,
        String sourceName,
        ImagePlus source,
        SourceImageSnapshot verifiedSource) {

    public BatchSourceContext {
        id = requireText(id, "id");
        sourceName = requireText(sourceName, "sourceName");
        source = Objects.requireNonNull(source, "source");
        verifiedSource = Objects.requireNonNull(
                verifiedSource, "verifiedSource");
        if (source.getWidth() != verifiedSource.metadata().width()
                || source.getHeight() != verifiedSource.metadata().height()) {
            throw new IllegalArgumentException(
                    "Whole-slide source does not match its verified dimensions");
        }
    }

    public static BatchSourceContext from(
            final ImagePlus image,
            final SourceImageSnapshot snapshot) {
        final ImagePlus source = Objects.requireNonNull(image, "image");
        final SourceImageSnapshot verified = Objects.requireNonNull(
                snapshot, "snapshot");
        final String name = source.getTitle() == null
                || source.getTitle().isBlank()
                ? "Untitled image" : source.getTitle();
        return new BatchSourceContext(stableId(name, verified), name,
                source, verified);
    }

    public static String stableId(
            final String sourceName,
            final SourceImageSnapshot verifiedSource) {
        final String value = requireText(sourceName, "sourceName") + "\n"
                + Objects.requireNonNull(verifiedSource,
                        "verifiedSource").metadata() + "\n"
                + verifiedSource.pixelSha256();
        try {
            return "source-" + HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(
                            value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    private static String requireText(final String value, final String field) {
        final String checked = Objects.requireNonNull(value, field).trim();
        if (checked.isEmpty()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return checked;
    }
}
