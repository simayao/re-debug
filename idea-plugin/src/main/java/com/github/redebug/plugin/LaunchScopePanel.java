package com.github.redebug.plugin;

import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.util.*;
import java.util.List;

/** Exact configuration/module overrides; empty package fields inherit the project default. */
final class LaunchScopePanel extends JPanel {
    private final DefaultTableModel model = new DefaultTableModel(new String[]{"Run configuration", "Module", "Inject", "App packages", "Exclude packages"}, 0) {
        @Override public Class<?> getColumnClass(int column) { return column == 2 ? Boolean.class : String.class; }
    };
    private final JTable table = new JTable(model);
    LaunchScopePanel() {
        super(new BorderLayout(6, 6));
        setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
        add(ReDebugUi.hint("Exact names. Configuration rules take priority over module rules; empty package fields inherit defaults."), BorderLayout.NORTH);
        // Scope cells are plain text. Avoid JTable's reflective GenericEditor,
        // whose conversion failure prevents saving even when the text is valid.
        table.setDefaultEditor(String.class, new DefaultCellEditor(new JTextField()));
        table.putClientProperty("terminateEditOnFocusLost", Boolean.TRUE);
        table.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
        int[] widths = {190, 150, 65, 250, 250};
        for (int i = 0; i < widths.length; i++) table.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
        ReDebugBundle.accessible(table, "Launch scope overrides");
        add(ReDebugUi.scroll(table), BorderLayout.CENTER);
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEADING));
        JButton add = ReDebugBundle.button("Add override"), remove = ReDebugBundle.button("Remove selected");
        add.addActionListener(e -> model.addRow(new Object[]{"", "", true, "", ""}));
        remove.addActionListener(e -> { int[] rows = table.getSelectedRows(); if (table.isEditing()) table.getCellEditor().cancelCellEditing(); for (int i = rows.length - 1; i >= 0; i--) model.removeRow(table.convertRowIndexToModel(rows[i])); });
        actions.add(add); actions.add(remove); add(actions, BorderLayout.SOUTH);
        ReDebugBundle.table(table); ReDebugBundle.register(this);
    }
    void load(List<RecorderSettings.LaunchScope> scopes) {
        if (table.isEditing()) table.getCellEditor().cancelCellEditing();
        model.setRowCount(0);
        if (scopes != null) for (var scope : scopes) model.addRow(new Object[]{scope.runName, scope.moduleName, scope.enabled, scope.includePackages, scope.excludePackages});
    }
    List<RecorderSettings.LaunchScope> save() {
        if (table.isEditing() && !table.getCellEditor().stopCellEditing()) throw new IllegalArgumentException(ReDebugBundle.message("Finish editing the launch scope first."));
        return values();
    }
    void validateDraft() { if (!table.isEditing()) values(); }
    private List<RecorderSettings.LaunchScope> values() {
        List<RecorderSettings.LaunchScope> scopes = new ArrayList<>(); Set<String> seen = new HashSet<>();
        for (int row = 0; row < model.getRowCount(); row++) {
            RecorderSettings.LaunchScope scope = new RecorderSettings.LaunchScope();
            scope.runName = text(row, 0); scope.moduleName = text(row, 1); scope.enabled = Boolean.TRUE.equals(model.getValueAt(row, 2));
            scope.includePackages = text(row, 3); scope.excludePackages = text(row, 4);
            if (scope.runName.isEmpty() && scope.moduleName.isEmpty()) throw new IllegalArgumentException(ReDebugBundle.message("Each launch override needs a run configuration or module name."));
            if (!seen.add(scope.runName + "\n" + scope.moduleName)) throw new IllegalArgumentException("Duplicate launch override: " + scope.runName + " / " + scope.moduleName);
            scopes.add(scope);
        }
        return scopes;
    }
    private String text(int row, int column) { return Objects.toString(model.getValueAt(row, column), "").trim(); }
}
