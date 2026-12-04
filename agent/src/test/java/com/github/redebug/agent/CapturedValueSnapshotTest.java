package com.github.redebug.agent;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

final class CapturedValueSnapshotTest {
    @Test void handlesCyclesMapsAndMutableCollectionsAtCaptureTime() {
        List<Object> list = new ArrayList<>();
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("items", list);
        map.put("password", "sensitive-value");
        list.add(1);
        list.add(map);
        String before = CapturedValueSnapshot.capture(map);
        list.set(0, 2);
        String after = CapturedValueSnapshot.capture(map);
        assertTrue(before.contains("\"items\":[1,"), before);
        assertTrue(after.contains("\"items\":[2,"), after);
        assertTrue(before.contains("\"ref\":1"), before);
        assertFalse(before.contains("sensitive-value"), before);
        assertTrue(before.contains("<redacted>"));
    }

    @Test void neverInvokesApplicationIteratorsOrToString() {
        Iterable<Object> iterable = new Iterable<Object>() {
            @Override public Iterator<Object> iterator() { throw new AssertionError("iterator invoked"); }
            @Override public String toString() { throw new AssertionError("toString invoked"); }
        };
        assertTrue(CapturedValueSnapshot.capture(iterable).contains("\"fields\":{}"));
        CharSequence text = new CharSequence() {
            public int length() { throw new AssertionError("length invoked"); }
            public char charAt(int i) { throw new AssertionError("charAt invoked"); }
            public CharSequence subSequence(int start, int end) { throw new AssertionError("subSequence invoked"); }
            @Override public String toString() { throw new AssertionError("toString invoked"); }
        };
        assertTrue(CapturedValueSnapshot.capture(text).contains("\"fields\":{}"));
        assertEquals("\"SAFE\"", CapturedValueSnapshot.capture(Named.SAFE));
    }

    @Test void encodesNonFiniteNumbersAsValidJsonStrings() {
        assertEquals("\"NaN\"", CapturedValueSnapshot.capture(Double.NaN));
        assertEquals("\"Infinity\"", CapturedValueSnapshot.capture(Float.POSITIVE_INFINITY));
        assertEquals("\"-Infinity\"", CapturedValueSnapshot.capture(Double.NEGATIVE_INFINITY));
    }

    @Test void limitsHugeGraphsAndEscapesStringsWithoutKeepingPartialJson() {
        String[] strings = new String[50];
        char[] characters = new char[4096];
        Arrays.fill(characters, '\n');
        Arrays.fill(strings, new String(characters));
        assertEquals("{\"truncated\":true}", CapturedValueSnapshot.capture(strings));
        assertEquals("{\"truncated\":true}", CapturedValueSnapshot.capture(strings, 128));
        assertEquals("\"a\\n\\\"\\\\\\u0001\"", CapturedValueSnapshot.capture("a\n\"\\\u0001"));
        assertTrue(CapturedValueSnapshot.capture(new Object()).contains("\"fields\":{}"));
        assertTrue(CapturedValueSnapshot.capture(Thread.currentThread()).contains("<inaccessible>"));
    }

    private enum Named {
        SAFE;
        @Override public String toString() { throw new AssertionError("enum toString invoked"); }
    }
}
