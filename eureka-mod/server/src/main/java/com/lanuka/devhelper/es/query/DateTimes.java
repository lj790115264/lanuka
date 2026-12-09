package com.lanuka.devhelper.es.query;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/**
 * Lenient date parsing for range/sort comparisons: sync stores timestamps as
 * "yyyy-MM-dd HH:mm:ss" strings while client queries usually send ISO-8601
 * (often UTC with a Z). Both sides are parsed to epoch millis - local formats
 * in the machine zone, ISO offsets in their own zone - so ranges compare
 * semantically instead of lexically. Returns null for anything that is not a
 * date, letting plain strings fall back to string comparison.
 */
public final class DateTimes {

    private static final DateTimeFormatter[] LOCAL_FORMATS = {
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss[.SSS]"),
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"),
            DateTimeFormatter.ISO_LOCAL_DATE,
    };

    private DateTimes() {
    }

    /** Epoch millis for the string, or null when it does not look like a date. */
    public static Long parseToMillis(Object value) {
        if (!(value instanceof String)) {
            return null;
        }
        String s = ((String) value).trim();
        if (s.length() < 8) {
            return null;
        }
        try {
            if (s.contains("T") || s.endsWith("Z") || (s.length() > 10 && (s.charAt(10) == '+' || s.charAt(10) == '-'))) {
                // ISO-8601: honor its own offset, default UTC for bare instants
                try {
                    return Instant.parse(s).toEpochMilli();
                } catch (Exception ignored) {
                    return OffsetDateTime.parse(s).toInstant().toEpochMilli();
                }
            }
            for (DateTimeFormatter format : LOCAL_FORMATS) {
                try {
                    return LocalDateTime.parse(s, format).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
                } catch (Exception ignored) {
                    // try the next pattern
                }
            }
        } catch (Exception ignored) {
            return null;
        }
        return null;
    }

    /** True when both values parse as dates - ranges/sorts may then use epoch comparison. */
    public static boolean bothTemporal(Object a, Object b) {
        return parseToMillis(a) != null && parseToMillis(b) != null;
    }
}
