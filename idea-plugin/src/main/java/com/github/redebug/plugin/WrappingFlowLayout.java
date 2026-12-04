package com.github.redebug.plugin;

import java.awt.*;

/** FlowLayout that includes wrapped rows in its preferred height inside a docked tool window. */
final class WrappingFlowLayout extends FlowLayout {
    WrappingFlowLayout() { super(FlowLayout.LEFT, 4, 3); }

    @Override public Dimension preferredLayoutSize(Container target) { return measure(target, false); }
    @Override public Dimension minimumLayoutSize(Container target) { return measure(target, true); }

    private Dimension measure(Container target, boolean minimum) {
        synchronized (target.getTreeLock()) {
            int width = target.getParent() == null ? target.getWidth() : target.getParent().getWidth();
            Container ancestor = target.getParent();
            while (width <= 0 && ancestor != null) { width = ancestor.getWidth(); ancestor = ancestor.getParent(); }
            if (width <= 0) width = 360;
            Insets insets = target.getInsets();
            int available = Math.max(1, width - insets.left - insets.right - getHgap() * 2);
            int rowWidth = 0, rowHeight = 0, totalHeight = 0, widest = 0;
            for (Component child : target.getComponents()) {
                if (!child.isVisible()) continue;
                Dimension size = child.getPreferredSize();
                int gap = rowWidth == 0 ? 0 : getHgap();
                if (rowWidth > 0 && rowWidth + gap + size.width > available) {
                    widest = Math.max(widest, rowWidth); totalHeight += rowHeight + getVgap();
                    rowWidth = 0; rowHeight = 0; gap = 0;
                }
                rowWidth += gap + size.width; rowHeight = Math.max(rowHeight, size.height);
            }
            widest = Math.max(widest, rowWidth); totalHeight += rowHeight;
            return new Dimension(minimum ? 0 : widest + insets.left + insets.right + getHgap() * 2,
                totalHeight + insets.top + insets.bottom + getVgap() * 2);
        }
    }
}
