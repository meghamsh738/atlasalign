package org.atlasalign.atlas;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Immutable lookup, path, and ranked-search metadata for an Allen hierarchy.
 *
 * <p>The input is expected to come from an already verified ontology. This
 * class checks the relationships it relies on so callers cannot accidentally
 * build a partial or ambiguous browser.</p>
 */
public final class AtlasRegionIndex {

    private static final Pattern WORD_SEPARATOR =
            Pattern.compile("[^\\p{Alnum}]+");

    private final List<AtlasRegion> regions;
    private final Map<Integer, AtlasRegion> byId;
    private final Map<Integer, RegionMetadata> metadataById;
    private final Map<Integer, SearchMetadata> searchById;

    public AtlasRegionIndex(final Collection<AtlasRegion> sourceRegions) {
        Objects.requireNonNull(sourceRegions, "sourceRegions");
        if (sourceRegions.isEmpty()) {
            throw new IllegalArgumentException("Atlas hierarchy must not be empty");
        }
        final Map<Integer, AtlasRegion> indexed = new HashMap<>();
        for (final AtlasRegion region : sourceRegions) {
            Objects.requireNonNull(region, "region");
            if (indexed.put(region.id(), region) != null) {
                throw new IllegalArgumentException(
                        "Atlas hierarchy contains duplicate region ID " + region.id());
            }
        }
        final List<AtlasRegion> roots = indexed.values().stream()
                .filter(region -> region.parentId() == null)
                .toList();
        if (roots.size() != 1) {
            throw new IllegalArgumentException(
                    "Atlas hierarchy must have exactly one root");
        }
        for (final AtlasRegion region : indexed.values()) {
            if (region.parentId() != null
                    && !indexed.containsKey(region.parentId())) {
                throw new IllegalArgumentException(
                        "Atlas region " + region.id() + " has a missing parent");
            }
            final Set<Integer> childIds = new HashSet<>();
            for (final int childId : region.childIds()) {
                if (!childIds.add(childId)) {
                    throw new IllegalArgumentException(
                            "Atlas region " + region.id()
                                    + " lists child " + childId + " more than once");
                }
                final AtlasRegion child = indexed.get(childId);
                if (child == null || !Objects.equals(child.parentId(), region.id())) {
                    throw new IllegalArgumentException(
                            "Atlas hierarchy has an inconsistent parent/child link");
                }
            }
        }

        final Map<Integer, RegionMetadata> builtMetadata = new HashMap<>();
        final Set<Integer> active = new HashSet<>();
        buildMetadata(roots.get(0), List.of(), indexed, builtMetadata, active);
        if (builtMetadata.size() != indexed.size()) {
            throw new IllegalArgumentException(
                    "Atlas hierarchy contains regions unreachable from its root");
        }
        final Map<Integer, SearchMetadata> builtSearch = new HashMap<>();
        indexed.values().forEach(region -> builtSearch.put(
                region.id(), new SearchMetadata(region)));

        this.regions = indexed.values().stream()
                .sorted(Comparator.comparingInt(AtlasRegion::id))
                .toList();
        this.byId = Map.copyOf(indexed);
        this.metadataById = Map.copyOf(builtMetadata);
        this.searchById = Map.copyOf(builtSearch);
    }

    public List<AtlasRegion> regions() {
        return regions;
    }

    public AtlasRegion region(final int id) {
        final AtlasRegion region = byId.get(id);
        if (region == null) {
            throw new IllegalArgumentException("Unknown atlas region ID: " + id);
        }
        return region;
    }

    public RegionMetadata metadata(final int id) {
        final RegionMetadata metadata = metadataById.get(id);
        if (metadata == null) {
            throw new IllegalArgumentException("Unknown atlas region ID: " + id);
        }
        return metadata;
    }

    /**
     * Returns matches in typeahead order: exact acronym or name, field prefix,
     * matching words, then an in-word substring. A blank query has no matches.
     */
    public List<AtlasRegion> search(final String query, final int limit) {
        final String normalized = normalize(Objects.requireNonNull(query, "query"));
        if (limit <= 0) {
            throw new IllegalArgumentException("Search limit must be positive");
        }
        if (normalized.isEmpty()) {
            return List.of();
        }
        final List<String> queryWords = words(normalized);
        if (queryWords.isEmpty()) {
            return List.of();
        }
        return regions.stream()
                .map(region -> new RankedRegion(region,
                        rank(searchById.get(region.id()), normalized, queryWords)))
                .filter(match -> match.rank().tier() < Integer.MAX_VALUE)
                .sorted(Comparator
                        .comparingInt((RankedRegion match) -> match.rank().tier())
                        .thenComparingInt(match -> match.rank().wordPenalty())
                        .thenComparingInt(match -> match.rank().fieldPriority())
                        .thenComparing(match -> match.region().acronym(),
                                String.CASE_INSENSITIVE_ORDER)
                        .thenComparingInt(match -> match.region().id()))
                .limit(limit)
                .map(RankedRegion::region)
                .toList();
    }

    /** True when this region or one of its ontology descendants is on a slice. */
    public boolean includesPresentRegion(
            final int regionId,
            final Set<Integer> presentRegionIds) {
        Objects.requireNonNull(presentRegionIds, "presentRegionIds");
        final RegionMetadata metadata = metadata(regionId);
        for (final int id : metadata.subtreeRegionIds()) {
            if (presentRegionIds.contains(id)) {
                return true;
            }
        }
        return false;
    }

    private static void buildMetadata(
            final AtlasRegion region,
            final List<AtlasRegion> parentPath,
            final Map<Integer, AtlasRegion> byId,
            final Map<Integer, RegionMetadata> metadata,
            final Set<Integer> active) {
        if (!active.add(region.id())) {
            throw new IllegalArgumentException(
                    "Atlas hierarchy contains a cycle at region " + region.id());
        }
        final List<Integer> subtreeIds = new ArrayList<>();
        subtreeIds.add(region.id());
        final List<AtlasRegion> childPath = new ArrayList<>(parentPath);
        childPath.add(region);
        for (final int childId : region.childIds()) {
            final AtlasRegion child = byId.get(childId);
            buildMetadata(child, childPath, byId, metadata, active);
            subtreeIds.addAll(metadata.get(childId).subtreeRegionIds());
        }
        metadata.put(region.id(), new RegionMetadata(
                region, parentPath, subtreeIds));
        active.remove(region.id());
    }

    private static Rank rank(
            final SearchMetadata metadata,
            final String query,
            final List<String> queryWords) {
        if (metadata.acronym().equals(query)) {
            return new Rank(0, 0, 0);
        }
        if (metadata.name().equals(query)) {
            return new Rank(0, 0, 1);
        }
        if (metadata.acronym().startsWith(query)) {
            return new Rank(1, 0, 0);
        }
        if (metadata.name().startsWith(query)) {
            return new Rank(1, 0, 1);
        }
        final int wordPenalty = wordPenalty(
                queryWords, metadata.acronymWords(), metadata.nameWords());
        if (wordPenalty >= 0) {
            return new Rank(2, wordPenalty, 0);
        }
        if (metadata.acronym().contains(query)) {
            return new Rank(3, 0, 0);
        }
        if (metadata.name().contains(query)) {
            return new Rank(3, 0, 1);
        }
        return new Rank(Integer.MAX_VALUE, 0, 0);
    }

    private static int wordPenalty(
            final List<String> queryWords,
            final List<String> acronymWords,
            final List<String> nameWords) {
        int totalPenalty = 0;
        for (final String queryWord : queryWords) {
            final int best = bestWordPenalty(queryWord, acronymWords, nameWords);
            if (best < 0) {
                return -1;
            }
            totalPenalty += best;
        }
        return totalPenalty;
    }

    private static int bestWordPenalty(
            final String queryWord,
            final List<String> acronymWords,
            final List<String> nameWords) {
        int best = Integer.MAX_VALUE;
        best = bestWordPenalty(queryWord, acronymWords, best);
        best = bestWordPenalty(queryWord, nameWords, best);
        return best == Integer.MAX_VALUE ? -1 : best;
    }

    private static int bestWordPenalty(
            final String queryWord,
            final List<String> words,
            final int currentBest) {
        int best = currentBest;
        for (final String word : words) {
            if (word.startsWith(queryWord)) {
                best = Math.min(best, word.length() - queryWord.length());
            }
        }
        return best;
    }

    private static String normalize(final String value) {
        return value.trim().toLowerCase(Locale.ROOT);
    }

    private static List<String> words(final String value) {
        return WORD_SEPARATOR.splitAsStream(value)
                .filter(word -> !word.isBlank())
                .toList();
    }

    private record SearchMetadata(
            String acronym,
            String name,
            List<String> acronymWords,
            List<String> nameWords) {
        private SearchMetadata(final AtlasRegion region) {
            this(normalize(region.acronym()), normalize(region.name()),
                    words(normalize(region.acronym())),
                    words(normalize(region.name())));
        }
    }

    private record Rank(int tier, int wordPenalty, int fieldPriority) {
    }

    private record RankedRegion(AtlasRegion region, Rank rank) {
    }

    public record RegionMetadata(
            AtlasRegion region,
            List<AtlasRegion> parentPath,
            List<Integer> subtreeRegionIds) {
        public RegionMetadata {
            Objects.requireNonNull(region, "region");
            parentPath = List.copyOf(Objects.requireNonNull(
                    parentPath, "parentPath"));
            subtreeRegionIds = List.copyOf(Objects.requireNonNull(
                    subtreeRegionIds, "subtreeRegionIds"));
        }

        public String parentPathDisplay() {
            return parentPath.stream()
                    .map(parent -> parent.acronym() + " — " + parent.name())
                    .reduce((left, right) -> left + " › " + right)
                    .orElse("(root)");
        }
    }
}
