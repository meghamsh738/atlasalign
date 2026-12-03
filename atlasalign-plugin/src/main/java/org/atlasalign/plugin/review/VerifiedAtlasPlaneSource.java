package org.atlasalign.plugin.review;

import java.util.Objects;
import java.util.Optional;
import org.atlasalign.application.AtlasPlaneTilt;
import org.atlasalign.application.HalfSectionAtlasMatcher;
import org.atlasalign.application.SectionGeometry;
import org.atlasalign.atlas.AtlasCoronalPlane;
import org.atlasalign.atlas.AtlasObliquePlaneLoader;
import org.atlasalign.atlas.AtlasVolume;
import org.atlasalign.atlas.AtlasVolumeLoader;
import org.atlasalign.atlas.VerifiedAtlas;
import org.atlasalign.core.BinaryMask;

/**
 * Atlas source used by the review UI. The verified annotation volume is
 * loaded once for fast contour-first browsing. The larger grayscale template
 * is retained only after an explicit anatomy request.
 */
public final class VerifiedAtlasPlaneSource
        implements AtlasPlaneSource, AtlasRegionCatalog {

    private final VerifiedAtlas atlas;
    private final AtlasVolumeLoader volumeLoader = new AtlasVolumeLoader();
    private final AtlasObliquePlaneLoader obliqueLoader =
            new AtlasObliquePlaneLoader();
    private AtlasVolume annotationVolume;
    private AtlasVolume anatomyVolume;

    public VerifiedAtlasPlaneSource(final VerifiedAtlas atlas) {
        this.atlas = Objects.requireNonNull(atlas, "atlas");
    }

    @Override
    public AtlasCoronalPlane load(final int zeroBasedAnteriorPosteriorIndex) {
        return load(new AtlasPlaneRequest(
                new org.atlasalign.application.AllenCoronalLevel(
                        zeroBasedAnteriorPosteriorIndex),
                AtlasPlaneTilt.CORONAL,
                false));
    }

    @Override
    public synchronized AtlasCoronalPlane load(
            final AtlasPlaneRequest request) {
        Objects.requireNonNull(request, "request");
        if (annotationVolume == null) {
            annotationVolume = volumeLoader.loadAnnotations(atlas);
        }
        if (request.showAnatomy() && anatomyVolume == null) {
            anatomyVolume = volumeLoader.loadTemplate(
                    atlas, annotationVolume);
        }
        final AtlasPlaneTilt tilt = request.tilt();
        return obliqueLoader.load(
                request.showAnatomy() ? anatomyVolume : annotationVolume,
                request.zeroBasedAnteriorPosteriorIndex(),
                tilt.sagittalDegrees(),
                tilt.horizontalDegrees());
    }

    /** Loads the grayscale atlas only for this match unless already requested for display. */
    public Optional<HalfSectionAtlasMatcher.Match> matchHalfSection(
            final float[] preview, final BinaryMask support) {
        return matchHalfSection(preview, support, Optional.empty());
    }

    public synchronized Optional<HalfSectionAtlasMatcher.Match> matchHalfSection(
            final float[] preview, final BinaryMask support,
            final Optional<SectionGeometry> concordantImageSide) {
        return new HalfSectionAtlasMatcher().match(preview, support,
                new java.util.function.IntFunction<HalfSectionAtlasMatcher.AtlasProfile>() {
                    private AtlasVolume matchVolume = anatomyVolume;

                    @Override
                    public HalfSectionAtlasMatcher.AtlasProfile apply(final int level) {
                        if (matchVolume == null) {
                            if (annotationVolume == null) {
                                annotationVolume = volumeLoader.loadAnnotations(atlas);
                            }
                            matchVolume = volumeLoader.loadTemplate(atlas, annotationVolume);
                        }
                        final AtlasCoronalPlane plane = obliqueLoader.load(matchVolume, level, 0, 0);
                        final int[] labels = plane.annotationId();
                        final boolean[] mask = new boolean[labels.length];
                        for (int i = 0; i < labels.length; i++) {
                            mask[i] = labels[i] != 0;
                        }
                        return new HalfSectionAtlasMatcher.AtlasProfile(
                                BinaryMask.fromBooleans(plane.width(), plane.height(), mask), plane.templateIntensity());
                    }
                }, concordantImageSide);
    }

    @Override
    public java.util.Optional<SelectedAtlasRegion>
            resolveExactAcronym(final String acronym) {
        return atlas.ontology().search(acronym, 20).stream()
                .filter(region -> region.acronym().equals(acronym))
                .findFirst()
                .map(this::selectedRegion);
    }

    @Override
    public java.util.List<SelectedAtlasRegion> search(
            final String query,
            final int maximumResults) {
        return atlas.ontology().search(query, maximumResults).stream()
                .map(this::selectedRegion).toList();
    }

    @Override
    public java.util.List<org.atlasalign.atlas.AtlasRegion> hierarchy() {
        return atlas.ontology().regions();
    }

    private SelectedAtlasRegion selectedRegion(
            final org.atlasalign.atlas.AtlasRegion region) {
        final java.util.Set<Integer> identifiers = new java.util.HashSet<>();
        identifiers.add(region.id());
        atlas.ontology().descendants(region.id()).forEach(
                child -> identifiers.add(child.id()));
        return new SelectedAtlasRegion(region.id(), region.acronym(),
                region.name(), identifiers);
    }
}
