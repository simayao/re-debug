package com.github.redebug.plugin;

import com.intellij.openapi.project.Project;
import javax.swing.*;
import java.awt.*;
import java.awt.datatransfer.StringSelection;

final class CodexConnectionPanel extends JPanel {
    CodexConnectionPanel(Project project) {
        super(new BorderLayout(6, 6));
        CodexDebugService service = project.getService(CodexDebugService.class);
        JTextArea config = new JTextArea();
        ReDebugBundle.text(config, "codex.intro");
        config.setEditable(false); config.setLineWrap(true); config.setWrapStyleWord(true);
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEADING));
        JButton start = ReDebugBundle.button("codex.start"), stop = ReDebugBundle.button("codex.stop"),
            copy = ReDebugBundle.button("codex.copy");
        JComboBox<String> client = new JComboBox<>(new String[]{"Claude Code", "Codex"});
        client.getAccessibleContext().setAccessibleName("MCP client");
        stop.setEnabled(false);
        copy.setEnabled(false);
        Runnable showConfiguration = () -> {
            try {
                String command = client.getSelectedIndex() == 0 ? service.claudeCommand() : service.start();
                ReDebugBundle.raw(config, command);
                copy.setEnabled(true);
            } catch (Exception failure) {
                ReDebugBundle.raw(config, failure.getMessage());
                copy.setEnabled(false);
            }
        };
        client.addActionListener(event -> {
            if (stop.isEnabled()) showConfiguration.run();
        });
        start.addActionListener(event -> {
            try {
                service.start();
                start.setEnabled(false);
                stop.setEnabled(true);
                showConfiguration.run();
            }
            catch (Exception failure) { ReDebugBundle.raw(config, failure.getMessage()); }
        });
        stop.addActionListener(event -> {
            service.stop(); ReDebugBundle.text(config, "codex.stopped"); copy.setEnabled(false);
            start.setEnabled(true); stop.setEnabled(false);
        });
        copy.addActionListener(event -> Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(config.getText()), null));
        actions.add(client); actions.add(start); actions.add(stop); actions.add(copy); add(actions, BorderLayout.NORTH); add(new JScrollPane(config), BorderLayout.CENTER);
    }
}
