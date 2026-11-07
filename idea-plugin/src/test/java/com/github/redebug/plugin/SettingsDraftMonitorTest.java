package com.github.redebug.plugin;

import org.junit.Test;
import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

public class SettingsDraftMonitorTest {
    @Test public void tracksEditsWithoutTreatingLabelsAndSelectionAsDataChanges() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            JPanel root = new JPanel(); JLabel label = new JLabel("Settings"); JTextField text = new JTextField("before");
            JComboBox<String> combo = new JComboBox<>(new String[]{"trace", "full"}); JCheckBox box = new JCheckBox();
            JTable table = new JTable(new DefaultTableModel(new Object[][]{{"module"}}, new String[]{"name"}));
            root.add(label); root.add(text); root.add(combo); root.add(box); root.add(table);
            AtomicInteger updates = new AtomicInteger();
            try (SettingsDraftMonitor monitor = new SettingsDraftMonitor(root, updates::incrementAndGet)) {
                label.setText("设置"); table.setRowSelectionInterval(0, 0); assertFalse(monitor.isModified());
                text.setText("after"); assertTrue(monitor.isModified());
                text.setText("before"); assertFalse(monitor.isModified());
                combo.setSelectedIndex(1); assertTrue(monitor.isModified()); monitor.markSaved(); assertFalse(monitor.isModified());
                box.setSelected(true); assertTrue(monitor.isModified()); monitor.markSaved();
                table.setValueAt("new module", 0, 0); assertTrue(monitor.isModified()); monitor.markSaved(); assertFalse(monitor.isModified());
            }
        });
    }
}
