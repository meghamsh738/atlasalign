package org.atlasalign.plugin.review;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Graphics;
import java.awt.Rectangle;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import javax.swing.BorderFactory;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.SpinnerNumberModel;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import org.atlasalign.application.AllenCoronalLevel;
import org.atlasalign.application.roi.ReviewerRoiSide;
import org.atlasalign.atlas.AtlasCoronalPlane;
import org.atlasalign.atlas.AtlasRegion;

/** Selects a template on the verified Allen slice before it is copied into the image. */
final class ManualRegionPickerPanel extends JPanel {
    private final ReviewController controller;
    private final Runnable sideChanged;
    private final JSpinner level = new JSpinner(new SpinnerNumberModel(
            AllenCoronalLevel.PLANE_COUNT / 2, 0, AllenCoronalLevel.PLANE_COUNT - 1, 1));
    private final JComboBox<String> side = new JComboBox<>(new String[] {"Atlas left", "Atlas right", "Both sides"});
    private final JTextField search = new JTextField();
    private final JList<SelectedAtlasRegion> results = new JList<>();
    private final JScrollPane matches = new JScrollPane(results);
    private final JLabel selection = new JLabel("Click the atlas or search by name.");
    private final AtlasMap map = new AtlasMap();
    private final Map<Integer, AtlasRegion> regions = new HashMap<>();
    private boolean syncing;
    private boolean blocked;
    private AtlasCoronalPlane plane;
    private SelectedAtlasRegion region;
    private BufferedImage slice;

    ManualRegionPickerPanel(ReviewController controller, Runnable sideChanged) {
        super(new BorderLayout(4, 4));
        this.controller = controller;
        this.sideChanged = sideChanged;
        setBorder(BorderFactory.createTitledBorder("Choose an atlas region"));
        final JPanel options = new JPanel(new FlowLayout(FlowLayout.LEADING, 4, 0));
        final JLabel sliceLabel = new JLabel("Atlas level");
        sliceLabel.setLabelFor(level);
        options.add(sliceLabel);
        options.add(level);
        options.add(side);
        add(options, BorderLayout.NORTH);
        add(map, BorderLayout.CENTER);
        final JPanel lookup = new JPanel(new BorderLayout(4, 3));
        final JPanel query = new JPanel(new BorderLayout(4, 0));
        final JLabel label = new JLabel("Search");
        label.setLabelFor(search);
        query.add(label, BorderLayout.WEST);
        query.add(search, BorderLayout.CENTER);
        lookup.add(query, BorderLayout.NORTH);
        results.setVisibleRowCount(3);
        results.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        results.setCellRenderer((list, value, index, selected, focus) ->
                new DefaultListCellRenderer().getListCellRendererComponent(list,
                        value.displayName(), index, selected, focus));
        lookup.add(matches, BorderLayout.CENTER);
        matches.setVisible(false);
        lookup.add(selection, BorderLayout.SOUTH);
        add(lookup, BorderLayout.SOUTH);

        map.setName("manualRegionAtlas");
        level.setName("manualRegionLevel");
        side.setName("manualRegionSide");
        search.setName("manualRegionSearch");
        results.setName("manualRegionResults");
        selection.setName("manualRegionSelected");
        side.getAccessibleContext().setAccessibleName("Atlas side to place");
        search.setToolTipText("Search Allen structures by name or acronym");
        level.addChangeListener(e -> {
            if (!syncing && !blocked) controller.setCoronalLevel((int) level.getValue());
        });
        side.addActionListener(e -> {
            if (!syncing && !blocked) {
                renderSlice();
                sideChanged.run();
            }
        });
        search.getDocument().addDocumentListener(new DocumentListener() {
            public void insertUpdate(DocumentEvent e) { search(); }
            public void removeUpdate(DocumentEvent e) { search(); }
            public void changedUpdate(DocumentEvent e) { search(); }
        });
        search.addActionListener(e -> {
            if (!blocked && results.getModel().getSize() > 0) results.setSelectedIndex(0);
        });
        results.addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting() && !blocked && !syncing && results.getSelectedValue() != null)
                controller.restoreSelectedRegion(Optional.of(results.getSelectedValue().rootRegionId()));
        });
    }

    private void search() {
        final String query = search.getText().strip();
        final var items = query.isEmpty() ? java.util.List.<SelectedAtlasRegion>of()
                : controller.searchAtlasRegions(query, 16);
        results.setListData(items.toArray(SelectedAtlasRegion[]::new));
        matches.setVisible(!items.isEmpty());
        if (!query.isEmpty() && items.isEmpty()) selection.setText("No matches for this search");
        else updateSelectionText();
        revalidate();
    }

    ReviewerRoiSide side() {
        return switch (side.getSelectedIndex()) {
            case 1 -> ReviewerRoiSide.RIGHT;
            case 2 -> ReviewerRoiSide.BILATERAL;
            default -> ReviewerRoiSide.LEFT;
        };
    }

    void setSide(ReviewerRoiSide choice) {
        side.setSelectedIndex(choice == ReviewerRoiSide.RIGHT ? 1 : choice == ReviewerRoiSide.BILATERAL ? 2 : 0);
    }

    void setBlocked(boolean value) { blocked = value; }

    void updateModel(ReviewViewModel model) {
        syncing = true;
        try {
            level.setValue(model.coronalLevel());
            final var nextPlane = model.atlasPlaneLoading() ? null : model.atlasPlane().orElse(null);
            final var nextRegion = model.selectedAtlasRegion().orElse(null);
            if (plane != nextPlane || !Objects.equals(region, nextRegion)) {
                plane = nextPlane;
                region = nextRegion;
                if (plane != null && regions.isEmpty()) {
                    for (AtlasRegion entry : controller.atlasHierarchy()) regions.put(entry.id(), entry);
                }
                renderSlice();
            }
            updateSelectionText();
            if (model.atlasPlaneLoading()) selection.setText("Loading atlas slice…");
            model.atlasPlaneError().ifPresent(selection::setText);
        } finally {
            syncing = false;
        }
    }

    private void updateSelectionText() {
        selection.setText(region == null ? "Click the atlas or search by name." : region.displayName());
        selection.setToolTipText(selection.getText());
    }

    private void renderSlice() {
        slice = null;
        if (plane != null) {
            final int width = plane.width(), height = plane.height();
            final int[] pixels = plane.annotationId();
            final int[] colors = new int[pixels.length];
            final Map<Integer, Integer> palette = new HashMap<>();
            final ReviewerRoiSide selectedSide = side();
            for (int i = 0; i < pixels.length; i++) {
                final int id = pixels[i];
                if (id == 0) continue;
                final int x = i % width;
                final boolean onSide = switch (selectedSide) {
                    case LEFT -> 2 * x <= width - 1;
                    case RIGHT -> 2 * x >= width - 1;
                    case BILATERAL, UNKNOWN -> true;
                };
                if (region != null && region.contains(id) && onSide) {
                    colors[i] = 0x26efe2;
                } else if ((x > 0 && pixels[i - 1] != id) || (i >= width && pixels[i - width] != id)) {
                    colors[i] = 0x343a43;
                } else {
                    colors[i] = palette.computeIfAbsent(id, key -> {
                        final AtlasRegion entry = regions.get(key);
                        return entry == null || entry.colorHexTriplet() == null ? 0x9a9fa6
                                : Integer.parseInt(entry.colorHexTriplet(), 16);
                    });
                }
            }
            slice = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
            slice.setRGB(0, 0, width, height, colors, 0, width);
        }
        map.repaint();
    }

    private static ReviewerRoiSide atlasSide(int x, int width) {
        final int position = 2 * x - (width - 1);
        return position < 0 ? ReviewerRoiSide.LEFT : position > 0 ? ReviewerRoiSide.RIGHT : ReviewerRoiSide.BILATERAL;
    }

    private final class AtlasMap extends JPanel {
        AtlasMap() {
            setBackground(Color.BLACK);
            setPreferredSize(new Dimension(222, 150));
            setToolTipText("Click a structure to choose its region and atlas side");
            addMouseListener(new MouseAdapter() {
                @Override public void mousePressed(MouseEvent e) {
                    if (blocked || plane == null || !javax.swing.SwingUtilities.isLeftMouseButton(e)) return;
                    final Rectangle area = area();
                    if (!area.contains(e.getPoint())) return;
                    final int x = (e.getX() - area.x) * plane.width() / area.width;
                    final int y = (e.getY() - area.y) * plane.height() / area.height;
                    final int id = plane.annotationId(x, y);
                    if (!regions.containsKey(id)) return;
                    results.clearSelection();
                    search.setText("");
                    setSide(atlasSide(x, plane.width()));
                    controller.restoreSelectedRegion(Optional.of(id));
                }
            });
        }

        @Override public String getToolTipText(MouseEvent event) {
            final Rectangle area = area();
            if (plane == null || !area.contains(event.getPoint())) return super.getToolTipText(event);
            final int x = (event.getX() - area.x) * plane.width() / area.width;
            final int y = (event.getY() - area.y) * plane.height() / area.height;
            final AtlasRegion entry = regions.get(plane.annotationId(x, y));
            return entry == null ? null : entry.acronym() + " — " + entry.name();
        }

        private Rectangle area() {
            if (slice == null) return new Rectangle();
            final double scale = Math.min(getWidth() / (double) slice.getWidth(), getHeight() / (double) slice.getHeight());
            final int w = (int) Math.round(scale * slice.getWidth());
            final int h = (int) Math.round(scale * slice.getHeight());
            return new Rectangle((getWidth() - w) / 2, (getHeight() - h) / 2, w, h);
        }

        @Override protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            final Rectangle area = area();
            if (slice != null) g.drawImage(slice, area.x, area.y, area.width, area.height, null);
        }
    }
}
