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
    @Test public void overridesSurviveWorkspaceSerialization() {
        RecorderSettings.Data original = new RecorderSettings.Data();
        RecorderSettings.LaunchScope scope = new RecorderSettings.LaunchScope(); scope.runName="Orders"; scope.enabled=false; scope.includePackages="app.orders";
        original.launchScopes.add(scope); original.startupMode="lazy";
        var xml = com.intellij.util.xmlb.XmlSerializer.serialize(original);
        RecorderSettings.Data restored = com.intellij.util.xmlb.XmlSerializer.deserialize(xml, RecorderSettings.Data.class);
        assertEquals("lazy",restored.startupMode);
        assertFalse(RecorderSettings.launchOptions(restored,"Orders","").enabled());
        assertEquals("app.orders",RecorderSettings.launchOptions(restored,"Orders","").includes());
    }

}
