package org.atlasalign.plugin;

import ij.ImagePlus;
import ij.WindowManager;
import javax.swing.*;
import org.atlasalign.plugin.analysis.CellsPanel;
import org.atlasalign.plugin.analysis.CellsWorkflow;
import org.scijava.command.Command;
import org.scijava.plugin.Plugin;

/** Cell analysis from the active Fiji image, independent of atlas alignment. */
@Plugin(type = Command.class, menuPath = "Plugins>AtlasAlign Lite>Analyse cells…",
        description = "Train or reuse a detector on an open image, a selected area or a Z-stack.")
public final class AnalyseCellsCommand implements Command {
    @Override public void run() {
        ImagePlus source = WindowManager.getCurrentImage();
        SwingUtilities.invokeLater(() -> {
            if (source == null) {
                JOptionPane.showMessageDialog(null, "Open a fluorescence image or Z-stack in Fiji first.", "Analyse cells", JOptionPane.INFORMATION_MESSAGE);
                return;
            }
            CellsPanel panel = new CellsPanel(source, () -> null, unused -> true, new CellsWorkflow());
            JFrame window = new JFrame("AtlasAlign · Analyse cells — " + source.getTitle());
            window.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
            window.setContentPane(panel);
            window.addWindowListener(new java.awt.event.WindowAdapter() {
                @Override public void windowClosed(java.awt.event.WindowEvent e) { panel.close(); }
            });
            window.pack();
            var available = java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
            window.setSize(Math.min(1100,available.width), Math.min(780,available.height));
            window.setLocationRelativeTo(null);
            window.setVisible(true);
        });
    }
}
