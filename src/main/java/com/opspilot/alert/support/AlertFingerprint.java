package com.opspilot.alert.support;

import com.opspilot.alert.dto.IncomingAlert;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

public record AlertFingerprint(String value) {

    private static final Set<String> STABLE_LABELS = Set.of("cluster", "namespace", "zone", "severity");

    public static AlertFingerprint from(IncomingAlert alert) {
        String labels = alert.labels().entrySet().stream()
            .filter(entry -> STABLE_LABELS.contains(entry.getKey()))
            .sorted(Map.Entry.comparingByKey())
            .map(entry -> entry.getKey() + "=" + entry.getValue())
            .collect(Collectors.joining(","));
        String canonical = String.join("|", alert.service(), alert.environment(), alert.rule(), labels);
        return new AlertFingerprint(sha256(canonical));
    }

    private static String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }
}
