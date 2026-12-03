# Cells, markers and CCI

Open a section, choose **Analyze…**, and use the tab for the task. The alignment,
source image and anatomical ROIs stay intact. **Show me** opens an offline guide
that can stay open beside the workspace. This is an evaluation build; software
checks do not establish biological detection accuracy.

## Detect and review objects

1. In guided **Input**, check the shared **Input & measurements** source, channel
   meanings, time point, plane or true Z range, current ROIs and calibration.
   **Edit input and ROIs** opens those shared controls. A small registration
   preview is not suitable for cell measurements.
2. In **Model**, leave **Individual cell counts** selected for cell counting.
   Choose two saved `.ilp` files: **signal model 1 (Pixel Classification)** finds
   stained pixels; **cell model 2 (Object Classification from Pixel Prediction
   Map)** gives detected objects their own identities. Check merged or touching
   cells during review; an identity is not proof of a correct cell boundary.
   For stained area instead of cells, choose **Marker-positive area**; only
   model 1 is required. Opening an older signal-only preset selects this area
   workflow automatically. Changing the goal does not edit either model or
   change the source, channels, calibration or saved preset binding.

   Add training/image notes and confirm that the models match the input. Save
   a preset to reuse the model paths and settings. **Advanced settings** holds
   the installed ilastik program, positive class/threshold, optional category
   filtering and memory/CPU limits. Resource changes do not change the preset's
   acquisition binding. **Train a model in ilastik** writes a separate `.npy`
   copy plus a manifest and
   `README.txt` with axes, source channels and marker names. The source pixels
   stay read-only. Training runs in the installed ilastik desktop app; AtlasAlign
   does not bundle a runtime or train inside the plugin. When making an object
   classifier, configure its CSV object-table export in ilastik's GUI and save
   the project. Existing models without that saved table remain usable for manual
   object review.
3. In **Preview / run**, the setup check lists missing fields and the next action.
   Filled fields are not model validation: the files, workflow types and captured
   input compatibility are checked again when you run. **Choose preview area**
   opens the image: zoom in and drag a rectangle, then choose **Use area**.
   **Pan** moves the view; switch it off to draw. A test field can be up to
   256 × 256 original pixels. **Reset to centre** returns to the default field.
   **Preview field** runs the chosen field (or the central field if none is
   chosen). If the input or ROIs change, choose the field again or reset it.
   The rectangle does not edit anatomical ROIs. **Run selected ROIs** analyzes the
   bounding field and context around the captured ROIs. The field must fit the
   preset memory budget. There is no silent downsampling or independently tiled
   counting.
4. In **Review**, inspect the Z planes. Cyan shows positive signal, white shows
   object boundaries, and numbered centres represent unique objects. Predicted
   classes and raw class scores are shown beside each identity. The scores are
   model outputs, not calibrated confidence. Select cell categories explicitly
   if using the optional category proposal: it accepts selected classes and
   rejects other known classes only for unreviewed interior objects. Existing
   human decisions stay intact; boundary and unknown objects remain unreviewed.
   Scroll or use **− / +** to zoom; **Fit** shows the complete prediction field.
   Use **Pan**, hold Space, or drag with the middle mouse button to move the view.
   Switch Pan off to drag a cell centre. **Add missing centre** inserts a centre
   at the clicked location on the displayed depth plane. Zooming, panning and
   selecting a preview field do not change pixels, ROI geometry or exported masks.
   Sideways movement keeps a 3D centre's original depth, including fractional depth.
   Accept/Reject objects manually, add missed centres or drag a centre. Undo/Redo
   reverses manual and category changes. A saved category preset is bound to the
   object-model hash; older presets and review records remain separate.
5. **Finish review** advances to **Results / export**. Choose **Export reviewed
   cell counts**, then an output folder. AtlasAlign uses its existing regional
   measurement service to save `regions.csv`, `object-centres.csv`, exact ROI
   masks, the image input and a provenance manifest. Progress, elapsed time and
   Cancel are shown under **Input & measurements** while it saves. Finishing
   review by itself never exports or accepts anatomy.

   The accepted total on the detection screen covers the prediction field.
   Regional counts include only accepted centres inside each exact ROI mask;
   centres in holes or surrounding context do not count. Export stays unavailable
   for small previews, signal-only predictions, unfinished review or changed
   inputs/ROIs/alignment. Cancelling the folder choice keeps the review and the
   existing shared measurement results. **Send review to Input** remains available
   for the manual measurement route; **Open regional results** shows the shared
   measurement screen. Marker-positive area stays separate in `marker-signal.csv`
   in the prediction folder.

An object has one ID across the selected 3D stack; it is assigned by its centroid.
Class labels alone are not object identities. Overlapping custom or parent ROIs
are reported independently and must not be blindly summed. A prediction made for
old inputs stays in its own folder; it cannot silently replace newer work.

Without an object model, the output is positive marker area/volume and fraction,
not cell counts. Find this in **marker-signal.csv** inside the prediction folder.
Raw per-channel intensity measurements remain in the regional analysis output.
More detailed positive-signal intensity and marker-combination recipes are later
work. Predictions are not automatically scientifically accepted.

### Train and check a model

Use the prepared copy's `README.txt` to set the NPY axes and preserve the listed
channel order. In ilastik, label representative foreground, background and
debris in Pixel Classification. Include different fields, animals and acquisition
conditions. Save the trained `.ilp`. If individual objects are needed, export
probabilities and train Object Classification **from prediction image**. Check
touching-object separation, enable object-table CSV export in the GUI and save
that second `.ilp`.

Compare unseen, manually annotated images with the returned objects. Record extra
detections, misses, merged objects, split objects and count bias. Keep training and
validation animals/acquisitions separate where possible. Establish acceptable
error for the intended experiment rather than assuming a universal model.

For Iba1, a connected network of labelled processes is not automatically one cell.
Use a reviewed soma- or nucleus-associated recipe where suitable. The recent
**Cell Density Counting** model estimates density/totals and is not compatible
with this individual-object pipeline; it is rejected before inference. Do not
rename that workflow or substitute class predictions for identities.

Official references: [Pixel Classification](https://www.ilastik.org/documentation/pixelclassification/pixelclassification),
[Object Classification](https://www.ilastik.org/documentation/objects/objects),
[headless prediction and object-table export](https://www.ilastik.org/documentation/basics/headless).

## Several sections

Set each opened section's inputs and compatible model, then **Batch → Add current
section**. **Run queued sections** writes a separate prediction and status per
section. Review each returned result before using its objects.

**Save queue** stores captured settings and progress. After reopening a queue,
unfinished entries wait for their source: reopen that exact source/section and
choose **Add current section** to reconnect it. Failed or cancelled entries can
be retried. Completed outputs stay available. Large image files are not embedded
inside a saved queue.

After regional measurements, use **Serial summaries → Add result folder**. The
importer verifies the saved job, artifacts and numerical agreement with its CSV.
Rows group by animal, region, side, input mode and channel/model recipe. Counts
and measured denominators are summed before calculating density. Missing values
remain unavailable, and sampled counts are not extrapolated to a whole brain.
Export writes a CSV plus its source-record sidecar; reopening rechecks the inputs.

## CCI: trace the current section

CCI tracing works without a classifier or accepted atlas alignment.

1. Record animal, section order and injured side. Choose **Hemisphere** or
   **Cortex**; keep these compartments separate.
2. Use an existing ROI as the opposite-side reference, or draw it with Polygon
   or Rectangle. Add two midline points and **Generate / refresh mirror**.
3. Use **Edit reflected outline** to adjust the estimated boundary. The original
   reference and generated mirror are retained separately from the edited shape.
4. Trace the actual injured-side tissue. **Exclude area** adds holes. Mark tears,
   folds or unreadable tissue as artifacts; keep an optional visible cavity
   separate. An artifact must not silently become biological tissue loss.
5. Check the pink missing-area shading. Record boundary quality, check **Boundary
   reviewed**, then **Measure current geometry**. Edits invalidate that review.
   Undo, Cancel drawing and save/reopen preserve explicit geometry and drafts.

The **signed paired difference** compares the original reference with observed
tissue after paired artifact exclusion. **Missing inside mirror** measures the
gap within the reviewed reflected outline. These are different geometric
quantities; negative differences stay negative. Neither is automatically a tissue
viability measurement or a correction for swelling.

## CCI: combine sections

Save each section workspace and add/import it under **Serial sections**. Mark
missing or unusable sections explicitly. Record increasing distance along the
series or choose an equal sampled-section interval. The sampled interval,
cut-section thickness and optical Z step are separate fields.

- Equal spacing uses interval × sum of sampled areas, with the displayed endpoint
  convention.
- Variable positions use trapezoids only between adjacent measured sections.
- Missing sections, unknown positions and incomplete coverage do not become a
  complete volume. A single section yields area only.

Review coverage before exporting. Sections from different animals, sides or
compartments are not silently combined. Source images and calibrations are read
only; all traces remain in exact source coordinates.

## Installation and current limits

Requires Fiji/Java 17+, Fiji's JHDF5 support and a separately installed local
ilastik executable. The tested executable is macOS arm64 ilastik 1.4.2. Models are
fingerprinted; read-only copies and output overrides keep job exports together.
Unsupported model workflows fail before process launch. Cancellation and timeout
stop only the owned prediction process and its descendants.

Engineering checks include real calibrated 2D and 32-plane inputs, known geometry
and synthetic trained models. Representative held-out annotations and a reviewed
CCI injury series with section positions are still needed for biological
validation. The guide illustrations are software fixtures, not experimental
results. Keep original images and trained models outside the plugin repository.
