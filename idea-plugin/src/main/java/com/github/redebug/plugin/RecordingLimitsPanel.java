package com.github.redebug.plugin;

import javax.swing.*;
import java.awt.*;

/** Draft resource settings are validated together before changing persisted settings. */
final class RecordingLimitsPanel extends JPanel {
    private static final long MIB = 1024L * 1024;
    private final JComboBox<String> policy = new JComboBox<>(new String[]{"wait", "skip"});
    private final JTextField wait = new JTextField(12), buffer = new JTextField(12), free = new JTextField(12);
    private final JTextField days = new JTextField(12), count = new JTextField(12), storage = new JTextField(12);

    private final JCheckBox propagate = ReDebugBundle.checkBox("Propagate HTTP trace context");
    private final JComboBox<String> capture = new JComboBox<>(new String[]{"lines", "methods"});
    private final JTextField interval = new JTextField(12), includes = new JTextField(12), excludes = new JTextField(12);

    RecordingLimitsPanel() {
        super(new GridBagLayout());
        policy.setRenderer(new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean selected, boolean focus) {
                return super.getListCellRendererComponent(list, ReDebugBundle.message("skip".equals(value)
                    ? "Skip recording when full" : "Wait for recording capacity"), index, selected, focus);
            }
        });
        capture.setRenderer(new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean selected, boolean focus) {
                return super.getListCellRendererComponent(list, ReDebugBundle.message("methods".equals(value)
                    ? "Method calls only" : "Line snapshots"), index, selected, focus);
            }
        });
        addRow(0, "Capacity policy", policy);
        addRow(1, "Capacity wait (ms, 0 = unlimited)", wait);
        addRow(2, "Total recording buffer (MiB)", buffer);
        addRow(3, "Minimum free disk (MiB)", free);
        addRow(4, "Retention days (0 = disabled)", days);
        addRow(5, "Retention count (0 = disabled)", count);
        addRow(6, "Retention size (MiB, 0 = disabled)", storage);
        addRow(7, "Capture mode", capture);
        addRow(8, "Capture every N line visits", interval);
        addRow(9, "Included methods (Class#method, * wildcard)", includes);
        addRow(10, "Excluded methods (Class#method, * wildcard)", excludes);
        addRow(11, "HTTP trace correlation", propagate);
        GridBagConstraints hint = new GridBagConstraints();
        hint.gridx = 0; hint.gridy = 12; hint.gridwidth = 2; hint.weighty = 1; hint.anchor = GridBagConstraints.NORTHWEST;
        hint.insets = new Insets(8, 8, 8, 8);
        add(ReDebugUi.hint("Retention deletes oldest unpinned recordings. Restart the application to apply."), hint);
    }

    private void addRow(int row, String name, JComponent field) {
        GridBagConstraints c = new GridBagConstraints();
        c.gridy = row; c.gridx = 0; c.anchor = GridBagConstraints.WEST; c.insets = new Insets(6, 8, 6, 8);
        add(ReDebugUi.label(name, field), c);
        c.gridx = 1; c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
        add(field, c);
    }

    void load(RecorderSettings.Data data) {
        propagate.setSelected(data.propagateHttpTrace);
        policy.setSelectedItem(data.admissionPolicy);
        capture.setSelectedItem(data.captureMode); interval.setText(Integer.toString(data.lineSnapshotInterval));
        includes.setText(data.includeMethods); excludes.setText(data.excludeMethods);
        wait.setText(Long.toString(data.admissionWaitMillis));
        buffer.setText(Long.toString(data.maxBufferedBytes / MIB));
        free.setText(Long.toString(data.minFreeDiskBytes / MIB));
        days.setText(Integer.toString(data.retentionDays)); count.setText(Integer.toString(data.retentionCount));
        storage.setText(Long.toString(data.retentionBytes / MIB));
    }

    record Values(String policy, long waitMillis, long bufferBytes, long freeBytes, int days, int count, long storageBytes,
                  String capture, int interval, String includes, String excludes, boolean propagate) {}

    Values values() {
        return new Values(String.valueOf(policy.getSelectedItem()), number(wait, 0, 3_600_000),
            number(buffer, 1, Long.MAX_VALUE / MIB) * MIB, number(free, 0, Long.MAX_VALUE / MIB) * MIB,
            (int) number(days, 0, 36500), (int) number(count, 0, Integer.MAX_VALUE),
            number(storage, 0, Long.MAX_VALUE / MIB) * MIB,
            String.valueOf(capture.getSelectedItem()), (int) number(interval, 1, 1000000), includes.getText().trim(), excludes.getText().trim(), propagate.isSelected());
    }

    void apply(Values values, RecorderSettings.Data data) {
        data.admissionPolicy = values.policy; data.admissionWaitMillis = values.waitMillis;
        data.maxBufferedBytes = values.bufferBytes; data.minFreeDiskBytes = values.freeBytes;
        data.propagateHttpTrace = values.propagate;
        data.captureMode = values.capture; data.lineSnapshotInterval = values.interval;
        data.includeMethods = values.includes; data.excludeMethods = values.excludes;
        data.retentionDays = values.days; data.retentionCount = values.count; data.retentionBytes = values.storageBytes;
    }

    private static long number(JTextField field, long minimum, long maximum) {
        try {
            long value = Long.parseLong(field.getText().trim());
            if (value >= minimum && value <= maximum) return value;
        } catch (NumberFormatException invalid) { /* Report the field's supported range. */ }
        throw new IllegalArgumentException(ReDebugBundle.message("Recording limit must be between %s and %s.", minimum, maximum));
    }
}
