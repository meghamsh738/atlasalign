package org.atlasalign.plugin.analysis;

import java.awt.*;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.List;
import javax.swing.*;
import javax.swing.table.DefaultTableModel;

/** Reopen reviewed section outputs and combine denominators rather than averaging densities. */
final class RegionalSeriesPanel extends JPanel {
    private final List<RegionalSeries.Section> sections = new ArrayList<>();
    private final DefaultListModel<String> names = new DefaultListModel<>();
    private final JList<String> list = new JList<>(names);
    private final DefaultTableModel rows = new DefaultTableModel(new Object[]{"Animal", "Region", "Side", "Mode", "Input/model recipe", "Sections", "Objects", "Pixels/voxels", "Area mm²", "Volume mm³", "Density", "Notes"}, 0) {
        @Override public boolean isCellEditable(int r, int c) { return false; }
    };
    private final JLabel status = new JLabel("Add saved regional results. Missing results stay unavailable.");
    private List<RegionalSeries.Summary> summary = List.of();
    private boolean loading;
    RegionalSeriesPanel() {
        super(new BorderLayout(8, 8)); setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
        add(new JLabel("Regional cell / marker summaries · same region name and side · animal-level totals over sampled tissue"), BorderLayout.NORTH);
        final JTable table = new JTable(rows); table.setName("analysisSerialResults"); table.setAutoResizeMode(JTable.AUTO_RESIZE_OFF); table.setRowHeight(25);
        final int[] widths = {105, 170, 90, 120, 300, 90, 90, 120, 115, 115, 115, 360};
        for (int i = 0; i < widths.length; i++) table.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
        final var tableScroll = new JScrollPane(table); tableScroll.setColumnHeaderView(table.getTableHeader());
        list.setName("analysisSerialSections");
        final JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, new JScrollPane(list), tableScroll); split.setResizeWeight(.3); split.setDividerLocation(110); add(split);
        final JPanel actions = new JPanel(new GridLayout(0, 2, 5, 4));
        JButton add = new JButton("Add result folder…"), remove = new JButton("Remove selected"), export = new JButton("Export summary…");
        add.setName("analysisSerialAdd"); export.setName("analysisSerialExport");
        add.addActionListener(e -> add()); remove.addActionListener(e -> { if (loading) return; int i = list.getSelectedIndex(); if (i >= 0) { sections.remove(i); names.remove(i); calculate(); } });
        var reopen = new JButton("Open saved series…"); reopen.addActionListener(e -> reopen());
        export.addActionListener(e -> export()); actions.add(add); actions.add(remove); actions.add(reopen); actions.add(export);
        actions.add(org.atlasalign.plugin.review.WorkflowHelp.link(this, "analysis-series"));
        final JPanel footer = new JPanel(new BorderLayout()); footer.add(actions, BorderLayout.NORTH); footer.add(status); this.add(footer, BorderLayout.SOUTH);
    }
    private void add() {
        if (loading) return;
        final var chooser = new JFileChooser(); chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
        final Path folder = chooser.getSelectedFile().toPath(); loading = true; status.setText("Verifying result artifacts…");
        new SwingWorker<RegionalSeries.Section, Void>() {
            @Override protected RegionalSeries.Section doInBackground() throws Exception { return RegionalSeries.load(folder); }
            @Override protected void done() {
                loading = false;
                try {
                    var s = get(); final var combined = new ArrayList<>(sections); combined.add(s);
                    RegionalSeries.summarize(combined); sections.add(s);
                    names.addElement(s.job().animalId() + " / " + s.job().sectionId() + " · " + folder); calculate();
                } catch (Exception error) { status.setText(error.getCause() == null ? error.getMessage() : error.getCause().getMessage()); }
            }
        }.execute();
    }
    private void calculate() {
        try {
            summary = RegionalSeries.summarize(sections); rows.setRowCount(0);
            for (var r : summary) rows.addRow(new Object[]{r.animalId(), r.region(), r.side(), r.mode(), r.inputRecipe(), r.measuredSections() + "/" + r.selectedSections(),
                    r.objects(), r.validSamples(), r.areaMm2(), r.volumeMm3(), r.density(), String.join("; ", r.warnings())});
            status.setText("Counts and measured denominators summed per animal/region. Unavailable values are blank; no whole-brain extrapolation.");
        } catch (RuntimeException e) { status.setText(e.getMessage()); }
    }
    private void reopen() {
        if (loading) return;
        var chooser = new JFileChooser(); if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
        var path = chooser.getSelectedFile().toPath(); loading = true; status.setText("Verifying saved series and source result folders…");
        new SwingWorker<List<RegionalSeries.Section>, Void>() {
            protected List<RegionalSeries.Section> doInBackground() throws Exception {
                var saved = AnalysisFiles.load(path, "atlasalign-regional-series-v1", RegionalSeries.Section[].class);
                var checked = new ArrayList<RegionalSeries.Section>();
                for (var section : saved) {
                    var current = RegionalSeries.load(Path.of(section.sourceManifest()).getParent());
                    if (!current.equals(section)) throw new IllegalArgumentException("A saved section result changed");
                    checked.add(current);
                }
                RegionalSeries.summarize(checked); return List.copyOf(checked);
            }
            protected void done() {
                loading = false;
                try { var saved = get(); sections.clear(); sections.addAll(saved); names.clear();
                    for (var s : saved) names.addElement(s.job().animalId() + " / " + s.job().sectionId() + " · " + s.sourceManifest()); calculate();
                } catch (Exception e) { status.setText(e.getCause() == null ? e.getMessage() : e.getCause().getMessage()); }
            }
        }.execute();
    }
    private void export() {
        if (loading || summary.isEmpty()) return;
        final var chooser = new JFileChooser(); chooser.setSelectedFile(new java.io.File("regional-summary.csv"));
        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
        final Path p = chooser.getSelectedFile().toPath();
        if (Files.exists(p) && JOptionPane.showConfirmDialog(this, "Replace this summary?", "Existing file", JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) return;
        try {
            RegionalSeries.writeCsv(p, summary);
            AnalysisFiles.save(p.resolveSibling(p.getFileName() + ".sources.json"), "atlasalign-regional-series-v1", sections);
            status.setText("Saved summary and source records: " + p);
        } catch (Exception e) { status.setText(e.getMessage()); }
    }
}
