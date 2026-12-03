# Section review and ROI export

These instructions apply to the development source. [Find the released Fiji download and its guide.](INSTALLATION.md)

Install the plugin and finish **Atlas Setup** first. For real work open your
original image in Fiji. The review intake lets you choose the structural channel,
optical Z and time point explicitly.
The raw crop preserves source intensities and calibration. Crop and mask coordinates start at the crop origin, recorded as an offset in the manifest. The source-coordinate ROI can be reopened on the original image.

For a redistributable UI demonstration, open `demo/synthetic-slide.ijm` in Fiji's
Script Editor and run it as an ImageJ macro. It creates three synthetic ovals
in a new 16-bit image. The macro is original project code under MIT. It is a
navigation fixture, **not anatomical microscopy and not an alignment benchmark**.
Save this new image if you want to demonstrate later project resumption.

## Single section

Choose **Plugins → AtlasAlign Lite → Review Atlas Alignment**. Keep optional
DeepSlice disabled for a manual demonstration. Set the starting plane, review
orientation and tissue crop, then align the atlas using the guided controls.
Follow **Open → Align → ROIs → Export**. Align contains **Outline & plane**, **Border**
and **Interior**. Specialist fitting tools are under **Advanced**. The footer's
Undo/Redo follows the current alignment or ROI editor. **Show me** opens an
illustrated offline guide and leaves the review usable beside it.
Choose **Move**, **Rotate** or **Scale** in Setup; proportions start locked.
Expand **Numeric adjustments** for exact source-pixel translations, angles or
percentage scales. Canvas arrow keys move the atlas by one source pixel;
Shift-arrows move it by ten. Page Up/Page Down change the atlas level.

Before fitting, use **Suggest outline**, **Draw section outline** or **Edit outline**
in Align. Choose Polygon or Freehand and trace the tissue, leaving debris outside.
The cyan shading previews the included tissue. **Finish outline** installs the
outline in one undoable edit; **Undo stroke** corrects the unfinished draft and
**Cancel drawing** keeps the previous outline. Changing steps preserves the draft.
A manual outline is not replaced by an automatic suggestion without an explicit
replacement choice. Section outlines guide alignment; anatomical ROIs determine
which source pixels are exported.

**Auto-fit to section** fits the current
atlas plane to the detected cyan outline or your completed section polygon. It
can rotate, stretch and skew the atlas while keeping the selected AP, tilt and
Direct/Reflected setting. Plane and outline changes refit until you adjust
placement manually; **Auto-fit to section** enables fitting again. An applied
warp must be undone or cleared before a global refit. Opening a saved project
preserves its placement.

The first visit to **Border** places generated targets on cyan and calculates a
preview across all supported sides, including the exposed lower rim. Inspect the
green result and choose **Apply warp** to install it. **Preview warp** recalculates
after manual point edits. Editing either side makes the combined preview outdated.
**Snap & apply now** is the explicit action that calculates and
applies together. Manual targets and ignored/deleted points are preserved.
For a torn or unreliable edge, rectangle-select its dots and choose **Ignore
damaged edge**. Those segments are excluded from fitting; **Include selected
points** restores them. Returning to Border keeps the existing points and draft.
An upstream change marks a dependent preview **Needs recalculation**, while the
last valid installed alignment stays visible until a new result is validated.

**Interior** opens with 24 dots on each supported side. Existing edited grids are
kept when you return or reopen a project. Drag a dot on either side to adjust the
atlas inside the locked outer border. Each successful move is already applied;
**Alignment Undo** reverses it. A yellow requested-position marker means the requested
move has not been installed. **Continue to ROIs** keeps your completed edits.
Choose **Add dot**, then click inside either atlas side. **Cancel add** or Escape
leaves the grid unchanged. During a calculation, the status and **Cancel
calculation** appear in the Interior panel; canceling keeps the installed result.
**Dots per side** and **Update dots both sides** change the grid while retaining
manually positioned and pinned dots. **Advanced** holds pin/release and landmark
tools; global landmark fitting is unavailable while the outer border is locked.

Text fields keep their normal editing keys. **Draw ROIs** exposes guide-copy,
polygon, freehand and Fiji ROI Manager import tools.
The Allen browser searches every verified region by acronym or name, with ranked
suggestions, official colours and parent paths. Choose a suggestion with Enter or
a click; typing alone does not change the guide. Favourites, recent regions and
**Present on slice** make repeated work quicker. **Inspect regions** links canvas
inspection to the browser. A parent selection includes its descendants.

Finished ROIs use solid outlines. Hover near an outline to reveal nearby handles.
Drag a handle to move that vertex, or drag an edge to move its two endpoints.
Drag inside the active ROI to move the whole ROI, including all its pieces and
holes; **Option/Alt-drag** also moves the whole ROI when a thin shape leaves little
room between its edges. Each completed drag is one **ROI Undo** operation.
**Select dots** retains rectangle selection and group movement. Shift-click an
edge to insert a vertex; right-click a handle to remove that vertex. These actions
edit exact coordinates: display changes never smooth anatomy or change masks.

To trim an active ROI, choose **Remove selected pieces** and click a disconnected
piece or rectangle-select its dots. Review the complete highlighted piece, then
**Apply trim**. This can remove a lower DG fragment independently of the other
pieces. **Cut out area** subtracts a rectangle, polygon or freehand shape, including
holes and cuts through an edge. Apply is one **ROI Undo** operation; Cancel changes
nothing. A trim that would erase the whole ROI is refused; use **Delete selected**
for that deliberate action. Small fragments are never removed automatically.

Copied/drawn ROIs remain independent when the atlas changes. A guide-change notice
asks you to check the anatomy; it does not silently move or replace those ROIs.
Confirm the anatomical alignment before acceptance. Select atlas regions and
review the resulting source-space polygons before export.

The synthetic ovals have no anatomical ground truth: do not accept them as a
scientifically valid atlas match. Use an appropriate real image for anatomical
validation, with the required dataset permissions.

## Whole slide or batch

1. Choose **Batch / Whole-Slide Review**. You can import section markers from Fiji
   ROI Manager, then add rectangles or polygons in **Mark sections**. Markers
   define review crops, not anatomical ROIs.
2. The Whole slide view and list share section numbers. Click either to select;
   use Shift/Command/Ctrl to select several queue items. **Review selected** opens
   the chosen review. Hover shows a section's full name; Fit shows the full slide.
3. Use **Previous section**, **Next section** and **Return to slide**. The review
   shows its section number and retains its own drafts, alignment and ROIs.
4. Save a region/export preset and apply it to compatible pending sections.
   Registration C/Z/T, export channels and region choices can be shared. Existing
   reviews remain intact; every section still needs its own anatomical review.
5. Complete section checkpoints save automatically inside the batch project
   folder. Alignment, ROI, save and export status remain separate. **Mark replacement
   bounds** creates a fresh linked review and retains the previous checkpoint.
6. **Export selected** exports only the selected reviewed sections. To resume,
   reopen the original sources and choose **Resume Batch Project**. Keep sources,
   the batch project and section checkpoints together. Older multidimensional
   drafts require an explicit C/Z/T choice; migration preserves the original.

Exports may include source-space image crops, binary masks, ROI ZIP and an
integrity manifest. Review changes clear acceptance. Local atlas-contour
refinement is optional and does not alter source pixels or automatically certify
an alignment. No author branding is written into export products.

## Channels, image scope and export

Each review pins registration to one channel and optical Z/time point. The View
bar can show a single channel or a composite, with independent colors, visibility
and contrast. These affect copied previews only. Inspecting another Z/time point
hides anatomical overlays and blocks editing; **Return to review plane** restores
the pinned plane. **New registration** saves the current single-section project
before opening a separate manual review with fresh alignment and ROIs.

Export defaults to all source channels at the pinned Z/time point. Choose channels
explicitly in the export controls; composite visibility does not choose exports.
The confirmation shows ROI names, channels, Z/time, destination and matching
source/outline/mask previews. Images retain native bit depth, channel order and
pixel values. Use the binary mask for quantitative measurements: zero-filled
pixels outside an ROI must not be included in its intensity statistics.

Initial multidimensional support covers verified in-memory OME-TIFF and ImageJ
TIFF hyperstacks. Vendor formats, projections, cross-plane ROI propagation and
large virtual-stack optimization are not part of this development version.

## Save and reopen a review

Use **Project → Save project** to create a `.atlasalign.json` project. After that first save,
committed changes are atomically checkpointed after a one-second pause. Check the
save status before disconnecting a drive. **Save as** writes another project;
**Open project** is available in the Project menu and Fiji's AtlasAlign menu.

The reliable-editing build saves project format 4, including automatic/manual
placement, unfinished section outlines, Border points and exterior arcs, stage
selections, browser preferences and trim drafts. Reopened Border drafts require a
fresh preview before Apply. Earlier projects retain saved preferences and geometry;
an authenticated byte-for-byte migration copy is retained before updating a file.
New projects show full internal atlas boundaries by default.

Projects reference the source image and verified atlas cache rather than embedding
them. Reopening verifies source pixels/metadata and atlas identity, restores the
stored alignment, display settings, workflow position and unfinished ROI drafts,
and requires renewed atlas acceptance. Previous acceptance remains in the audit
history. Initialization and DeepSlice are not rerun. Undo history, pending drag
previews and running computations are not saved. Closing unsaved work offers save,
discard, or return to review.

## Regional measurements (evaluation foundation)

Use **Analyze…** beside **Project** after finishing your anatomical ROIs.
See [Analyze: input and regional measurements](ANALYSIS.md) for calibrated 2D/3D
inputs, channel mapping, exact masks and explicit unmeasured counts. Automated
cell detection and serial/CCI analysis are not in this foundation milestone.
