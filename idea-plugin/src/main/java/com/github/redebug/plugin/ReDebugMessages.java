package com.github.redebug.plugin;

import com.intellij.ide.util.PropertiesComponent;
import com.intellij.openapi.application.ApplicationManager;

import java.util.Locale;
import java.util.ResourceBundle;

/** Localized action text can be loaded before the history browser is initialized. */
final class ReDebugMessages {
    private static final String PREFERENCE = "redebug.ui.language";
    private static final ResourceBundle ENGLISH = ResourceBundle.getBundle("messages.ReDebugBundle", Locale.ENGLISH);
    private static final ResourceBundle CHINESE = ResourceBundle.getBundle("messages.ReDebugBundle", Locale.SIMPLIFIED_CHINESE);
    private static volatile String fallback = System.getProperty("redebug.ui.testLanguage", "zh_CN");

    private ReDebugMessages() {}

    static String language() {
        return useFallback() ? fallback : PropertiesComponent.getInstance().getValue(PREFERENCE, "zh_CN");
    }

    static void language(String code) {
        if (useFallback()) fallback = code;
        else PropertiesComponent.getInstance().setValue(PREFERENCE, code, "zh_CN");
    }

    private static boolean useFallback() {
        return System.getProperty("redebug.ui.testLanguage") != null || ApplicationManager.getApplication() == null;
    }

    static String message(String key, Object... arguments) {
        ResourceBundle bundle = "en".equals(language()) ? ENGLISH : CHINESE;
        String pattern = bundle.containsKey(key) ? bundle.getString(key) : key;
        return arguments.length == 0 ? pattern : String.format(Locale.ROOT, pattern, arguments);
    }
}
