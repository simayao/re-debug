package com.github.redebug.plugin;

import org.junit.Test;
import javax.swing.*;
import java.awt.*;
import static org.junit.Assert.*;

public class PaneGroupTest {
    @Test public void collapsedPaneKeepsExpandButtonClickableInNarrowWindow() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            PaneGroup group = new PaneGroup(true, false);
            JPanel first = new JPanel(), second = new JPanel();
            group.addPane("Recording list", first); group.addPane("Recording details and operations", second);
            group.setSize(320, 180); layout(group);
            Container pane = (Container) group.getComponent(0);
            button(pane, "Collapse pane").doClick(); layout(group);
            JButton expand = button(pane, "Expand pane");
            Rectangle bounds = SwingUtilities.convertRectangle(expand.getParent(), expand.getBounds(), pane);
            assertTrue("Expand button must remain visible: " + bounds + " in " + pane.getSize(),
                new Rectangle(0, 0, pane.getWidth(), pane.getHeight()).contains(bounds));
            expand.doClick(); layout(group); assertTrue(first.isVisible());
        });
    }

    @Test public void allPaneExpandButtonsRemainVisibleAcrossLayouts() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            for (int mode = 0; mode < 3; mode++) {
                PaneGroup group = new PaneGroup(mode == 0, mode == 2);
                int count = mode == 2 ? 3 : 2;
                for (int i = 0; i < count; i++) group.addPane("Call stack", new JPanel());
                group.setSize(160, 220); layout(group);
                for (int i = 0; i < count; i++) {
                    Container pane = (Container) group.getComponent(i);
                    button(pane, "Collapse pane").doClick(); layout(group);
                    JButton expand = button(pane, "Expand pane");
                    Rectangle bounds = SwingUtilities.convertRectangle(expand.getParent(), expand.getBounds(), pane);
                    assertTrue("mode=" + mode + ", pane=" + i + ", bounds=" + bounds + ", size=" + pane.getSize(),
                        new Rectangle(0, 0, pane.getWidth(), pane.getHeight()).contains(bounds));
                    expand.doClick(); layout(group);
                }
            }
        });
    }

    @Test public void collapseFocusRestoreAndResizeKeepPaneState() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            PaneGroup group = new PaneGroup(true, false);
            JPanel first = new JPanel(), second = new JPanel();
            group.addPane("Recording list", first); group.addPane("Recording details and operations", second);
            Container pane0 = (Container) group.getComponent(0), pane1 = (Container) group.getComponent(1);
            button(pane0, "Collapse pane").doClick();
            assertFalse(first.isVisible()); assertTrue(second.isVisible());
            button(pane1, "Show only this pane").doClick();
            assertFalse(pane0.isVisible()); assertTrue(pane1.isVisible());
            group.setHorizontal(false);
            button(pane1, "Restore pane layout").doClick();
            assertTrue(pane0.isVisible()); assertFalse(first.isVisible()); assertTrue(second.isVisible());
            button(pane0, "Expand pane").doClick(); assertTrue(first.isVisible());
        });
    }
    @Test public void focusingNestedPaneAlsoFocusesItsParentAndRestoresBoth() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            PaneGroup outer = new PaneGroup(true, false), inner = new PaneGroup(false, true);
            JPanel list = new JPanel(), timeline = new JPanel(), stack = new JPanel(), variables = new JPanel();
            inner.addPane("Snapshot timeline", timeline); inner.addPane("Call stack", stack); inner.addPane("Variables", variables);
            outer.addPane("Recording list", list); outer.addPane("Recording details and operations", inner);
            Container variablePane = (Container) inner.getComponent(2);
            button(variablePane, "Show only this pane").doClick();
            assertFalse(outer.getComponent(0).isVisible()); assertFalse(inner.getComponent(0).isVisible());
            assertTrue(variablePane.isVisible()); assertTrue(variables.isVisible());
            button(variablePane, "Restore pane layout").doClick();
            assertTrue(outer.getComponent(0).isVisible()); assertTrue(inner.getComponent(0).isVisible());
            assertTrue(stack.isVisible()); assertTrue(variables.isVisible());
        });
    }
    private static JButton button(Container root, String name) {
        for (Component component : root.getComponents()) {
            if (component instanceof JButton button && name.equals(button.getAccessibleContext().getAccessibleName())) return button;
            if (component instanceof Container child) {
                JButton found = button(child, name); if (found != null) return found;
            }
        }
        return null;
    }
    private static void layout(Container root) {
        root.doLayout();
        for (Component child : root.getComponents()) if (child instanceof Container nested) layout(nested);
    }
}
