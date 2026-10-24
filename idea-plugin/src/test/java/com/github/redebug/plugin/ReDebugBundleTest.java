package com.github.redebug.plugin;

import org.junit.Test;
import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

public class ReDebugBundleTest {
    @Test public void freshJvmDefaultsToChineseEvenWhenIdeLocaleIsEnglish() throws Exception {
        Path log = Files.createTempFile("redebug-language-", ".log");
        Process process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
            "-Duser.language=en", "-Duser.country=US", "-cp", System.getProperty("redebug.history.classpath"),
            ReDebugLanguageProbe.class.getName()).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            assertTrue(process.waitFor(15, TimeUnit.SECONDS));
            String output = Files.readString(log);
            assertEquals(output, 0, process.exitValue()); assertTrue(output, output.contains("LANGUAGE_DEFAULT_OK"));
        } finally { process.destroyForcibly(); Files.deleteIfExists(log); }
    }
    @Test public void switchesLiveWithoutChangingDataDraftsSelectionOrSendingCommands() throws Exception {
        ReDebugBundle.Language previous = ReDebugBundle.language();
        JPanel[] root = new JPanel[1];
        try {
            SwingUtilities.invokeAndWait(() -> {
                ReDebugBundle.language(ReDebugBundle.Language.CHINESE);
                root[0] = new JPanel();
                JLabel label = ReDebugBundle.label("Settings");
                JTextField draft = new JTextField("com.example.Settings");
                JCheckBox box = ReDebugBundle.checkBox("Automatic control port", true);
                JButton command = ReDebugBundle.button("Record next request"); AtomicInteger sent = new AtomicInteger();
                command.addActionListener(event -> sent.incrementAndGet());
                JTextArea body = new JTextArea(); ReDebugBundle.text(body, "Select a recording"); ReDebugBundle.raw(body, "{\"value\":\"Settings\"}");
                JLabel count = new JLabel(); ReDebugBundle.text(count, "%s of %s recordings", 2, 7);
                JTabbedPane tabs = new JTabbedPane(); ReDebugBundle.tab(tabs, "History", new JPanel()); ReDebugBundle.tab(tabs,"Settings",new JPanel()); tabs.setSelectedIndex(1);
                JTable table = new JTable(new DefaultTableModel(new Object[][]{{"Recordings"}}, new String[]{"Service"})); ReDebugBundle.table(table);table.setRowSelectionInterval(0,0);
                for (JComponent child : new JComponent[]{label,draft,box,command,body,count,tabs,table}) root[0].add(child);
                ReDebugBundle.register(root[0]);
                assertEquals("设置", label.getText()); assertEquals("共 7 条记录，匹配 2 条", count.getText());
                ReDebugBundle.language(ReDebugBundle.Language.ENGLISH);
                assertEquals("Settings", label.getText()); assertEquals("2 of 7 recordings", count.getText());
                assertEquals("Settings", tabs.getTitleAt(1)); assertEquals("Service",table.getColumnModel().getColumn(0).getHeaderValue());
                assertEquals("Recordings",table.getValueAt(0,0));assertEquals(0,table.getSelectedRow());assertEquals(1,tabs.getSelectedIndex());
                assertEquals("com.example.Settings",draft.getText());assertTrue(box.isSelected());assertEquals(0,sent.get());
                assertEquals("{\"value\":\"Settings\"}",body.getText());
                ReDebugBundle.language(ReDebugBundle.Language.CHINESE);assertEquals("录制下一个请求",command.getText());assertEquals("服务",table.getColumnModel().getColumn(0).getHeaderValue());
                assertEquals(0,sent.get());
            });
        } finally {
            if(root[0]!=null) ReDebugBundle.unregister(root[0]); ReDebugBundle.language(previous);
        }
    }
    @Test public void translationsHaveMatchingKeysAndPreserveFormattedArguments() {
        ResourceBundle en = ResourceBundle.getBundle("messages.ReDebugBundle",Locale.ENGLISH);
        ResourceBundle zh = ResourceBundle.getBundle("messages.ReDebugBundle",Locale.SIMPLIFIED_CHINESE);
        assertEquals(en.keySet(),zh.keySet());
        for(String key:en.keySet()) {
            assertFalse(key,zh.getString(key).isEmpty());
            assertEquals(key,formats(en.getString(key)),formats(zh.getString(key)));
        }
    }
    private static int formats(String value) { var match=java.util.regex.Pattern.compile("%(?:\\d+\\$)?s").matcher(value);int count=0;while(match.find())count++;return count; }
}
