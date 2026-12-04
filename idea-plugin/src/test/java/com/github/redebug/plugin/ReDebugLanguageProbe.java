package com.github.redebug.plugin;

/** A fresh JVM without a test language override proves the shipped default independently of IDE locale. */
public final class ReDebugLanguageProbe {
    public static void main(String[] args) {
        if (ReDebugBundle.language() != ReDebugBundle.Language.CHINESE) throw new AssertionError("default must be Chinese");
        if (!"录制记录".equals(ReDebugBundle.message("Recordings"))) throw new AssertionError("Chinese bundle missing");
        ReDebugBundle.language(ReDebugBundle.Language.ENGLISH);
        if (!"Recordings".equals(ReDebugBundle.message("Recordings"))) throw new AssertionError("English bundle missing");
        System.out.println("LANGUAGE_DEFAULT_OK"); System.exit(0);
    }
}
