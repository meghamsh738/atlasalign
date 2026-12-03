package org.atlasalign.plugin.review;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import javax.swing.*;
import org.atlasalign.application.DisplaySettings;
import org.atlasalign.core.SourceImageMetadata;

/** Explicit view C/Z/T and display-only per-channel color/contrast controls. */
public final class ChannelDisplayPanel extends JPanel implements AutoCloseable {
    static final int INTENSITY_SLIDER_MAX = 1_000;

    /** Maps an arbitrary finite intensity domain to a stable, usable slider. */
    record IntensityScale(double lower, double upper) {
        IntensityScale {
            if (!Double.isFinite(lower) || !Double.isFinite(upper)
                    || !(upper > lower)) {
                throw new IllegalArgumentException(
                        "Intensity slider limits must be finite and increasing");
            }
        }

        int sliderValue(final double intensity) {
            if (!Double.isFinite(intensity)) {
                throw new IllegalArgumentException(
                        "Intensity slider value must be finite");
            }
            final double fraction = Math.max(0,
                    Math.min(1, (intensity - lower) / (upper - lower)));
            return (int) Math.round(fraction * INTENSITY_SLIDER_MAX);
        }

        double intensity(final int sliderValue) {
            final int bounded = Math.max(0,
                    Math.min(INTENSITY_SLIDER_MAX, sliderValue));
            return lower + (upper - lower) * bounded
                    / INTENSITY_SLIDER_MAX;
        }
    }

    /** One channel's display-only controls in the Colors / contrast dialog. */
    static final class ChannelControls {
        private final DisplaySettings.Channel original;
        private final IntensityScale intensityScale;
        private final JCheckBox visible;
        private final JCheckBox automatic;
        private final JSlider color;
        private final JLabel colorLabel;
        private final JSlider minimumSlider;
        private final JSlider maximumSlider;
        private final JSpinner minimum;
        private final JSpinner maximum;
        private final JLabel minimumLabel;
        private final JLabel maximumLabel;
        private boolean syncing;

        ChannelControls(final DisplaySettings.Channel original,
                final PreviewDisplayWindow automaticWindow,
                final int bitDepth) {
            this.original = original;
            final double initialMinimum = automaticWindow != null
                    && original.automaticContrast()
                    ? automaticWindow.lower() : original.minimum();
            final double initialMaximum = automaticWindow != null
                    && original.automaticContrast()
                    ? Math.max((double) automaticWindow.lower()
                            + automaticWindow.range(),
                            Math.nextUp((double) automaticWindow.lower()))
                    : original.maximum();
            intensityScale = intensityScale(original, automaticWindow,
                    bitDepth);
            visible = new JCheckBox("Visible", original.visible());
            visible.setName("displayVisibleC" + original.index());
            automatic = new JCheckBox("Auto", original.automaticContrast());
            automatic.setName("displayAutomaticContrastC"
                    + original.index());
            color = new JSlider(0, DisplaySettings.Lut.values().length - 1,
                    original.lut().ordinal());
            color.setName("displayColorSliderC" + original.index());
            color.setSnapToTicks(true);
            color.setPaintTicks(true);
            color.setMajorTickSpacing(1);
            color.setPreferredSize(new Dimension(150, 32));
            color.setToolTipText("Display LUT for channel C"
                    + original.index());
            colorLabel = new JLabel();
            colorLabel.setHorizontalAlignment(SwingConstants.CENTER);
            colorLabel.setPreferredSize(new Dimension(86, 24));
            colorLabel.setOpaque(true);
            colorLabel.setToolTipText("Display LUT; source pixels stay unchanged");
            int initialMinimumSlider = intensityScale
                    .sliderValue(initialMinimum);
            int initialMaximumSlider = intensityScale
                    .sliderValue(initialMaximum);
            // A narrow configured range (for example the default 0–1
            // settings on a 16-bit plane) can round to the same normalized
            // slider tick. Preserve the ordered numeric values and reserve
            // one adjacent tick for a future drag.
            if (initialMaximumSlider <= initialMinimumSlider) {
                initialMinimumSlider = Math.min(initialMinimumSlider,
                        INTENSITY_SLIDER_MAX - 1);
                initialMaximumSlider = initialMinimumSlider + 1;
            }
            minimumSlider = new JSlider(0, INTENSITY_SLIDER_MAX,
                    initialMinimumSlider);
            maximumSlider = new JSlider(0, INTENSITY_SLIDER_MAX,
                    initialMaximumSlider);
            minimumSlider.setName("displayMinimumSliderC"
                    + original.index());
            maximumSlider.setName("displayMaximumSliderC"
                    + original.index());
            minimumSlider.setToolTipText("Lower display intensity limit");
            maximumSlider.setToolTipText("Upper display intensity limit");
            minimumSlider.setPreferredSize(new Dimension(250, 34));
            maximumSlider.setPreferredSize(new Dimension(250, 34));
            minimum = new JSpinner(new SpinnerNumberModel(initialMinimum,
                    -Double.MAX_VALUE, Double.MAX_VALUE, 1.0));
            maximum = new JSpinner(new SpinnerNumberModel(initialMaximum,
                    -Double.MAX_VALUE, Double.MAX_VALUE, 1.0));
            minimum.setName("displayMinimumC" + original.index());
            maximum.setName("displayMaximumC" + original.index());
            minimum.setPreferredSize(new Dimension(88, 26));
            maximum.setPreferredSize(new Dimension(88, 26));
            minimumLabel = new JLabel();
            maximumLabel = new JLabel();
            minimumLabel.setHorizontalAlignment(SwingConstants.RIGHT);
            maximumLabel.setHorizontalAlignment(SwingConstants.RIGHT);
            minimumLabel.setPreferredSize(new Dimension(86, 22));
            maximumLabel.setPreferredSize(new Dimension(86, 22));
            color.addChangeListener(event -> updateColorLabel());
            minimumSlider.addChangeListener(event ->
                    updateIntensityFromSlider(minimumSlider));
            maximumSlider.addChangeListener(event ->
                    updateIntensityFromSlider(maximumSlider));
            minimum.addChangeListener(event ->
                    updateIntensityFromNumeric(minimum));
            maximum.addChangeListener(event ->
                    updateIntensityFromNumeric(maximum));
            automatic.addActionListener(event -> setIntensityEnabled(
                    !automatic.isSelected()));
            updateColorLabel();
            updateIntensityLabels();
            setIntensityEnabled(!automatic.isSelected());
        }

        private void updateColorLabel() {
            final DisplaySettings.Lut lut = selectedLut();
            colorLabel.setText(lut.name());
            colorLabel.setBackground(new Color(lut.rgb()));
            final int brightness = ((lut.rgb() >>> 16) & 255)
                    + ((lut.rgb() >>> 8) & 255) + (lut.rgb() & 255);
            colorLabel.setForeground(brightness > 360 ? Color.BLACK
                    : Color.WHITE);
            color.setToolTipText("Display LUT: " + lut.name()
                    + "; source pixels stay unchanged");
        }

        private DisplaySettings.Lut selectedLut() {
            return DisplaySettings.Lut.values()[color.getValue()];
        }

        private void updateIntensityFromSlider(final JSlider source) {
            if (syncing) {
                return;
            }
            syncing = true;
            try {
                if (source == minimumSlider) {
                    final double high = spinnerValue(maximum);
                    final int requested = source.getValue();
                    final int bounded = largestSliderBelow(requested, high);
                    if (bounded != requested) {
                        source.setValue(bounded);
                    }
                    final double candidate = intensityScale.intensity(bounded);
                    minimum.setValue(candidate < high
                            ? candidate : Math.nextDown(high));
                } else {
                    final double low = spinnerValue(minimum);
                    final int requested = source.getValue();
                    final int bounded = smallestSliderAbove(requested, low);
                    if (bounded != requested) {
                        source.setValue(bounded);
                    }
                    final double candidate = intensityScale.intensity(bounded);
                    maximum.setValue(candidate > low
                            ? candidate : Math.nextUp(low));
                }
                updateIntensityLabels();
            } finally {
                syncing = false;
            }
        }

        private void updateIntensityFromNumeric(final JSpinner source) {
            if (syncing) {
                return;
            }
            syncing = true;
            try {
                final double candidate = spinnerValue(source);
                if (!Double.isFinite(candidate)) {
                    return;
                }
                if (source == minimum) {
                    final double high = spinnerValue(maximum);
                    final double bounded = candidate < high
                            ? candidate : Math.nextDown(high);
                    if (bounded != candidate) {
                        minimum.setValue(bounded);
                    }
                    minimumSlider.setValue(intensityScale
                            .sliderValue(bounded));
                } else {
                    final double low = spinnerValue(minimum);
                    final double bounded = candidate > low
                            ? candidate : Math.nextUp(low);
                    if (bounded != candidate) {
                        maximum.setValue(bounded);
                    }
                    maximumSlider.setValue(intensityScale
                            .sliderValue(bounded));
                }
                updateIntensityLabels();
            } finally {
                syncing = false;
            }
        }

        private int largestSliderBelow(final int requested,
                final double upperExclusive) {
            int result = Math.max(0, Math.min(INTENSITY_SLIDER_MAX,
                    requested));
            while (result > 0
                    && !(intensityScale.intensity(result)
                            < upperExclusive)) {
                result--;
            }
            return result;
        }

        private int smallestSliderAbove(final int requested,
                final double lowerExclusive) {
            int result = Math.max(0, Math.min(INTENSITY_SLIDER_MAX,
                    requested));
            while (result < INTENSITY_SLIDER_MAX
                    && !(intensityScale.intensity(result)
                            > lowerExclusive)) {
                result++;
            }
            return result;
        }

        private static double spinnerValue(final JSpinner spinner) {
            return ((Number) spinner.getValue()).doubleValue();
        }

        private void updateIntensityLabels() {
            minimumLabel.setText(formatIntensity(
                    ((Number) minimum.getValue()).doubleValue()));
            maximumLabel.setText(formatIntensity(
                    ((Number) maximum.getValue()).doubleValue()));
        }

        private void setIntensityEnabled(final boolean enabled) {
            minimumSlider.setEnabled(enabled);
            maximumSlider.setEnabled(enabled);
            minimum.setEnabled(enabled);
            maximum.setEnabled(enabled);
        }

        DisplaySettings.Channel value() throws java.text.ParseException {
            minimum.commitEdit();
            maximum.commitEdit();
            final double low = spinnerValue(minimum);
            final double high = spinnerValue(maximum);
            return new DisplaySettings.Channel(original.index(),
                    visible.isSelected(), selectedLut(), low, high,
                    automatic.isSelected());
        }

        JSlider minimumSlider() {
            return minimumSlider;
        }

        JSlider maximumSlider() {
            return maximumSlider;
        }

        JSpinner minimumSpinner() {
            return minimum;
        }

        JSpinner maximumSpinner() {
            return maximum;
        }
    }

    private final ReviewController controller;
    private final ReviewCanvas canvas;
    private final ChannelPreviewRenderer renderer;
    private final Consumer<Boolean> blockGeometry;
    private final SourceImageMetadata metadata;
    private final JComboBox<String> channel = new JComboBox<>();
    private final JComboBox<String> mode = new JComboBox<>(new String[]{"Single channel", "Composite"});
    private final JSpinner slice;
    private final JSpinner time;
    private final JLabel scope = new JLabel();
    private final JLabel status = new JLabel(" ");
    private DisplaySettings requested;
    private java.util.Map<Integer, PreviewDisplayWindow> automaticWindows = java.util.Map.of();
    private boolean updating;
    private boolean displayRendering;

    public ChannelDisplayPanel(final ReviewController controller, final ReviewCanvas canvas,
            final ChannelPreviewRenderer renderer, final Consumer<Boolean> blockGeometry) {
        super(new BorderLayout(6, 1));
        this.controller = controller; this.canvas = canvas; this.renderer = renderer; this.blockGeometry = blockGeometry;
        metadata = controller.state().basis().sourceSnapshot().metadata();
        for (int i = 0; i < metadata.channels(); i++) channel.addItem("C" + (i + 1) + " · " + metadata.channelLabels().get(i).replace('\n', ' '));
        channel.setPreferredSize(new Dimension(180, 26)); channel.setName("displayChannel");
        mode.setName("displayMode");
        slice = new JSpinner(new SpinnerNumberModel(1, 1, metadata.slices(), 1)); slice.setName("displayOpticalZ");
        time = new JSpinner(new SpinnerNumberModel(1, 1, metadata.frames(), 1)); time.setName("displayTime");
        final var controls = new JPanel(new FlowLayout(FlowLayout.LEFT, 5, 2)) {
            @Override public Dimension getPreferredSize() {
                final int available = ChannelDisplayPanel.this.getWidth() > 0 ? ChannelDisplayPanel.this.getWidth() - 14 : 1100;
                int rowWidth = 0, rowHeight = 0, height = 4;
                for (var child : getComponents()) {
                    if (!child.isVisible()) continue;
                    final var size = child.getPreferredSize();
                    if (rowWidth > 0 && rowWidth + 5 + size.width > available) { height += rowHeight + 4; rowWidth = 0; rowHeight = 0; }
                    rowWidth += (rowWidth == 0 ? 0 : 5) + size.width; rowHeight = Math.max(rowHeight, size.height);
                }
                return new Dimension(Math.max(1, available), height + rowHeight);
            }
        };
        controls.add(new JLabel("Display")); controls.add(channel); controls.add(mode);
        channel.setToolTipText("Choose the stain shown on screen. Select the channels to save in Export.");
        mode.setToolTipText("Single shows one stain; Composite shows several stains together. This only changes the display.");
        controls.add(new JLabel("Depth (Z)")); controls.add(slice); controls.add(new JLabel("Time")); controls.add(time);
        slice.setToolTipText("Depth within this section, not a different section. Return to the alignment plane to edit outlines.");
        time.setToolTipText("Time point in this image, usually 1 for fixed tissue.");
        final JButton contrast = new JButton("Colors / contrast…"); contrast.setName("displayColorsContrast");
        contrast.addActionListener(event -> showChannelSettings()); controls.add(contrast);
        final JButton pinned = new JButton("Return to review plane"); pinned.setName("returnToReviewPlane");
        pinned.addActionListener(event -> {
            final var current = controller.displaySettings(); final var input = controller.registrationInput();
            controller.setDisplaySettings(new DisplaySettings(current.mode(), current.selectedChannel(), input.slice(), input.frame(), current.channels()));
        });
        controls.add(pinned);
        final JPanel labels = new JPanel(new BorderLayout(10, 0)); labels.add(scope, BorderLayout.WEST); labels.add(status, BorderLayout.CENTER);
        add(controls, BorderLayout.NORTH); add(labels, BorderLayout.SOUTH);
        setBorder(BorderFactory.createEmptyBorder(3, 7, 4, 7));
        channel.addActionListener(event -> changed()); mode.addActionListener(event -> changed());
        slice.addChangeListener(event -> changed()); time.addChangeListener(event -> changed());
        controller.addProjectChangeListener(this::refresh);
        refresh();
    }

    private void changed() {
        if (updating) return;
        try {
            slice.commitEdit(); time.commitEdit();
            final var previous = controller.displaySettings();
            controller.setDisplaySettings(new DisplaySettings(mode.getSelectedIndex() == 0 ? DisplaySettings.Mode.SINGLE : DisplaySettings.Mode.COMPOSITE,
                    channel.getSelectedIndex() + 1, (Integer) slice.getValue(), (Integer) time.getValue(), previous.channels()));
        } catch (java.text.ParseException | IllegalArgumentException error) { status.setText(error.getMessage()); }
    }

    public void refresh() {
        if (!SwingUtilities.isEventDispatchThread()) { SwingUtilities.invokeLater(this::refresh); return; }
        renderDisplay(controller.displaySettings());
    }

    private void renderDisplay(final DisplaySettings settings) {
        if (settings.equals(requested)) return;
        final boolean sameView = requested != null
                && requested.mode() == settings.mode()
                && requested.selectedChannel() == settings.selectedChannel()
                && requested.slice() == settings.slice()
                && requested.frame() == settings.frame();
        requested = settings; automaticWindows = java.util.Map.of(); updating = true;
        try {
            channel.setSelectedIndex(settings.selectedChannel() - 1); mode.setSelectedIndex(settings.mode() == DisplaySettings.Mode.SINGLE ? 0 : 1);
            slice.setValue(settings.slice()); time.setValue(settings.frame());
        } finally { updating = false; }
        final var input = controller.registrationInput();
        scope.setText("Alignment: channel " + input.channel() + " · depth " + input.slice() + " · time " + input.frame());
        scope.setToolTipText(org.atlasalign.plugin.analysis.ImageInputSummary.dimensions(metadata)
                + ". Alignment stays on the selected depth/time; display settings do not select export channels.");
        final boolean inspection = settings.inspectionMode(input);
        status.setText(inspection ? "Inspection only · geometry hidden · return to the review plane to edit or export" : "Loading view…");
        if (!sameView) {
            blockGeometry.accept(true);
            canvas.requestChannelDisplay("Loading view: " + viewLabel(settings), inspection);
        }
        displayRendering = true;
        renderer.request(settings, frame -> {
            displayRendering = false;
            automaticWindows = frame.automaticWindows();
            canvas.setChannelDisplay(frame.image(), viewLabel(frame.settings()) + (inspection ? " · inspection only; overlays hidden" : " · shared source coordinates"));
            status.setText(inspection ? "Viewing another plane · return to the alignment plane to edit or export" : "Display only · choose channels to save in Export");
            blockGeometry.accept(inspection);
        }, error -> {
            displayRendering = false;
            canvas.setChannelDisplay(null, "View unavailable: " + error);
            status.setText("View unavailable · " + error); blockGeometry.accept(true);
        });
    }

    private static String viewLabel(final DisplaySettings settings) {
        return (settings.mode() == DisplaySettings.Mode.SINGLE ? "C" + settings.selectedChannel() : "Composite")
                + " · depth " + settings.slice() + " · time " + settings.frame();
    }

    private void showChannelSettings() {
        final var current = controller.displaySettings();
        final JPanel fields = new JPanel();
        fields.setLayout(new BoxLayout(fields, BoxLayout.Y_AXIS));
        fields.add(dialogText("Each channel has a discrete display LUT and "
                + "lower/upper intensity sliders. Numeric fields retain "
                + "precise values. Changes preview live as you drag. "
                + "OK keeps them; Cancel restores the original display.", 480));
        final List<ChannelControls> controls = new ArrayList<>();
        for (final var channelSettings : current.channels()) {
            final ChannelControls control = new ChannelControls(channelSettings,
                    automaticWindows.get(channelSettings.index()),
                    metadata.bitDepth());
            controls.add(control);
            fields.add(channelRow(control));
        }
        final JPanel body = new JPanel(new BorderLayout(0, 8));
        body.setName("displayColorContrastSettings");
        body.add(dialogText("Display only. Auto uses each copied plane's "
                + "0.5–99.5% intensity window. Visible applies to Composite. "
                + "Source pixels, calibration, and registration geometry "
                + "remain unchanged.", 480), BorderLayout.NORTH);
        final JScrollPane scroll = new JScrollPane(fields); scroll.setPreferredSize(new Dimension(700, Math.min(460, 100 + 130 * current.channels().size())));
        body.add(scroll, BorderLayout.CENTER);
        final Timer livePreview = new Timer(40, event -> {
            // Finish the current frame instead of continually cancelling it
            // on a slower machine. The next frame uses the latest controls.
            if (displayRendering) return;
            try {
                final DisplaySettings latest = channelSettings(current, controls);
                if (latest.equals(requested)) ((Timer) event.getSource()).stop();
                else renderDisplay(latest);
            } catch (java.text.ParseException | IllegalArgumentException ignored) {
                ((Timer) event.getSource()).stop();
                // Keep the last valid preview while a numeric edit is incomplete.
            }
        });
        final Runnable changed = () -> {
            if (!livePreview.isRunning()) livePreview.start();
        };
        for (final ChannelControls control : controls) {
            control.color.addChangeListener(event -> changed.run());
            control.minimumSlider.addChangeListener(event -> changed.run());
            control.maximumSlider.addChangeListener(event -> changed.run());
            control.minimum.addChangeListener(event -> changed.run());
            control.maximum.addChangeListener(event -> changed.run());
            control.automatic.addActionListener(event -> changed.run());
            control.visible.addActionListener(event -> changed.run());
        }
        try {
            if (JOptionPane.showConfirmDialog(this, body, "Channel colors and contrast",
                    JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE)
                    == JOptionPane.OK_OPTION) {
                controller.setDisplaySettings(channelSettings(current, controls));
            }
        } catch (java.text.ParseException | IllegalArgumentException error) {
            JOptionPane.showMessageDialog(this, error.getMessage(),
                    "Check contrast limits", JOptionPane.WARNING_MESSAGE);
        } finally {
            livePreview.stop();
            // Temporary frames never enter project persistence. A new render ticket
            // also prevents an in-flight preview from replacing the restored view.
            refresh();
        }
    }

    private static DisplaySettings channelSettings(final DisplaySettings original,
            final List<ChannelControls> controls) throws java.text.ParseException {
        final List<DisplaySettings.Channel> channels = new ArrayList<>();
        for (final ChannelControls control : controls) channels.add(control.value());
        return new DisplaySettings(original.mode(), original.selectedChannel(),
                original.slice(), original.frame(), channels);
    }

    private JPanel channelRow(final ChannelControls control) {
        final JPanel row = new JPanel();
        row.setLayout(new BoxLayout(row, BoxLayout.Y_AXIS));
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        row.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createTitledBorder("Channel C"
                        + control.original.index()),
                BorderFactory.createEmptyBorder(3, 4, 5, 4)));
        final JPanel summary = new JPanel(new FlowLayout(FlowLayout.LEFT, 5, 1));
        summary.add(control.visible);
        summary.add(new JLabel("Color"));
        summary.add(control.color);
        summary.add(control.colorLabel);
        summary.add(control.automatic);
        row.add(summary);
        row.add(sliderRow("Minimum", control.minimumSlider,
                control.minimumLabel, control.minimum));
        row.add(sliderRow("Maximum", control.maximumSlider,
                control.maximumLabel, control.maximum));
        return row;
    }

    private static JPanel sliderRow(final String label, final JSlider slider,
            final JLabel valueLabel, final JSpinner spinner) {
        final JPanel row = new JPanel(new BorderLayout(5, 0));
        row.add(new JLabel(label), BorderLayout.WEST);
        row.add(slider, BorderLayout.CENTER);
        final JPanel value = new JPanel(new FlowLayout(FlowLayout.RIGHT, 2, 0));
        value.add(valueLabel);
        value.add(spinner);
        row.add(value, BorderLayout.EAST);
        return row;
    }

    static IntensityScale intensityScale(
            final DisplaySettings.Channel channel,
            final PreviewDisplayWindow automaticWindow,
            final int bitDepth) {
        double lower = channel.minimum();
        double upper = channel.maximum();
        if (automaticWindow != null) {
            lower = Math.min(lower, automaticWindow.lower());
            upper = Math.max(upper, automaticWindow.upper());
        }
        final double nominalMaximum = switch (bitDepth) {
            case 8, 24 -> 255;
            case 16 -> 65_535;
            default -> Double.NaN;
        };
        if (Double.isFinite(nominalMaximum)) {
            lower = Math.min(0, lower);
            upper = Math.max(nominalMaximum, upper);
        } else {
            double span = upper - lower;
            if (!(span > 0) || !Double.isFinite(span)) {
                span = Math.max(1, Math.abs(lower));
            }
            final double padding = Math.max(Math.ulp(Math.max(
                    Math.abs(lower), Math.abs(upper))), span * 0.05);
            lower -= padding;
            upper += padding;
        }
        if (!(upper > lower) || !Double.isFinite(lower)
                || !Double.isFinite(upper)) {
            throw new IllegalArgumentException(
                    "Display intensity range is not finite");
        }
        return new IntensityScale(lower, upper);
    }

    private static String formatIntensity(final double value) {
        if (value == 0) return "0";
        if (Math.abs(value) >= 1000 || Math.abs(value) < 0.01) {
            return String.format(Locale.ROOT, "%.4g", value);
        }
        return String.format(Locale.ROOT, "%.3f", value);
    }

    private static JLabel dialogText(final String text, final int width) {
        final JLabel label = new JLabel("<html><div style='width:" + width + "px'>"
                + text + "</div></html>");
        label.setAlignmentX(Component.LEFT_ALIGNMENT);
        return label;
    }
    @Override public void close() { renderer.close(); }
}
