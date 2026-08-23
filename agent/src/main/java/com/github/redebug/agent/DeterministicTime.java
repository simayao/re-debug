package com.github.redebug.agent;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;

/** Replacement targets for time calls made from instrumented application methods. */
public final class DeterministicTime {
    private DeterministicTime() {}

    public static long currentTimeMillis() {
        return Long.parseLong(Recorder.timeValue("System.currentTimeMillis", Long.toString(System.currentTimeMillis())));
    }

    public static Instant instantNow() {
        return Instant.parse(Recorder.timeValue("Instant.now", Instant.now().toString()));
    }

    public static LocalDateTime localDateTimeNow() {
        return LocalDateTime.parse(Recorder.timeValue("LocalDateTime.now", LocalDateTime.now().toString()));
    }

    public static LocalDate localDateNow() {
        return LocalDate.parse(Recorder.timeValue("LocalDate.now", LocalDate.now().toString()));
    }

    public static LocalTime localTimeNow() {
        return LocalTime.parse(Recorder.timeValue("LocalTime.now", LocalTime.now().toString()));
    }

    public static OffsetDateTime offsetDateTimeNow() {
        return OffsetDateTime.parse(Recorder.timeValue("OffsetDateTime.now", OffsetDateTime.now().toString()));
    }

    public static ZonedDateTime zonedDateTimeNow() {
        return ZonedDateTime.parse(Recorder.timeValue("ZonedDateTime.now", ZonedDateTime.now().toString()));
    }
}
