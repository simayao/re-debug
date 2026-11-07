package com.github.redebug.plugin;

import com.intellij.openapi.project.Project;
import javax.swing.*;
import java.awt.*;
import java.awt.datatransfer.StringSelection;

final class CodexConnectionPanel extends JPanel {
    CodexConnectionPanel(Project project) {
        super(new BorderLayout(6, 6));
        CodexDebugService service = project.getService(CodexDebugService.class);
        JTextArea config = new JTextArea("启动本地 MCP 后，将配置加入 Codex 的 config.toml。\n连接后可查看 IDEA Java 调试会话、管理条件断点、读取和修改暂停变量、重置栈帧后重新执行、继续或单步，并设置满足条件后赋值的自动规则。\n服务停止或 IDEA 关闭后连接失效；重启服务后需更新配置。");
        config.setEditable(false); config.setLineWrap(true); config.setWrapStyleWord(true);
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEADING));
        JButton start = new JButton("启动本地 MCP"), stop = new JButton("停止"), copy = new JButton("复制 Codex 配置");
        copy.setEnabled(false);
        start.addActionListener(event -> { try { config.setText(service.start()); copy.setEnabled(true); } catch (Exception failure) { config.setText(failure.getMessage()); } });
        stop.addActionListener(event -> { service.stop(); config.setText("MCP 已停止"); copy.setEnabled(false); });
        copy.addActionListener(event -> Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(config.getText()), null));
        actions.add(start); actions.add(stop); actions.add(copy); add(actions, BorderLayout.NORTH); add(new JScrollPane(config), BorderLayout.CENTER);
    }
}
