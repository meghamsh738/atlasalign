package org.atlasalign.plugin.review;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.GraphicsEnvironment;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JTextArea;

/** Fixed, readable feedback above the image; technical detail remains available separately. */
final class WorkflowNoticePanel extends JPanel {
    private final JLabel title = new JLabel();
    private final JTextArea message = new JTextArea(2, 1);
    private final JButton details = new JButton("Details...");
    private String detailText = "";

    WorkflowNoticePanel() {
        super(new BorderLayout(10, 0));
        setName("workflowNotice");
        title.setName("workflowNoticeTitle");
        title.setFont(title.getFont().deriveFont(java.awt.Font.BOLD));
        message.setName("workflowNoticeMessage");
        message.setEditable(false);
        message.setLineWrap(true);
        message.setWrapStyleWord(true);
        message.setOpaque(false);
        message.setFont(title.getFont().deriveFont(java.awt.Font.PLAIN, 12f));
        final JPanel text = new JPanel(new BorderLayout(0, 3));
        text.setOpaque(false);
        text.add(title, BorderLayout.NORTH);
        text.add(message, BorderLayout.CENTER);
        add(text, BorderLayout.CENTER);
        final JPanel actions = new JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.RIGHT, 0, 0));
        actions.setOpaque(false);
        details.setName("workflowNoticeDetails");
        details.addActionListener(event -> {
            if (GraphicsEnvironment.isHeadless()) return;
            final JTextArea full = new JTextArea(detailText, 12, 65);
            full.setEditable(false); full.setLineWrap(true); full.setWrapStyleWord(true);
            full.setCaretPosition(0);
            JOptionPane.showMessageDialog(this, new javax.swing.JScrollPane(full),
                    title.getText(), JOptionPane.WARNING_MESSAGE);
        });
        actions.add(details);
        add(actions, BorderLayout.EAST);
        setVisible(false);
    }

    void showNotice(final String heading, final String body, final String fullDetails, final boolean rejected) {
        title.setText(heading);
        message.setText(body);
        message.setCaretPosition(0);
        detailText = fullDetails;
        details.setVisible(fullDetails != null && !fullDetails.isBlank());
        setToolTipText(fullDetails);
        getAccessibleContext().setAccessibleName(heading);
        getAccessibleContext().setAccessibleDescription(body);
        final Color ink = rejected ? new Color(115, 26, 31) : new Color(94, 57, 0);
        title.setForeground(ink); message.setForeground(ink);
        setBackground(rejected ? new Color(255, 235, 235) : new Color(255, 246, 214));
        setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(rejected ? new Color(185, 55, 62) : new Color(185, 128, 27)),
                BorderFactory.createEmptyBorder(7, 9, 6, 9)));
        setVisible(true);
    }
}
