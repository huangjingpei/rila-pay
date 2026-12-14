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
    /** 支付宝开放平台的 time_expire 只接受 "yyyy-MM-dd HH:mm:ss"（GMT+8），不接受 RFC3339 的 T/时区偏移。 */
    public static final DateTimeFormatter ALIPAY_DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private Times() {
    }

    /** 服务端统一存 UTC，对外回显 +08:00（02 §1.1）。 */
    public static String iso(Instant instant) {
        return instant == null ? null : ISO_OFFSET.format(instant.atZone(ZONE));
    }

    /** 支付宝开放平台专用时间格式：yyyy-MM-dd HH:mm:ss（GMT+8，不接受 T 与时区偏移）。 */
    public static String alipayDateTime(Instant instant) {
        return instant == null ? null : ALIPAY_DATE_TIME.format(instant.atZone(ZONE));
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
