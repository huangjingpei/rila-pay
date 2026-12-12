package com.graddu.rilapay.common;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;

public final class Times {

    public static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    public static final DateTimeFormatter ISO_OFFSET = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX");
    public static final DateTimeFormatter COMPACT = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
    public static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyyMMdd");

    private Times() {
    }

    /** 服务端统一存 UTC，对外回显 +08:00（02 §1.1）。 */
    public static String iso(Instant instant) {
        return instant == null ? null : ISO_OFFSET.format(instant.atZone(ZONE));
    }

    public static Instant parseIso(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return OffsetDateTime.parse(text).toInstant();
        } catch (DateTimeParseException e) {
            throw new ApiException(ApiCode.PARAM_INVALID, "时间格式非法，需 ISO8601 带时区: " + text);
        }
    }

    public static String compact(Instant instant) {
        return COMPACT.format(instant.atZone(ZONE));
    }

    public static LocalDate localDate(Instant instant) {
        return instant == null ? null : instant.atZone(ZONE).toLocalDate();
    }

    public static Instant startOfDay(LocalDate date) {
        return date.atStartOfDay(ZONE).toInstant();
    }

    public static Instant endOfDay(LocalDate date) {
        return date.plusDays(1).atStartOfDay(ZONE).toInstant().minusMillis(1);
    }
}
