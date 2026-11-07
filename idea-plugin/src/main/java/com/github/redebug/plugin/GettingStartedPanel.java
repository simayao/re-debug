package com.github.redebug.plugin;

import javax.swing.*;
import java.awt.BorderLayout;

/** Onboarding presentation receives only navigation actions, without recording or settings access. */
final class GettingStartedPanel extends JPanel {
    GettingStartedPanel(Runnable configure, Runnable openOnline, Runnable openRecordings) {
        super(new BorderLayout());
        JPanel content = new JPanel();
        content.setLayout(new javax.swing.BoxLayout(content, javax.swing.BoxLayout.Y_AXIS));
        content.setBorder(BorderFactory.createEmptyBorder(18, 20, 18, 20));
        JLabel title = ReDebugBundle.label("Record a request and inspect it offline");
        title.setFont(title.getFont().deriveFont(java.awt.Font.BOLD, title.getFont().getSize2D() + 3f));
        content.add(title);
        content.add(Box.createVerticalStrut(12));
        content.add(ReDebugUi.hint("1. Configure the Java packages to capture and enable the recorder."));
        content.add(Box.createVerticalStrut(8));
        content.add(ReDebugUi.hint("2. Save settings, then restart the target application from IDEA."));
        content.add(Box.createVerticalStrut(8));
        content.add(ReDebugUi.hint("3. Open Online operations, discover the process, and record a request."));
        content.add(Box.createVerticalStrut(8));
        content.add(ReDebugUi.hint("4. Refresh local recordings to browse the captured call timeline and variables."));
        content.add(Box.createVerticalStrut(16));
        JPanel actions = ReDebugUi.row();
        JButton settingsButton = ReDebugBundle.button("Configure capture");
        settingsButton.addActionListener(event -> configure.run());
        JButton onlineButton = ReDebugBundle.button("Open online operations");
        onlineButton.addActionListener(event -> openOnline.run());
        JButton recordingsButton = ReDebugBundle.button("Open recordings");
        recordingsButton.addActionListener(event -> openRecordings.run());
        actions.add(settingsButton); actions.add(onlineButton); actions.add(recordingsButton);
        content.add(actions);
        content.add(Box.createVerticalStrut(14));
        content.add(ReDebugUi.hint("ReDebug records request-time observations; it does not restore JVM, database, or external service state."));
        add(ReDebugUi.scroll(content), BorderLayout.NORTH);
    }
}
