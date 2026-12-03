# Analyze: input and regional measurements

This evaluation build includes regional measurements, local ilastik prediction
and review, serial summaries and direct CCI tracing. See [Cells, markers and CCI](DETECTION_CCI.md)
for the new tabs. Plaques, marker combinations, morphology and vessels remain
later milestones. Existing alignment and ROI exports remain available.

## Start from reviewed ROIs

1. Open the correct original image or series in Fiji, at suitable resolution.
   A small registration preview is insufficient for cell analysis. Check Image
   Properties against the acquisition metadata; AtlasAlign does not invent scale.
2. Align and draw/copy the anatomical ROIs. Keep the desired finished ROIs selected
   with **Include in export**. Each ROI is measured independently; overlapping
   ROIs are flagged and their counts must not be added together.
3. Choose **Analyze…** beside the review's **Project** menu. This opens a retained
   workspace for that section. Returning to alignment leaves its setup intact.
4. Choose **Single plane (2D)**, **Existing projection (2D)**, or **Raw Z stack (3D)**.
   Select source Z and T. A stack must contain at least two actual source planes.
   The projection option describes an already-open projection; it does not create
   one or infer cells through depth.
5. Select and name the source channels. **Move up/down** sets their output order.
   Names record your mapping; they do not establish biological marker identity.
6. For a stack, confirm the displayed Z spacing only after checking acquisition
   metadata. An unchecked/unknown Z spacing leaves physical volume and density
   unavailable while preserving voxel counts and raw intensities. ImageJ's default
   depth of 1 is not evidence of a measured optical interval. Optical Z step is
   separate from section thickness and spacing between serial sections.
7. Choose **Measure and prepare input…**, then an output folder. The percentage,
   stage and elapsed time remain visible; **Cancel calculation** leaves prior
   output intact. Each completed run gets a new folder.

Source pixels, source calibration, alignment and ROI geometry are read-only.
Each 2D ROI is extruded through the selected Z range. Explicit per-plane geometry
is supported by the saved-job contract; a per-Z anatomical editor is not yet part
of this UI. Inspect anatomy across depth before interpreting a volume.

## Read the results

The table reports mask pixels/voxels, physical area or volume when valid, and
optional object counts/densities. Select a row to highlight its mask in the map;
the map currently shows the first selected Z plane. It is an exact mask view,
not a segmentation prediction or anatomical acceptance check.

Without imported objects, counts and densities read **Not measured**, not zero.
A supplied empty object table means a measured zero. Raw intensity tables retain
zero-valued source samples, count nonfinite samples separately and flag saturated
8/16-bit samples. No thresholding, normalisation or background correction is
performed. Projection results remain 2D profiles/area, not true 3D cell counts.

**Save setup…** and **Open setup…** retain source identity, captured geometry,
channel order/names, input type, object coordinates and calibration evidence.
Reopened setups must match the source and section. After editing ROIs/alignment,
choose **Use current ROIs** before a new run. Results from older revisions remain
in their own folders and cannot silently replace current displayed results.

## Optional object-centre CSV

Use only reviewed, unique objects. This importer is deliberately not a parser for
ilastik class labels or an arbitrary detections table. The exact header is:

```csv
object_id,source_x,source_y,source_z
cell-001,120.5,88.0,2
```

X/Y/Z are zero-based source pixel/voxel-centre coordinates; Z=2 corresponds to
Fiji slice 3. The table must belong to the selected source time point; it has no
T column and is not automatically filtered by time. Use the local opened section
coordinates, not an unadjusted parent
whole-slide coordinate. Parent-crop offsets are recorded in the manifest. Each
unique ID is counted once per ROI when its nearest source pixel/voxel centre is
inside the exact mask. IDs must be nonblank and unique, and coordinates finite.
The header plus no data rows explicitly represents zero reviewed objects.

## Files and interpretation

Every `analysis-<job-id>` directory contains:

- `input.ome.tif`: unchanged source pixel values in a rectangular context crop,
  with selected channels and every requested Z plane at one T.
- `roi-001-mask.ome.tif`, etc.: exact 0/255 per-plane masks with source offsets
  and calibration. Holes, connected cuts and disconnected pieces are retained.
- `regions.csv`: counts, denominators, densities, overlap IDs and status.
- `raw-intensities.csv`: raw per-channel measurements within each exact mask.
- `object-centres.csv`: only when objects were supplied.
- `job.atlasalign-analysis.json`: readable captured setup with an integrity hash.
- `manifest.json`: source identity/calibration, C/Z/T mapping, ROI geometry,
  calibration evidence, software build, warnings, artifact hashes and separate
  loading, mask/calculation, intensity and writing timings.

A completed run verifies software/data handling. It does not grant anatomical
acceptance, establish marker specificity or validate cell detection. The complete
first analysis release still needs held-out biological detection validation and
manually reviewed real CCI injury series.
