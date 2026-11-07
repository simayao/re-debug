package com.github.redebug.plugin;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.event.TableModelListener;
import javax.swing.text.JTextComponent;
import java.awt.Component;
import java.awt.Container;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Watches draft values only; labels, language changes and tab selection do not mark settings dirty. */
final class SettingsDraftMonitor implements AutoCloseable {
    private final Container root;
    private final Runnable changed;
    private final Timer debounce;
    private final List<Runnable> detach = new ArrayList<>();
    private List<Object> saved;

    SettingsDraftMonitor(Container root, Runnable changed) {
        this.root = root; this.changed = changed;
        debounce = new Timer(180, event -> changed.run()); debounce.setRepeats(false);
        watch(root); saved = snapshot();
    }
    boolean isModified() { return !saved.equals(snapshot()); }
    void markSaved() { saved = snapshot(); debounce.stop(); changed.run(); }
    private void watch(Container container) {
        for (Component child : container.getComponents()) {
            if (child instanceof JTextComponent text && text.isEditable()) {
                DocumentListener listener = new DocumentListener() {
                    public void insertUpdate(DocumentEvent event) { debounce.restart(); }
                    public void removeUpdate(DocumentEvent event) { debounce.restart(); }
                    public void changedUpdate(DocumentEvent event) { debounce.restart(); }
                };
                text.getDocument().addDocumentListener(listener);
                detach.add(() -> text.getDocument().removeDocumentListener(listener));
            } else if (child instanceof JComboBox<?> combo) {
                java.awt.event.ActionListener listener = event -> debounce.restart();
                combo.addActionListener(listener); detach.add(() -> combo.removeActionListener(listener));
            } else if (child instanceof JCheckBox box) {
                java.awt.event.ItemListener listener = event -> debounce.restart();
                box.addItemListener(listener); detach.add(() -> box.removeItemListener(listener));
            } else if (child instanceof JTable table) {
                TableModelListener listener = event -> debounce.restart();
                table.getModel().addTableModelListener(listener);
                detach.add(() -> table.getModel().removeTableModelListener(listener));
            }
            if (child instanceof Container nested && !(child instanceof JComboBox<?>) && !(child instanceof JTable)) watch(nested);
        }
    }
    private List<Object> snapshot() {
        List<Object> values = new ArrayList<>(); capture(root, values); return values;
    }
    private static void capture(Container container, List<Object> values) {
        for (Component child : container.getComponents()) {
            if (child instanceof JTextComponent text && text.isEditable()) values.add(text.getText());
            else if (child instanceof JComboBox<?> combo) values.add(Objects.toString(combo.getSelectedItem(), ""));
            else if (child instanceof JCheckBox box) values.add(box.isSelected());
            else if (child instanceof JTable table) {
                values.add(table.getModel().getRowCount());
                for (int row = 0; row < table.getModel().getRowCount(); row++)
                    for (int column = 0; column < table.getModel().getColumnCount(); column++)
                        values.add(Objects.toString(table.getModel().getValueAt(row, column), ""));
            }
            if (child instanceof Container nested && !(child instanceof JComboBox<?>) && !(child instanceof JTable)) capture(nested, values);
        }
    }
    @Override public void close() { debounce.stop(); detach.forEach(Runnable::run); detach.clear(); }
}
