package org.atlasalign.plugin.batch;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.swing.*;
import javax.swing.table.AbstractTableModel;
import org.atlasalign.plugin.analysis.RegionalCountJob;
import org.atlasalign.plugin.analysis.RegionalCountReviewPanel;
import org.atlasalign.plugin.analysis.RegionalCountService;
import org.atlasalign.plugin.source.BioFormatsNativeCropReader;

/** Prepares selected sections sequentially; one damaged section never prevents the others opening. */
final class RegionalCountQueuePanel extends JPanel {
    private final BatchRegionalCounts backend;
    private final List<Row> rows;
    private final java.util.function.Consumer<String> showAlignment;
    private final AtomicBoolean stopped = new AtomicBoolean();
    private final Model model = new Model();
    private final JTable table;
    private final JButton review = new JButton("Review selected section");
    private final JButton align = new JButton("Open alignment…");
    private final JButton stop = new JButton("Stop preparation");
    private final JLabel detail = new JLabel(" ");
    private boolean closed;

    private static final class Row {
        final BatchRegionalCounts.Request request;
        String status = "Waiting";
        String explanation = "";
        BatchRegionalCounts.Prepared prepared;
        boolean inReview;
        Row(BatchRegionalCounts.Request request) { this.request = request; }
    }

    private final class Model extends AbstractTableModel {
        public int getColumnCount() { return 2; }
        public int getRowCount() { return rows.size(); }
        public String getColumnName(int column) { return column == 0 ? "Section" : "Progress"; }
        public Object getValueAt(int row, int column) {
            Row item = rows.get(row);
            return column == 0 ? item.request.item().section().name() : item.status;
        }
    }

    private RegionalCountQueuePanel(BatchRegionalCounts backend, List<BatchReviewItem> items,
            java.util.function.Consumer<String> showAlignment) {
        super(new BorderLayout(8, 8));
        this.backend = backend;
        this.showAlignment = showAlignment;
        rows = items.stream().map(backend::select).map(Row::new).toList();
        table = new JTable(model);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.getSelectionModel().addListSelectionListener(e -> refresh());
        table.setRowHeight(24);
        table.getAccessibleContext().setAccessibleName("Selected sections for hippocampal counts");
        setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
        add(new JLabel("Hippocampal Iba1 counts  ·  " + items.size() + " selected"), BorderLayout.NORTH);
        add(new JScrollPane(table), BorderLayout.CENTER);
        var buttons = new JPanel(new FlowLayout(FlowLayout.LEADING, 5, 0));
        review.addActionListener(e -> openReview());
        stop.addActionListener(e -> { stopped.set(true); stop.setEnabled(false); });
        align.addActionListener(e -> {
            int index = table.getSelectedRow();
            if (index >= 0) this.showAlignment.accept(rows.get(index).request.item().section().id());
        });
        buttons.add(review); buttons.add(align); buttons.add(stop);
        var footer = new JPanel(new BorderLayout(0, 6));
        footer.add(detail, BorderLayout.NORTH);
        footer.add(buttons, BorderLayout.SOUTH);
        add(footer, BorderLayout.SOUTH);
        setPreferredSize(new Dimension(700, 330));
        if (!rows.isEmpty()) table.setRowSelectionInterval(0, 0);
    }

    static void showQueue(java.awt.Component owner, BatchRegionalCounts backend, List<BatchReviewItem> items,
            java.util.function.Consumer<String> showAlignment) {
        var window = new JFrame("AtlasAlign · Selected hippocampal counts");
        var panel = new RegionalCountQueuePanel(backend, items, showAlignment);
        window.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        window.addWindowListener(new WindowAdapter() {
            @Override public void windowClosed(WindowEvent event) { panel.closed = true; panel.stopped.set(true); }
        });
        window.add(panel); window.pack(); window.setLocationRelativeTo(owner); window.setVisible(true);
        panel.prepareSelected();
    }

    private void prepareSelected() {
        new SwingWorker<Void, Runnable>() {
            @Override protected Void doInBackground() {
                for (int i=0; i<rows.size(); i++) {
                    int index = i;
                    Row row = rows.get(i);
                    if (stopped.get()) { publish(() -> update(index, "Stopped", "", null)); continue; }
                    try {
                        var result = backend.prepare(row.request, stopped::get,
                                stage -> publish(() -> update(index, stage, "", null)));
                        publish(() -> update(index, result.warning().isEmpty() ? "Ready to review" : "Outline ready",
                                result.warning(), result));
                    } catch (Exception error) {
                        publish(() -> update(index, stopped.get() ? "Stopped" : "Needs attention", message(error), null));
                    }
                }
                return null;
            }
            @Override protected void process(List<Runnable> events) { events.forEach(Runnable::run); }
            @Override protected void done() { stop.setEnabled(false); if (!closed) refresh(); }
        }.execute();
    }

    private void update(int index, String status, String explanation, BatchRegionalCounts.Prepared prepared) {
        Row row = rows.get(index);
        row.status = status; row.explanation = explanation; row.prepared = prepared;
        model.fireTableRowsUpdated(index, index);
        refresh();
    }

    private void refresh() {
        int index = table.getSelectedRow();
        Row row = index >= 0 ? rows.get(index) : null;
        align.setEnabled(row != null && row.status.equals("Needs attention"));
        review.setEnabled(row != null && row.prepared != null && !row.inReview && backend.current(row.request));
        String hint = row == null ? "Select a section." : row.explanation;
        if (row != null && row.prepared != null && !backend.current(row.request))
            hint = "Section alignment changed. Prepare this section again.";
        detail.setText(hint.isBlank() ? " " : hint);
        detail.setToolTipText(hint);
    }

    private void openReview() {
        int index = table.getSelectedRow();
        if (index < 0) return;
        Row row = rows.get(index);
        var prepared = row.prepared;
        if (prepared == null || row.inReview || !backend.current(row.request)) { refresh(); return; }
        row.inReview = true;
        refresh();
        new SwingWorker<RegionalCountJob, Void>() {
            BioFormatsNativeCropReader reader;
            FileChannel lock;
            @Override protected RegionalCountJob doInBackground() throws Exception {
                lock = BatchRegionalCounts.lock(prepared.directory());
                reader = BioFormatsNativeCropReader.open(row.request.item());
                return new RegionalCountService().reopen(prepared.directory(), prepared.key(),
                        reader.sectionReader(), reader.mapping());
            }
            private void release() {
                try { if (reader != null) reader.close(); }
                catch (IOException failure) { row.explanation = message(failure); }
                try { if (lock != null) lock.close(); }
                catch (IOException failure) { row.explanation = message(failure); }
                row.inReview = false;
                if (!closed) refresh();
            }
            @Override protected void done() {
                try {
                    var job = get();
                    if (closed) { release(); return; }
                    if (!backend.current(row.request)) throw new IOException("Alignment changed while opening the count review.");
                    RegionalCountReviewPanel.open(job, reader.sectionReader(), prepared.directory(),
                            () -> backend.current(row.request), this::release);
                } catch (Exception error) { row.explanation = message(error); release(); }
            }
        }.execute();
    }

    private static String message(Throwable error) {
        while (error.getCause() != null && error.getCause() != error) error = error.getCause();
        return error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
    }
}
