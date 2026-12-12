package com.graddu.rilapay.common;

import java.security.SecureRandom;
import java.time.Instant;

public final class Ids {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final char[] ALNUM = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789".toCharArray();
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private Ids() {
    }

    public static String eventId() {
        return "evt_" + Times.DATE.format(Instant.now().atZone(Times.ZONE)) + "_" + hex(8);
    }

    public static String requestId() {
        return java.util.UUID.randomUUID().toString();
    }

    public static String traceId() {
        return hex(16);
    }

    public static String taskId() {
        return "REC" + Times.compact(Instant.now()) + digits(4);
    }

    public static String diffId() {
        return "D" + alnum(20);
    }

    public static String alertId() {
        return "A" + Times.compact(Instant.now()) + hex(10);
    }

    public static String tradeNo(String prefix) {
        return prefix + Times.compact(Instant.now()) + digits(6);
    }

    public static String alnum(int length) {
        StringBuilder sb = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            sb.append(ALNUM[RANDOM.nextInt(ALNUM.length)]);
        }
        return sb.toString();
    }

    public static String hex(int length) {
        StringBuilder sb = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            sb.append(HEX[RANDOM.nextInt(HEX.length)]);
        }
        return sb.toString();
    }

    public static String digits(int length) {
        StringBuilder sb = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            sb.append(RANDOM.nextInt(10));
        }
        return sb.toString();
    }
}
