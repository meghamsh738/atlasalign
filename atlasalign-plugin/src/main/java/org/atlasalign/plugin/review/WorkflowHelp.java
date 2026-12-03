package org.atlasalign.plugin.review;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GraphicsEnvironment;
import java.util.Map;
import java.util.prefs.Preferences;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JEditorPane;
import javax.swing.ImageIcon;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.SwingUtilities;

/** Small, offline, modeless tutorials; opening help never changes review state. */
public final class WorkflowHelp {
    private static final Preferences PREFERENCES = Preferences.userNodeForPackage(WorkflowHelp.class);
    private record Topic(String title, String body) { }
    private static final Map<String, Topic> TOPICS = Map.of(
            "outlining", new Topic("Outline a real section", "<ol><li>Choose Polygon or Freehand, then <b>Draw section outline</b>. Trace the tissue and leave debris outside. The cyan shading shows included tissue.</li><li>Use <b>Undo stroke</b> to correct the draft; <b>Finish outline</b> installs it as one Alignment Undo operation. Cancel leaves the previous outline.</li><li><b>Edit outline</b> moves its cyan handles. A manual outline is kept until you explicitly replace it.</li><li>In Border, select points along a tear and choose <b>Ignore damaged edge</b>. Those segments stop influencing the fit. Include selected points restores them.</li></ol><p>Section outlines guide alignment. Use anatomical ROIs and Cut out area to exclude internal gaps from exported masks.</p>"),
            "slide-marking", new Topic("Work through a slide", "<ol><li><b>Mark sections</b>: Find sections in current whole slide detects tissue when the slide project opens. Select a marker and choose Use this crop and align to preview its atlas border. Check the other markers whenever you need them. Add a rectangle or polygon, edit bounds, split a joined proposal, or remove debris; Undo restores marker edits. Accepted markers and manual edits are retained when suggestions are run again. You can also mark everything manually or import Fiji ROI Manager markers.</li><li><b>Review sections</b>: select a section, open it, then use Previous section, Next section or Return to slide. Each section keeps its own alignment, drafts, ROIs and checkpoint.</li><li>Apply a region/export preset to compatible sections. Presets share choices; each section still needs its own anatomical review.</li><li><b>Export selected</b>: select the sections you want. Review, save and export status are shown separately.</li></ol><p>Section markers define crops, not anatomical ROIs. Replacing a reviewed marker creates a new review and retains the previous checkpoint.</p>"),
            "regions", new Topic("Find an Allen region", "<ol><li>Type an acronym or name. Suggestions show the full name and parent path; exact matches rank first.</li><li>Use the arrow keys and Enter, or choose a result. Typing alone leaves the current guide unchanged.</li><li>Browse the hierarchy to distinguish a parent such as DG from its layers. Parent selections include descendants.</li><li>Use favourites and recent regions for repeated work. <b>Present on this slice</b> filters the list; turn it off to find regions absent from this plane.</li><li>Enable <b>Inspect regions</b>, hover to see a name, then click to choose that guide. Create from guide copies an independent editable ROI.</li></ol>"),
            "trimming", new Topic("Keep only the ROI portions you need", "<ol><li>Select the active ROI. <b>Remove selected piece(s)</b> targets a whole disconnected portion: click it, or select its dots with a rectangle.</li><li>Check the highlighted piece before applying. This can remove a lower DG fragment while keeping the other DG pieces.</li><li><b>Cut out area</b> subtracts a rectangle, polygon or freehand shape. It can make a hole, cut through an edge or split a connected ROI.</li><li>Apply commits one ROI Undo operation. Cancel keeps the ROI unchanged. Undo/Redo restores the exact previous shape.</li></ol><p>Finished ROI outlines stay solid. Hover reveals nearby handles; Select dots reveals all handles. Drag a handle, an edge, or the ROI interior to edit; Option/Alt-drag moves the whole ROI, including holes and separate pieces. These edits preserve exact vertices without automatic smoothing.</p><p>Only the active ROI changes. Pieces are determined from the resulting geometry, including earlier cuts and overlaps. Small fragments are never removed automatically. Use Delete ROI if you want to remove the whole ROI.</p>"),
            "ilastik", new Topic("Detect cells and marker signal", "<p><b>Input → Model → Preview / run → Review → Results / export.</b> The illustration uses a numeric test fixture, not biological detections.</p><ol><li>In Input, name the source channels and choose a 2D plane, existing projection, or true 3D Z range. Verify the pixel scale. A small registration preview is not cell-resolution input.</li><li>Keep <b>Individual cell counts</b> selected for counting. Model 1 finds stained pixels; model 2 gives detected objects separate identities. For stained area only choose <b>Marker-positive area</b>. Use <b>Train a model in ilastik</b> in Model to save an exact-pixel copy and instructions, then open the installed ilastik application. Add the copy in ilastik Data Selection; it is not loaded automatically. Training happens in ilastik. In <b>Pixel Classification</b>, label representative foreground, background and debris across several fields. Use the same channels, scale and preprocessing. Save the trained .ilp.</li><li>For individual objects, export probabilities and train <b>Object Classification (from prediction image)</b>. Check separation of touching cells; save this second .ilp. A connected Iba1 process network is not automatically one cell. Density Counting is a different workflow and is rejected here.</li><li>Choose the models in AtlasAlign, add training/image notes and confirm the input matches training. Preset and training actions stay below the scrolling form. <b>Advanced settings</b> holds the installed program, threshold, class filtering and resource limits. The setup check in Preview / run lists missing fields; actual model files and input compatibility are verified when you run. Save a preset to reuse these settings. Use <b>Preview field</b> to check a small area. Compare unseen annotated images from separate animals or acquisitions: record extra, missed, merged and split detections. Keep 2D and 3D presets compatible with their inputs.</li><li><b>Run selected ROIs</b> predicts their bounding area plus surrounding context, without rescaling. If it exceeds the memory budget, use a smaller analysis field. Objects retain unique identities through Z.</li><li>In Review, inspect each Z plane. When a matching object-class table is available, choose which categories count and preview the proposed changes. Apply the category proposal explicitly. Raw labels and scores remain recorded; manual corrections and boundary review stay under your control. Click a centre or table row, then Accept or Reject. Add missed centres or drag a centre; Undo reverses a correction. Review boundary objects explicitly.</li><li><b>Finish review → Export reviewed cell counts</b>, then choose an output folder. AtlasAlign saves regional CSV counts and exact ROI masks through its existing measurement service; progress and Cancel appear in Input &amp; measurements. The review is kept. Cancelling the folder choice keeps earlier displayed results too. Previews, signal-only results, unfinished review and changed inputs cannot export current cell counts. The accepted total shown above covers the prediction field; regional counts use only centres inside exact ROI masks, excluding holes and surrounding context. Raw intensities and denominators are retained. <b>Send review to Input</b> is the optional manual route. Positive marker area/volume is separate in marker-signal.csv.</li></ol><p><b>Several sections:</b> Add each current section to Batch with a compatible preset. Run the queue and review each saved prediction. Save queue preserves status. After reopening a queue, reopen each unfinished source and choose Add current section to reconnect it. Failed/cancelled entries can be retried.</p><p>Prediction and training are powered by ilastik, an independent open-source project. Original predictions and manual corrections are separate. Changing the input or anatomy requires a new reviewed result; a preview cannot supply full-ROI counts.</p>"),
            "cci", new Topic("Trace tissue and compare serial sections", "<p>The illustration uses known geometric fixtures to explain the controls; it is not an injury measurement.</p><ol><li>Use <b>Check cutting plane</b> to compare intact atlas landmarks and adjust level or cutting angles. Return to CCI and record Suitable, Uncertain or Not checked. A changed alignment makes the assessment stale; this never mathematically corrects tissue loss for an oblique cut. Record animal, section order, injured side and <b>hemisphere or cortex</b>. These compartments are measured separately. C/Z/T and source calibration are shown above.</li><li>Trace the opposite-side reference with Polygon or Rectangle, or use an existing ROI. Click two midline points, then <b>Generate / refresh mirror</b>. The original reference remains stored. Edit reflected outline changes only the reviewed estimate.</li><li>Trace the actual tissue on the injured side. Choose <b>Exclude area</b> to represent a hole. Mark sectioning tears, folds and unreadable areas as artifacts, separately from an optional visible cavity.</li><li>Review the pink missing-area shading and boundary quality. Check <b>Boundary reviewed</b>, then Measure current geometry. Geometry edits require another review. Drawing drafts survive tool changes and save/reopen; Undo restores committed geometry.</li><li>The signed paired difference compares original reference and observed tissue, with paired artifact exclusions. Missing area inside the reviewed mirror is a different geometric measurement. Negative differences stay negative.</li><li>For a series, save each workspace, then use <b>Serial sections</b> to add/import reviewed section records. Mark missing or unusable sections explicitly. Record increasing distance along the series, or enter an equal sampling interval. Optical Z and cut thickness are not this interval.</li><li>Check series coverage before calculating or exporting. One section has area only. Unknown positions, missing sections and incomplete coverage do not become a complete volume.</li></ol><p>The fluorescence stain must show the boundary and anatomy well enough to trace. These values describe geometry; they do not automatically establish tissue viability or correct swelling.</p>"),
            "analysis-series", new Topic("Combine reviewed regional measurements", "<ol><li>Complete prediction review and regional measurement for each section. Keep animal and section IDs consistent.</li><li><b>Add result folder</b> opens the saved regional analysis. The importer verifies source/job identity, artifact hashes and numerical agreement with regions.csv.</li><li>Rows group by animal, region name, side, input mode and model/channel recipe. Counts and measured areas or volumes are summed before calculating density; section densities are not averaged.</li><li>Check coverage and warnings. Unmeasured counts/calibration stay blank. Overlapping ROIs are independent rows and must not be added together. Section spacing does not extrapolate sampled cell counts to a whole brain.</li><li><b>Export summary</b> saves CSV and a source-record sidecar. <b>Open saved series</b> rechecks the original result folders before restoring the series.</li></ol><p>Use the CCI workspace for serial tissue-volume integration. Marker-signal fractions remain in each prediction's marker-signal.csv; this view combines reviewed object counts and tissue denominators.</p>"));

    private WorkflowHelp() { }

    public static JButton link(final Component owner, final String topic) {
        final JButton button = new JButton("Show me");
        button.setName("showMe-" + topic);
        button.setAlignmentX(Component.LEFT_ALIGNMENT);
        button.setToolTipText("Open the offline illustrated tutorial");
        button.addActionListener(event -> show(owner, topic));
        return button;
    }

    public static JPanel firstUseHint(final String topic, final String text) {
        final JPanel panel = new JPanel(new BorderLayout(4, 0));
        panel.setName("firstUse-" + topic);
        panel.setAlignmentX(Component.LEFT_ALIGNMENT);
        final JLabel label = new JLabel("<html><body style='width:220px'>" + text + "</body></html>");
        panel.add(label, BorderLayout.CENTER);
        final JButton dismiss = new JButton("×");
        dismiss.setToolTipText("Dismiss this hint; Show me remains available");
        dismiss.addActionListener(event -> {
            PREFERENCES.putBoolean("dismissed." + topic, true); panel.setVisible(false);
            if (panel.getParent() != null) panel.getParent().revalidate();
        });
        panel.add(dismiss, BorderLayout.EAST);
        panel.setVisible(!PREFERENCES.getBoolean("dismissed." + topic, false));
        return panel;
    }

    public static String html(final String topic) {
        final Topic content = TOPICS.get(topic);
        if (content == null) throw new IllegalArgumentException("Unknown help topic: " + topic);
        final var screenshot = WorkflowHelp.class.getResource("/org/atlasalign/plugin/help/" + topic + ".png");
        final String imageCredit = switch (topic) {
            case "regions", "trimming" -> "S40 tissue image by Bianca Ambrogina Silva, with Nicolas Chiaruttini / EPFL BIOP (Zenodo 4715656, CC BY 4.0). AtlasAlign adds the region overlays and interface.";
            default -> "This illustration uses a generated example.";
        };
        final String illustration = screenshot == null ? "" : "<p><a href='image:full'><img width='640' src='"
                + screenshot + "'></a></p><p><small>Click the image for a full-size view. " + imageCredit + "</small></p>";
        return "<html><body style='font-family:sans-serif;font-size:13px;margin:16px'><h1>" + content.title()
                + "</h1>" + illustration + content.body() + "<p>You can leave this guide open while working. Everything is available offline.</p></body></html>";
    }

    public static void show(final Component owner, final String topic) {
        final String html = html(topic);
        if (GraphicsEnvironment.isHeadless()) return;
        final JDialog dialog = new JDialog(SwingUtilities.getWindowAncestor(owner), TOPICS.get(topic).title());
        dialog.setModal(false); dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);
        final JEditorPane page = new JEditorPane("text/html", html); page.setEditable(false); page.setCaretPosition(0);
        page.addHyperlinkListener(event -> {
            if (event.getEventType() != javax.swing.event.HyperlinkEvent.EventType.ACTIVATED) return;
            final var screenshot = WorkflowHelp.class.getResource("/org/atlasalign/plugin/help/" + topic + ".png");
            if (screenshot == null) return;
            final JDialog enlarged = new JDialog(dialog, TOPICS.get(topic).title() + " — illustration");
            enlarged.setModal(false); enlarged.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);
            enlarged.add(new JScrollPane(new JLabel(new ImageIcon(screenshot))));
            enlarged.setSize(new Dimension(1000, 760)); enlarged.setLocationRelativeTo(dialog);
            enlarged.setVisible(true);
        });
        dialog.add(new JScrollPane(page), BorderLayout.CENTER);
        final JPanel footer = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        final JButton close = new JButton("Close guide"); close.addActionListener(event -> dialog.dispose());
        footer.add(close); dialog.add(footer, BorderLayout.SOUTH);
        dialog.setSize(new Dimension(720, 760)); dialog.setLocationRelativeTo(owner); dialog.setVisible(true);
    }
}
