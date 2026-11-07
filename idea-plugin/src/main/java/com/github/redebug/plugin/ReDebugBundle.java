package com.github.redebug.plugin;

import com.intellij.ide.util.PropertiesComponent;
import com.intellij.openapi.application.ApplicationManager;
import javax.swing.*;
import javax.swing.text.JTextComponent;
import java.awt.*;
import java.util.*;
import java.util.List;

/** Plugin-wide language preference, independent of the IDE language. Bindings preserve UI state. */
final class ReDebugBundle {
    enum Language {
        CHINESE("zh_CN", "中文"), ENGLISH("en", "English");
        final String code, label;
        Language(String code, String label) { this.code = code; this.label = label; }
        @Override public String toString() { return label; }
        static Language parse(String code) { return "en".equals(code) ? ENGLISH : CHINESE; }
    }
    private static final String PREFERENCE = "redebug.ui.language";
    private static final String TEXT = "redebug.i18n.text", TOOLTIP = "redebug.i18n.tooltip", ACCESSIBLE = "redebug.i18n.accessible";
    private static final String TABS = "redebug.i18n.tabs", COLUMNS = "redebug.i18n.columns", EMPTY = "redebug.i18n.empty";
    private static final Map<JComponent, Boolean> ROOTS = Collections.synchronizedMap(new WeakHashMap<>());
    private static final ResourceBundle ENGLISH = ResourceBundle.getBundle("messages.ReDebugBundle", Locale.ENGLISH);
    private static final ResourceBundle CHINESE = ResourceBundle.getBundle("messages.ReDebugBundle", Locale.SIMPLIFIED_CHINESE);
    private static Language fallback = Language.parse(System.getProperty("redebug.ui.testLanguage", "zh_CN"));
    static { HistoryText.setTranslator(ReDebugBundle::message); }
    private ReDebugBundle() {}
    static Language language() {
        if (System.getProperty("redebug.ui.testLanguage") != null || ApplicationManager.getApplication() == null) return fallback;
        return Language.parse(PropertiesComponent.getInstance().getValue(PREFERENCE, "zh_CN"));
    }
    static void language(Language language) {
        if (System.getProperty("redebug.ui.testLanguage") != null || ApplicationManager.getApplication() == null) fallback = language;
        else PropertiesComponent.getInstance().setValue(PREFERENCE, language.code, "zh_CN");
        Runnable refresh = () -> {
            List<JComponent> roots;
            synchronized (ROOTS) { roots = new ArrayList<>(ROOTS.keySet()); }
            for (JComponent root : roots) { refresh(root); root.revalidate(); root.repaint(); }
        };
        if (SwingUtilities.isEventDispatchThread()) refresh.run();
        else try { SwingUtilities.invokeAndWait(refresh); }
        catch (Exception failure) { throw new IllegalStateException("Cannot refresh ReDebug language", failure); }
    }
    static String message(String key, Object... arguments) {
        ResourceBundle bundle = language() == Language.CHINESE ? CHINESE : ENGLISH;
        String pattern = bundle.containsKey(key) ? bundle.getString(key) : key;
        if (arguments.length == 0) return pattern;
        Object[] rendered = arguments.clone();
        for (int i = 0; i < rendered.length; i++) if (rendered[i] instanceof Presentation text) rendered[i] = text.value();
        return String.format(Locale.ROOT, pattern, rendered);
    }
    static Presentation sourceMessage(String message) {
        String suffix = " · source matches launch checkout (compiled version unverified)";
        if (message.endsWith(suffix)) return parts(sourceMessage(message.substring(0, message.length()-suffix.length())), term(suffix));
        String[][] prefixes = {{"Opened recorded line ", "Opened recorded line %s"},
            {"Source class not found: ", "Source class not found: %s"}, {"No source file for ", "No source file for %s"}};
        for (String[] prefix : prefixes) if (message.startsWith(prefix[0])) return term(prefix[1], message.substring(prefix[0].length()));
        return term(message);
    }
    static void register(JComponent root) { ROOTS.put(root, true); refresh(root); }
    static void unregister(JComponent root) { ROOTS.remove(root); }
    interface Presentation { String value(); }
    private record Binding(String key, Object[] arguments) implements Presentation { public String value() { return message(key, arguments); } public String toString() { return value(); } }
    static Presentation term(String key, Object... args) { return new Binding(key, args.clone()); }
    record Text(List<Object> parts) implements Presentation {
        public String value() { StringBuilder out = new StringBuilder(); for (Object part : parts) out.append(part instanceof Presentation text ? text.value() : part); return out.toString(); }
        @Override public String toString() { return value(); }
    }
    static Text parts(Object... values) { return new Text(List.of(values)); }
    static void content(JComponent component, Presentation value) { component.putClientProperty(TEXT, value); setText(component, value.value()); }
    static JLabel label(String key) { JLabel label = new JLabel(); text(label, key); return label; }
    static JButton button(String key) { JButton button = new JButton(); text(button, key); return button; }
    static JCheckBox checkBox(String key) { return checkBox(key, false); }
    static JCheckBox checkBox(String key, boolean selected) { JCheckBox box = new JCheckBox(); box.setSelected(selected); text(box, key); return box; }
    static JToggleButton toggle(String key) { JToggleButton button = new JToggleButton(); text(button, key); return button; }
    static void text(JComponent component, String key, Object... args) {
        Binding binding = new Binding(key, args.clone()); component.putClientProperty(TEXT, binding); setText(component, binding.value());
    }
    static void raw(JComponent component, String value) { component.putClientProperty(TEXT, null); setText(component, value); }
    private static void setText(JComponent component, String value) {
        if (component instanceof JLabel label) label.setText(value);
        else if (component instanceof AbstractButton button) button.setText(value);
        else if (component instanceof JTextComponent text) text.setText(value);
        else throw new IllegalArgumentException("Unsupported text component: " + component.getClass());
    }
    static void tooltip(JComponent component, String key, Object... args) {
        Binding binding = key == null ? null : new Binding(key, args.clone()); component.putClientProperty(TOOLTIP, binding); component.setToolTipText(binding == null ? null : binding.value());
    }
    static void accessible(JComponent component, String key) { component.putClientProperty(ACCESSIBLE, key); component.getAccessibleContext().setAccessibleName(message(key)); }
    static void placeholder(com.intellij.ui.components.JBTextField field, String key) { field.putClientProperty(EMPTY, key); field.getEmptyText().setText(message(key)); }
    @SuppressWarnings("unchecked") static void tab(JTabbedPane pane, String key, Component content) {
        List<String> keys = (List<String>) pane.getClientProperty(TABS);
        if (keys == null) { keys = new ArrayList<>(); pane.putClientProperty(TABS, keys); }
        keys.add(key); pane.addTab(message(key), content);
    }
    static void table(JTable table) {
        String[] columns = new String[table.getColumnCount()];
        for (int i = 0; i < columns.length; i++) columns[i] = table.getModel().getColumnName(i);
        table.putClientProperty(COLUMNS, columns); refresh(table);
    }
    @SuppressWarnings("unchecked") private static void refresh(Component component) {
        if (component instanceof JComponent c) {
            if (c.getClientProperty(TEXT) instanceof Presentation binding) setText(c, binding.value());
            if (c.getClientProperty(TOOLTIP) instanceof Binding binding) c.setToolTipText(binding.value());
            if (c.getClientProperty(ACCESSIBLE) instanceof String key) c.getAccessibleContext().setAccessibleName(message(key));
            if (c instanceof com.intellij.ui.components.JBTextField field && c.getClientProperty(EMPTY) instanceof String key) field.getEmptyText().setText(message(key));
            if (c instanceof JTabbedPane tabs && c.getClientProperty(TABS) instanceof List<?> keys)
                for (int i = 0; i < Math.min(keys.size(), tabs.getTabCount()); i++) tabs.setTitleAt(i, message((String) keys.get(i)));
            if (c instanceof JComboBox<?> combo && Boolean.TRUE.equals(c.getClientProperty("redebug.i18n.language")) && combo.getSelectedItem() != language()) combo.setSelectedItem(language());
            if (c instanceof JTable table && c.getClientProperty(COLUMNS) instanceof String[] keys) {
                for (int i = 0; i < table.getColumnCount(); i++) {
                    var column = table.getColumnModel().getColumn(i); column.setHeaderValue(message(keys[column.getModelIndex()]));
                }
                table.getTableHeader().repaint();
            }
        }
        if (component instanceof Container container) for (Component child : container.getComponents()) refresh(child);
    }
}
