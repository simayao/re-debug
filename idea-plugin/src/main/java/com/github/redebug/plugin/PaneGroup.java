package com.github.redebug.plugin;

import javax.swing.*;
import java.awt.*;
import java.util.ArrayList;
import java.util.List;

/** A set of independently collapsible panes with a reversible single-pane view. */
final class PaneGroup extends JPanel {
    private final List<Pane> panes = new ArrayList<>();
    private final List<PaneGroup> focusedAncestors = new ArrayList<>();
    private boolean horizontal;
    private final boolean historyLayout;
    private final boolean paneHeaders;
    private int focused = -1;
    private boolean[] beforeFocus;

    PaneGroup(boolean horizontal, boolean historyLayout) {
        this(horizontal, historyLayout, true);
    }

    PaneGroup(boolean horizontal, boolean historyLayout, boolean paneHeaders) {
        super(new GridBagLayout());
        this.paneHeaders = paneHeaders;
        this.horizontal = horizontal; this.historyLayout = historyLayout;
        setMinimumSize(new Dimension(0, 0));
    }
    void addPane(String title, JComponent content) {
        Pane pane = new Pane(title, content); panes.add(pane); add(pane); updateLayout();
    }
    void showPane(int index) {
        if (focused != index) {
            focused = index;
            updateLayout();
        }
    }

    void setHorizontal(boolean value) { if (horizontal != value) { horizontal = value; updateLayout(); } }
    private void focus(int index, boolean propagate) {
        if (focused == index) { restore(); return; }
        if (focused < 0) {
            beforeFocus = new boolean[panes.size()];
            for (int i = 0; i < panes.size(); i++) beforeFocus[i] = panes.get(i).expanded;
        }
        focused = index; panes.get(index).expanded = true;
        if (propagate) {
            Container parent = getParent();
            while (parent != null) {
                if (parent instanceof PaneGroup group) {
                    int owner = group.ownerOf(this);
                    if (owner >= 0 && group.focused != owner) { group.focus(owner, false); focusedAncestors.add(group); }
                }
                parent = parent.getParent();
            }
        }
        updateLayout();
    }
    private int ownerOf(Component component) {
        for (int i = 0; i < panes.size(); i++) if (SwingUtilities.isDescendingFrom(component, panes.get(i))) return i;
        return -1;
    }
    private void restore() {
        if (focused < 0) return;
        focused = -1;
        if (beforeFocus != null) for (int i = 0; i < panes.size(); i++) panes.get(i).expanded = beforeFocus[i];
        beforeFocus = null; updateLayout();
        for (PaneGroup ancestor : focusedAncestors) ancestor.restore();
        focusedAncestors.clear();
    }
    private void updateLayout() {
        GridBagLayout layout = (GridBagLayout) getLayout();
        for (int i = 0; i < panes.size(); i++) {
            Pane pane = panes.get(i); boolean visible = focused < 0 || focused == i;
            pane.setVisible(visible); pane.content.setVisible(pane.expanded);
            pane.updateButtons(focused == i);
            GridBagConstraints c = new GridBagConstraints(); c.fill = GridBagConstraints.BOTH;
            c.insets = new Insets(1, 1, 1, 1);
            if (focused >= 0) { c.gridx = 0; c.gridy = 0; c.weightx = c.weighty = 1; }
            else if (historyLayout && panes.size() == 3) {
                c.gridx = i == 2 ? 1 : 0; c.gridy = i == 0 ? 0 : 1; c.gridwidth = i == 0 ? 2 : 1;
                c.weightx = pane.expanded ? 1 : 0; c.weighty = pane.expanded ? 1 : 0;
            } else {
                c.gridx = horizontal ? i : 0; c.gridy = horizontal ? 0 : i;
                c.weightx = horizontal ? (pane.expanded ? 1 : 0) : 1;
                c.weighty = horizontal ? 1 : (pane.expanded ? 1 : 0);
            }
            layout.setConstraints(pane, c);
        }
        revalidate(); repaint();
    }
    private final class Pane extends JPanel {
        final JComponent content;
        final JButton collapse = new JButton(), focus = new JButton();
        final JPanel controls = new JPanel(new FlowLayout(FlowLayout.TRAILING, 2, 0));
        final JPanel header = new JPanel(new BorderLayout(4, 0));
        boolean expanded = true;
        Pane(String title, JComponent content) {
            super(new BorderLayout()); this.content = content;
            content.setMinimumSize(new Dimension(0, 0));
            JLabel label = ReDebugBundle.label(title); label.setBorder(BorderFactory.createEmptyBorder(2, 5, 2, 2));
            header.add(label, BorderLayout.CENTER);
            for (JButton button : new JButton[]{collapse, focus}) {
                button.setMargin(new Insets(0, 2, 0, 2));
                button.setPreferredSize(new Dimension(28, 24));
                button.setFocusable(true); controls.add(button);
            }
            header.add(controls, BorderLayout.EAST); if (paneHeaders) add(header, BorderLayout.NORTH); add(content, BorderLayout.CENTER);
            collapse.addActionListener(event -> {
                int index = panes.indexOf(this); if (focused >= 0) restore();
                panes.get(index).expanded = !panes.get(index).expanded; updateLayout();
            });
            focus.addActionListener(event -> focus(panes.indexOf(this), true));
        }
        @Override public Dimension getMinimumSize() {
            // GridBagLayout must reserve room for the controls even when content is hidden.
            Dimension buttons = controls.getPreferredSize();
            return new Dimension(buttons.width, Math.max(buttons.height, header.getPreferredSize().height));
        }
        void updateButtons(boolean only) {
            collapse.setText(expanded ? "−" : "+"); focus.setText(only ? "↙" : "□");
            String collapseKey = expanded ? "Collapse pane" : "Expand pane";
            String focusKey = only ? "Restore pane layout" : "Show only this pane";
            ReDebugBundle.tooltip(collapse, collapseKey); ReDebugBundle.accessible(collapse, collapseKey);
            ReDebugBundle.tooltip(focus, focusKey); ReDebugBundle.accessible(focus, focusKey);
        }
    }
}
