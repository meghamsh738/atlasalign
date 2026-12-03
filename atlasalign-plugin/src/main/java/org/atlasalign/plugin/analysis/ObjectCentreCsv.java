package org.atlasalign.plugin.analysis;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import org.atlasalign.application.analysis.RegionalMeasurements.ObjectCentre;

/** Explicit source-coordinate import, not an ilastik class-label or feature-table parser. */
public final class ObjectCentreCsv {
    private ObjectCentreCsv() { }
    public static List<ObjectCentre> read(final Path path) throws IOException {
        if (Files.size(path) > 64L * 1024 * 1024) throw new IOException("Object-centre table is too large for this importer");
        final List<String> lines = Files.readAllLines(path);
        if (lines.isEmpty() || !split(lines.get(0).replace("\ufeff", "")).equals(List.of("object_id", "source_x", "source_y", "source_z")))
            throw new IOException("Use CSV columns object_id,source_x,source_y,source_z. Coordinates are zero-based source pixel/voxel centres.");
        final List<ObjectCentre> objects = new ArrayList<>(); final var ids = new HashSet<String>();
        for (int line = 1; line < lines.size(); line++) {
            if (lines.get(line).isBlank()) continue;
            try {
                final var fields = split(lines.get(line));
                if (fields.size() != 4) throw new IllegalArgumentException("Expected four fields");
                final ObjectCentre object = new ObjectCentre(fields.get(0), Double.parseDouble(fields.get(1)), Double.parseDouble(fields.get(2)), Double.parseDouble(fields.get(3)));
                if (!ids.add(object.id())) throw new IllegalArgumentException("Duplicate object ID");
                objects.add(object);
            } catch (IllegalArgumentException e) { throw new IOException("Invalid object centre on line " + (line + 1) + ": " + e.getMessage(), e); }
        }
        return List.copyOf(objects);
    }

    /** Parses fully, then validates every centre against the captured source dimensions and selected source-Z range. */
    public static List<ObjectCentre> read(final Path path, final AnalysisJob job) throws IOException {
        Objects.requireNonNull(job, "job");
        final List<ObjectCentre> parsed = read(path);
        final var metadata = job.source().metadata();
        final var selection = job.selection();
        final double maximumX = metadata.width() - 1.0;
        final double maximumY = metadata.height() - 1.0;
        final double firstZ = selection.firstSlice() - 1.0;
        final double lastZ = selection.lastSlice() - 1.0;
        for (final ObjectCentre object : parsed) {
            if (object.sourceX() < 0 || object.sourceX() > maximumX
                    || object.sourceY() < 0 || object.sourceY() > maximumY
                    || object.sourceZ() < firstZ || object.sourceZ() > lastZ) {
                throw new IOException("Object centre '" + object.id() + "' is outside the current source image or selected Z range "
                        + selection.firstSlice() + "–" + selection.lastSlice()
                        + ". Use zero-based source pixel/voxel-centre coordinates for this input.");
            }
        }
        return parsed;
    }
    private static List<String> split(final String line) {
        final List<String> fields = new ArrayList<>(); final StringBuilder value = new StringBuilder(); boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            final char c = line.charAt(i);
            if (c == '"') { if (quoted && i + 1 < line.length() && line.charAt(i + 1) == '"') { value.append('"'); i++; } else quoted = !quoted; }
            else if (c == ',' && !quoted) { fields.add(value.toString().trim()); value.setLength(0); }
            else value.append(c);
        }
        if (quoted) throw new IllegalArgumentException("Unclosed CSV quote");
        fields.add(value.toString().trim()); return fields;
    }
}
