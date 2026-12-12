package com.github.redebug.plugin;

import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;

public class LaunchScopeTest {
    @Test public void resolvesExactRunBeforeModuleAndPreservesProjectDisable() {
        RecorderSettings.Data defaults = new RecorderSettings.Data(); defaults.includePackages = "app";
        RecorderSettings.LaunchScope module = new RecorderSettings.LaunchScope(); module.moduleName = "orders"; module.includePackages = "app.orders";
        RecorderSettings.LaunchScope run = new RecorderSettings.LaunchScope(); run.runName = "Orders debug"; run.excludePackages = "app.generated";
        defaults.launchScopes = List.of(module, run);
        var resolved = RecorderSettings.launchOptions(defaults, "Orders debug", "orders");
        assertEquals("app", resolved.includes()); assertEquals("app.generated", resolved.excludes());
        assertEquals("app.orders", RecorderSettings.launchOptions(defaults, "Orders run", "orders").includes());
        assertEquals("app", RecorderSettings.launchOptions(defaults, "Payments", "payments").includes());
        module.enabled = false; assertFalse(RecorderSettings.launchOptions(defaults, "Orders run", "orders").enabled());
        defaults.enabled = false; assertFalse(RecorderSettings.launchOptions(defaults, "Orders debug", "orders").enabled());
        assertTrue(RecorderSettings.launchOptions(defaults, "Orders debug", "orders", true).enabled());
        assertFalse(RecorderSettings.launchOptions(defaults, "Orders run", "orders", true).enabled());
    }
    @Test public void rejectsBlankAndDuplicateOverridesAndRoundTripsValues() throws Exception {
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            LaunchScopePanel panel = new LaunchScopePanel();
            RecorderSettings.LaunchScope scope = new RecorderSettings.LaunchScope(); scope.runName = "Orders"; scope.includePackages = "app.orders";
            panel.load(List.of(scope)); assertEquals("app.orders", panel.save().get(0).includePackages);
            panel.load(List.of(scope, scope));
            try { panel.save(); fail("duplicate accepted"); } catch (IllegalArgumentException expected) { }
            panel.load(List.of(new RecorderSettings.LaunchScope()));
            try { panel.save(); fail("blank accepted"); } catch (IllegalArgumentException expected) { }
        });
    }
    @Test public void savesActiveTextEditorWithoutRequiringEnter() throws Exception {
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            LaunchScopePanel panel = new LaunchScopePanel();
            RecorderSettings.LaunchScope scope = new RecorderSettings.LaunchScope(); scope.runName = "Orders";
            panel.load(List.of(scope));
            javax.swing.JTable table = findTable(panel);
            assertEquals(javax.swing.DefaultCellEditor.class, table.getDefaultEditor(String.class).getClass());
            for (int column : new int[]{0, 1, 3, 4}) {
                assertTrue(table.editCellAt(0, column));
                ((javax.swing.JTextField) table.getEditorComponent()).setText("app.updated");
                assertEquals("app.updated", switch (column) {
                    case 0 -> panel.save().get(0).runName;
                    case 1 -> panel.save().get(0).moduleName;
                    case 3 -> panel.save().get(0).includePackages;
                    default -> panel.save().get(0).excludePackages;
                });
                assertFalse(table.isEditing());
            }
        });
    }
    @Test public void loadingScopesCancelsOldInputAndKeepsNewValues() throws Exception {
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            LaunchScopePanel panel = new LaunchScopePanel();
            RecorderSettings.LaunchScope old = new RecorderSettings.LaunchScope(); old.runName = "Old";
            panel.load(List.of(old));
            javax.swing.JTable table = findTable(panel);
            assertTrue(table.editCellAt(0, 0));
            ((javax.swing.JTextField) table.getEditorComponent()).setText("stale edit");
            RecorderSettings.LaunchScope fresh = new RecorderSettings.LaunchScope(); fresh.runName = "Fresh";
            panel.load(List.of(fresh));
            assertFalse(table.isEditing());
            assertEquals("Fresh", panel.save().get(0).runName);
        });
    }

    private static javax.swing.JTable findTable(java.awt.Container parent) {
        for (java.awt.Component child : parent.getComponents()) {
            if (child instanceof javax.swing.JTable table) return table;
            if (child instanceof java.awt.Container container) {
                javax.swing.JTable table = findTable(container);
                if (table != null) return table;
            }
        }
        return null;
    }

    @Test public void overridesSurviveWorkspaceSerialization() {
        RecorderSettings.Data original = new RecorderSettings.Data();
        RecorderSettings.LaunchScope scope = new RecorderSettings.LaunchScope(); scope.runName="Orders"; scope.enabled=false; scope.includePackages="app.orders";
        original.launchScopes.add(scope); original.startupMode="lazy"; original.projectOnly=true;
        var xml = com.intellij.util.xmlb.XmlSerializer.serialize(original);
        RecorderSettings.Data restored = com.intellij.util.xmlb.XmlSerializer.deserialize(xml, RecorderSettings.Data.class);
        assertEquals("lazy",restored.startupMode);
        assertTrue(restored.projectOnly);
        assertFalse(RecorderSettings.launchOptions(restored,"Orders","").enabled());
        assertEquals("app.orders",RecorderSettings.launchOptions(restored,"Orders","").includes());
    }

    @Test public void projectFilterOptionsAreEncodedAndDisabledByDefault() {
        assertFalse(new RecorderSettings.Data().projectOnly);
        assertEquals("", AgentInjectionSupport.projectOptions(false, "/tmp/project"));
        String roots = "/tmp/project classes\n/tmp/other";
        String encoded = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(roots.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertEquals(";projectOnly=true;projectRoots64=" + encoded, AgentInjectionSupport.projectOptions(true, roots));
    }

}
