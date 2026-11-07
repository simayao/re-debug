package com.github.redebug.plugin;

import java.util.Locale;
import java.util.function.BiFunction;

/** Host-provided presentation adapter; the history engine has no IDE dependency. */
final class HistoryText {
    private static volatile BiFunction<String, Object[], String> translator = HistoryText::defaultText;
    private HistoryText() { }
    static void setTranslator(BiFunction<String, Object[], String> value) { translator = value; }
    static String message(String key, Object... arguments) { return translator.apply(key, arguments); }
    private static String defaultText(String key, Object[] arguments) { return arguments.length == 0 ? key : String.format(Locale.ROOT, key, arguments); }
}
