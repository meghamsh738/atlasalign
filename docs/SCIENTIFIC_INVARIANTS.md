# Scientific invariants

These are release-blocking rules, not preferences.

## Source identity

Preview creation must not change:

- any source pixel bit pattern;
- width, height, channels, slices, or frames;
- bit depth;
- channel order or captured channel labels;
- the exact null/empty/text label state of every stack plane;
- pixel width, height, depth, units, or frame interval.

The intake service compares immutable pre/post snapshots and fails closed if
they differ.

## Source handling

- Never call mutating operations on the source `ImagePlus`, `ImageStack`,
  `ImageProcessor`, or `Calibration`.
- Never normalize source pixels.
- Never convert source bit depth.
- Never change source display range, lookup table, active channel, Z, or T.
- Allocate all preview buffers independently.

## Coordinate integrity

- All transforms name their source and destination spaces.
- Pixel coordinates refer to pixel centers.
- Preview dimensions may round independently, so X and Y effective scales are
  stored separately.
- A source → preview → source round trip must recover the starting coordinate
  within numerical tolerance.

## Export rules

- Atlas labels use nearest-neighbour sampling only.
- Default ROI and measurement output is in source space.
- Pixel values are indexed directly from the untouched source.
- Atlas-space/resampled exports require an explicit warning.
- Sessions record versions, checksums, transform history, and user acceptance.

## Independent manual ROIs and current local warp

- Finished manual geometry is export eligibility, not scientific acceptance.
  Atlas acceptance remains separate; manual ROI anatomy is not automatically
  validated or promoted by copying a guide.
- Guide provenance records atlas identity, AP index, and alignment revision.
  Later alignment edits must not silently move an independently edited ROI.
- New constrained Border and subsequent Interior fits use the recorded
  `FLEXIBLE_NONFOLDING` policy. Compression, stretch, anisotropy and displacement
  beyond the historic limits are reported as warnings. Finite coordinates,
  nondegenerate positive-area triangles, nonoverlap, consistent constraints and
  inverse accuracy remain mandatory. Internal continuation may advance a large
  request through valid intermediate meshes; only the complete result can leave
  the solver or be installed. Legacy meshes retain `LEGACY_BOUNDED` validation.
- Included Border points are exact constraints in every fit mode. The default
  origin-aware mode and strict `CURRENT_BORDER` mode reach the chosen smooth curve
  between dots within 0.5 preview pixels. Explicit `PRACTICAL_BORDER` uses the same
  smooth current-border curve and accepts up to 2 preview pixels of residual only
  between included dots, avoiding costly refinements for small detector-detail
  differences. The 2-pixel allowance does not relax endpoint placement, positivity,
  nonoverlap, inverse accuracy, locality, protected-core preservation, gap handling,
  or retained-edge checks. Automatic no-op rejection keeps its existing 0.5-pixel
  endpoint-gap gate. Manual endpoints override detection; ignored/deleted points
  release both adjacent intervals. Disconnected pieces and the anatomical seam must
  never be joined by invented arcs.
- A new strict Border fit may change the selected side only near its true
  exterior. One immutable source-space band is set from the original request's
  exterior arcs, and the original installed mapping is retained on every mesh
  triangle wholly outside that band. A triangle crossing the band is a transition
  cell; its influence may extend beyond the nominal band by that cell's size.
  The band and original mapping do not advance with endpoint guides, refinement,
  sliding correspondence, topology retries, continuation or retained-edge work.
  If the complete requested Border cannot fit while keeping the deep interior,
  reject the request. This restriction does not change Interior fitting or
  restoration of saved legacy meshes.
- Interior edits retain the complete installed exterior, including lower
  concavities and disconnected arcs, within 1e-6 preview pixels. If Border was
  skipped, the current exterior placement is retained. Each path is recovered
  as mesh edges and audited at crossings of both the old and new meshes;
  separate paths never acquire connections across gaps. A dragged or explicitly
  pinned Interior point anchors its assigned destination; untouched grid handles
  follow the field. Pin/release and adding handles without a move preserve geometry.
  The opposite side and joined seam stay fixed. Global landmark fits and Advanced
  clearing cannot replace this boundary; intentional global clearing is in Setup.
- Explicit Interior entry prepares missing grids on every supported side. Saved
  grids and authored dots retain their identities, positions and pins. Reopening
  alone never creates or replaces a grid. Density changes preserve authored dots
  and commit both sides together or preserve the complete previous state.
- Preview and Apply use the same validated field. A rejected full request must not
  install a shortened move or claim that a requested target was reached.
- Stored legacy meshes are restored exactly, without fitting them with a new solver.
  New solved meshes, validation policy, anchor/release metadata and algorithm
  identity are included in integrity hashes and restored by coefficients.
- Project v2 persists pending Border requests on both sides, including immutable
  source baselines, identities, explicit manual targets and exclusions. Reopened
  drafts require recalculation before Apply; a saved preview is not accepted work.
- Export names must preserve distinct ROI identities after sanitization, with
  collision preflight before writing and atomic publication after source checks.

## Automatic manual-review placement and exterior topology

- Setup Auto-fit is manual geometric assistance. Its overlap/residual never
  upgrades automatic confidence or establishes anatomical correctness. The
  current AP, tilt and confirmed reflection remain fixed while it optimizes.
- Full/Half global fitting preserves anatomical assignments; Disjoined fitting
  retains distinct side assignments and rejects overlapping fitted pieces.
- Strict Border traces the external boundary of the complete atlas union before
  splitting by anatomical side. Real exposed cleft banks and ventral concavities
  remain eligible. Internal holes and artificial hemisphere closing chords are
  excluded; separate arcs are never joined across empty space. The coarse Match
  tool retains its separate midline-cleft exclusion policy.
- Automatic snapping respects the joined anatomical side domain, so opposing
  exposed endpoints cannot both snap to the same cyan position across the seam.
- In a joined Full section, a small reversal or coincidence of opposing targets
  at the midline may be corrected on the local tissue outline. The preview
  discloses the change and requires Apply, including when Snap initiated it.
  The previous draft retains the original targets and their edit identities.
- First Border entry prepares all supported sides. Apply remains explicit and
  atomic. A point edit on either side invalidates the entire calculated preview.
  Navigation resumes an authored draft without recalculating it; changed legacy
  exterior coverage is updated before a new calculation.
- Project v3 persists placement policy, exterior arcs and match-to-arc identity.
  Migration authenticates old bytes before adding metadata; legacy placement,
  controls and installed mesh coefficients remain exact. Reopening alone never
  fits the atlas or applies a calculated Border preview.

- In Half mode a confident image-side estimate can position the atlas and
  preview its outer rim. The reviewer confirms anatomical laterality before
  accepting a half. Reflection changes the suggested atlas side.
- Two substantial lateral pieces can receive independent left and right
  placements. A disconnected fragment or a tear alone is insufficient.
- For two vertically separated bilateral posterior pieces, the verified
  cerebellum and brainstem labels can guide separate placements on the
  selected plane. The saved transform maps atlas regions in both directions.
  The editable tissue outline controls clipping in the gap. This initial fit
  can be undone and still needs anatomical review.
