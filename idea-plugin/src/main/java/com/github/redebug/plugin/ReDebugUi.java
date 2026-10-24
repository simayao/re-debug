package com.github.redebug.plugin;

import javax.swing.*;
import java.awt.*;

/** Shared Swing presentation; inherits the IDE's fonts, colors and focus handling. */
final class ReDebugUi {
    private ReDebugUi() {}

    static JLabel hint(String text) {
        JLabel label = new JLabel() {
            @Override public void updateUI() { super.updateUI(); setForeground(mutedForeground()); }
        };
        ReDebugBundle.text(label, text);
        ReDebugBundle.tooltip(label, text);
        return label;
    }

    static Color mutedForeground() {
        Color foreground = UIManager.getColor("Label.foreground"), background = UIManager.getColor("Panel.background");
        if (foreground == null || background == null) return foreground;
        return new Color((foreground.getRed() * 7 + background.getRed() * 3) / 10,
            (foreground.getGreen() * 7 + background.getGreen() * 3) / 10,
            (foreground.getBlue() * 7 + background.getBlue() * 3) / 10);
    }

    static JLabel label(String text, JComponent field) {
        JLabel label = ReDebugBundle.label(text);
        label.setLabelFor(field);
        ReDebugBundle.accessible(field, text);
        return label;
    }

    static JPanel row() { return new JPanel(new WrappingFlowLayout()); }

    static JPanel stack() {
        return new JPanel(new LayoutManager() {
            public void addLayoutComponent(String name, Component component) {}
            public void removeLayoutComponent(Component component) {}
            public Dimension minimumLayoutSize(Container parent) { return new Dimension(0, preferredLayoutSize(parent).height); }
            public Dimension preferredLayoutSize(Container parent) {
                Insets insets = parent.getInsets();
                int width = 0, height = insets.top + insets.bottom;
                for (Component child : parent.getComponents()) if (child.isVisible()) {
                    Dimension size = child.getPreferredSize();
                    width = Math.max(width, size.width); height += size.height;
                }
                return new Dimension(width + insets.left + insets.right, height);
            }
            public void layoutContainer(Container parent) {
                Insets insets = parent.getInsets();
                int y = insets.top, width = Math.max(0, parent.getWidth() - insets.left - insets.right);
                for (Component child : parent.getComponents()) if (child.isVisible()) {
                    int height = child.getPreferredSize().height;
                    child.setBounds(insets.left, y, width, height); y += height;
                }
            }
        });
    }

    static JPanel section(String title, JComponent content) {
        JPanel panel = new JPanel(new BorderLayout(0, 6));
        JLabel heading = ReDebugBundle.label(title);
        heading.setFont(heading.getFont().deriveFont(Font.BOLD));
        heading.setBorder(BorderFactory.createEmptyBorder(4, 6, 0, 6));
        panel.add(heading, BorderLayout.NORTH);
        panel.add(content, BorderLayout.CENTER);
        panel.setMinimumSize(new Dimension(80, 60));
        return panel;
    }

    static JScrollPane scroll(JComponent content) {
        JScrollPane scroll = new JScrollPane(content);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.setMinimumSize(new Dimension(0, 0));
        scroll.getVerticalScrollBar().setUnitIncrement(24);
        return scroll;
    }

    static void readOnly(JTextArea area) {
        area.setEditable(false);
        Font font = UIManager.getFont("TextArea.font");
        if (font != null) area.setFont(new Font(Font.MONOSPACED, Font.PLAIN, font.getSize()));
        area.setMargin(new Insets(8, 10, 8, 10));
    }

    static JToggleButton disclosure(String title, JComponent content, JComponent owner) {
        JToggleButton button = ReDebugBundle.toggle(title);
        content.setVisible(false);
        button.addActionListener(event -> {
            content.setVisible(button.isSelected());
            owner.revalidate(); owner.repaint();
        });
        return button;
    }

    static void scope(JComboBox<HistorySession.Scope> combo) {
        ReDebugBundle.tooltip(combo, "Navigate the entire request, current thread, or current invocation");
        ReDebugBundle.accessible(combo, "Navigation scope");
        combo.setRenderer(new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean selected, boolean focus) {
                super.getListCellRendererComponent(list, value, index, selected, focus);
                if (value instanceof HistorySession.Scope scope) setText(switch (scope) {
                    case REQUEST -> ReDebugBundle.message("Request");
                    case THREAD -> ReDebugBundle.message("Thread");
                    case CALL -> ReDebugBundle.message("Invocation");
                });
                return this;
            }
        });
    }
}
