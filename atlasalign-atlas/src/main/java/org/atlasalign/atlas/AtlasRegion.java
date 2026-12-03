package org.atlasalign.atlas;

import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * One Allen ontology node. Hemisphere ID 3 denotes a bilateral structure in
 * the downloaded Allen structure graph.
 */
public record AtlasRegion(
        int id,
        String acronym,
        String name,
        Integer parentId,
        int hemisphereId,
        List<Integer> childIds,
        String colorHexTriplet) {

    /** Retains source compatibility for regions constructed before colors were exposed. */
    public AtlasRegion(
            final int id,
            final String acronym,
            final String name,
            final Integer parentId,
            final int hemisphereId,
            final List<Integer> childIds) {
        this(id, acronym, name, parentId, hemisphereId, childIds, null);
    }

    public AtlasRegion {
        if (id <= 0) {
            throw new IllegalArgumentException("Atlas region ID must be positive");
        }
        acronym = requireText(acronym, "acronym");
        name = requireText(name, "name");
        if (parentId != null && parentId <= 0) {
            throw new IllegalArgumentException(
                    "Parent atlas region ID must be positive");
        }
        childIds = List.copyOf(Objects.requireNonNull(childIds, "childIds"));
        if (colorHexTriplet != null) {
            final String checked = colorHexTriplet.trim();
            if (!checked.matches("[0-9a-fA-F]{6}")) {
                throw new IllegalArgumentException(
                        "Official Allen region color must be six hexadecimal digits");
            }
            colorHexTriplet = checked.toUpperCase(Locale.ROOT);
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
