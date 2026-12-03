# Sections, cutting plane and ilastik

AtlasAlign keeps three connected workspaces: the slide queue organizes sections,
the individual review aligns the atlas and edits ROIs, and **Analyze…** uses those
ROIs for measurements. Source images remain unchanged.

## Suggest sections, then inspect

1. Open the intended slide series in Fiji and choose **Batch / Whole-Slide Review**.
   A slide project can start without ROI Manager markers.
2. Choose the source channel, bright or dark tissue, and minimum area. Click
   **Suggest sections**. These settings are remembered for that source.
3. Inspect every numbered **P** proposal. Suggestions use thresholding and
   connected components; they can miss faint pieces, merge touching sections or
   include debris. Their reading order is not physical serial order or animal ID.
4. Add a missing piece with **Mark rectangle** or **Mark polygon**. Use **Edit
   selected marker**, **Split by drawn line**, or **Remove selected marker(s)**.
   Inspect a split preview before committing it. Marker Undo/Redo restores the
   whole operation.
5. Select the corrected proposals and click **Accept selected proposals**. They
   become **S** section markers. Open a section to align it and draw anatomical
   ROIs. Accepting a marker does not accept its anatomical alignment.

Section markers define review crops. Anatomical ROIs define exported tissue.
An already-reviewed crop is protected: **Mark replacement bounds…** creates a
replacement review and retains the previous review. New suggestions do not
overwrite accepted sections.

## Check the cutting plane before comparing sides

The two angle controls select an oblique plane through the 3D atlas. **Left–right
cutting tilt** and **Top–bottom cutting tilt** accept 0.1-degree adjustments. They
are separate from rotating the two-dimensional atlas overlay.

From **Analyze… → CCI tissue loss**, choose **Check cutting plane…**. The alignment
window shows landmark guidance for the corpus callosum, hippocampus and anterior
commissure. Compare intact structures, then adjust the atlas level and angles.
Use more than one landmark; injury or missing tissue can resemble a plane mismatch.
**Return to CCI** preserves the traces and returns to the prior review step.

Record **Suitable for comparison** or **Uncertain**, with notes. The assessment
is saved with the source, atlas, level, angles and alignment revision. A subsequent
alignment change makes the assessment stale and asks for review. A changed shared
input scope blocks calculation on the old traces until the original settings are
restored or a separate analysis is opened. CSVs retain the assessment context.

This is a guided comparability check, not a numerical tilt correction for tissue
loss. It neither resamples the source nor changes the CCI area formulas. The
existing optional local DeepSlice route can suggest a starting plane; that estimate
still needs manual review. See [QuickNII's angle guide](https://quicknii.readthedocs.io/en/latest/angles.html)
and the [DeepSlice project](https://github.com/PolarBean/DeepSlice).

## Use the guided ilastik route

Open **Analyze… → Cells & markers · ilastik**:

1. **Input**: check source, channels, Z/T, ROIs and calibration. **Edit input and
   ROIs…** returns to the shared input controls.
2. **Model**: choose **Individual cell counts** and both compatible saved models:
   Pixel Classification finds stained pixels; Object Classification from Pixel
   Prediction Map supplies object identities. **Marker-positive area** is the
   signal-only alternative. Program paths, thresholds, category filtering and
   resource limits are under **Advanced settings**.
   For training, **Train a model in ilastik…** writes
   a copy and README, then opens the separate application. Add the stated NPY
   file through ilastik's Data Selection; label, train and save there. Select
   the resulting `.ilp` back in AtlasAlign. A Density Counting project cannot
   supply individual objects for this review route.
3. **Preview / run**: read the setup check and fill any missing fields. Model
   files/types and input compatibility are verified when you run. Test the small
   central preview, then run selected ROIs into a new output folder. Back and
   Next navigate; neither starts inference.
4. **Review**: inspect candidate objects, accept/reject errors, add missing
   centres and use Undo. Boundary objects need individual attention. Raw
   predictions and corrections remain separate.
5. **Results / export**: finish review, choose **Export reviewed cell counts**,
   then an output folder. The existing regional measurement service saves counts,
   exact masks and CSV tables. A preview, a signal-only result or a saved
   correction file alone is not a regional count export. Cancelling the folder
   choice keeps the review and previous shared results. **Send review to Input**
   retains the manual route. Marker-area measurements can be expanded separately.

Optional category filtering requires a compatible ilastik class table whose
time/object IDs match the instance image. Select categories to preview, then
explicitly apply to still-unreviewed interior objects. Earlier manual decisions,
manual additions, unknown labels and boundary objects remain untouched. Undo
reverses the application as one action. Invalid/unmatched class tables disable
category automation while preserving raw detections for manual review.

ilastik performs training and inference; AtlasAlign provides input preparation,
workflow integration, review and measurement export. No cloud service is required.
Credit and documentation: [ilastik](https://www.ilastik.org/),
[Pixel Classification](https://www.ilastik.org/documentation/pixelclassification/pixelclassification),
[Object Classification](https://www.ilastik.org/documentation/objects/objects).

Successful software checks do not establish detector accuracy. Validate a recipe
on independently labelled images with matching acquisition conditions before
using its counts in a study.
