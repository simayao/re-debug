package com.github.redebug.webstorm;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;

import javax.swing.*;
import java.awt.*;
import java.awt.datatransfer.StringSelection;
import java.nio.charset.StandardCharsets;

/** Starts/stops the WebStorm MCP server and shows the AI client configuration. */
final class WsMcpDialog extends DialogWrapper {
    private final Project project;
    private final JTextArea config = new JTextArea(10, 60);
    private final JComboBox<String> client = new JComboBox<>(new String[]{"Claude Code", "Codex"});
    private final JButton start = new JButton("Start MCP");
    private final JButton stop = new JButton("Stop");
    private final JButton copy = new JButton("Copy");

    static void show(Project project, JComponent parent) {
        WsMcpDialog dialog = new WsMcpDialog(project);
        dialog.show();
    }

    private WsMcpDialog(Project project) {
        super(project);
        this.project = project;
        setTitle("ReDebug WebStorm MCP");
        config.setEditable(false);
        config.setLineWrap(true);
        config.setWrapStyleWord(true);
        stop.setEnabled(false);
        copy.setEnabled(false);
        WsMcpService service = WsMcpService.getInstance(project);
        if (service.running()) showCommand(service);
        client.addActionListener(event -> { if (service.running()) showCommand(service); });
        start.addActionListener(event -> {
            try {
                service.start();
                start.setEnabled(false);
                stop.setEnabled(true);
                showCommand(service);
            } catch (Exception failure) {
                config.setText(failure.getMessage());
            }
        });
        stop.addActionListener(event -> {
            service.stop();
            config.setText("MCP stopped.");
            start.setEnabled(true);
            stop.setEnabled(false);
            copy.setEnabled(false);
        });
        copy.addActionListener(event -> Toolkit.getDefaultToolkit().getSystemClipboard()
            .setContents(new StringSelection(config.getText()), null));
        init();
    }

    private void showCommand(WsMcpService service) {
        try {
            config.setText(client.getSelectedIndex() == 0 ? service.claudeCommand() : service.codexConfiguration());
            copy.setEnabled(true);
        } catch (Exception failure) {
            config.setText(failure.getMessage());
            copy.setEnabled(false);
        }
    }

    @Override protected JComponent createCenterPanel() {
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEADING));
        actions.add(client);
        actions.add(start);
        actions.add(stop);
        actions.add(copy);
        JPanel panel = new JPanel(new BorderLayout(6, 6));
        panel.add(actions, BorderLayout.NORTH);
        panel.add(new JScrollPane(config), BorderLayout.CENTER);
        return panel;
    }
}
