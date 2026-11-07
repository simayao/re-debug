package com.github.redebug.plugin;

import org.junit.Test;
import static org.junit.Assert.*;

public class RecorderSettingsValidationTest {
    private static RecorderSettingsValidation.Draft draft(String port, String path, String header, String value) {
        return new RecorderSettingsValidation.Draft(port, "64", "30000", "recordings", "", "", "POST", path, header, value);
    }
    @Test public void acceptsSupportedBoundariesAndRejectsInvalidFields() {
        assertEquals(1, RecorderSettingsValidation.validate(draft("1", "/orders", "", ""), true).port());
        assertEquals(65535, RecorderSettingsValidation.validate(draft("65535", "/orders", "X-ID", "123"), true).port());
        invalid(draft("65536", "/orders", "", ""), "port");
        invalid(draft("oops", "/orders", "", ""), "port");
        invalid(draft("1234", "/orders?x=1", "", ""), "path");
        invalid(draft("1234", "/orders", "X-ID", ""), "headerValue");
        invalid(draft("1234", "/orders", "", "123"), "header");
        invalid(draft("1234", "/orders", "X-ID", "123\r\n"), "headerValue");
    }
    private static void invalid(RecorderSettingsValidation.Draft draft, String field) {
        try { RecorderSettingsValidation.validate(draft, true); fail("Accepted invalid draft"); }
        catch (RecorderSettingsValidation.Invalid invalid) { assertEquals(field, invalid.field); }
    }
}
