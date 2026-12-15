package io.devflow.notification.api;

import java.util.Map;

public record NotificationPreferences(long version, String zoneId, String digestTime,
        Map<Category, Channel> channels) {
    public enum Category {
        ASSIGNMENT, COMMENT, MENTION, CI_FAILURE, DEADLINE_RISK
    }

    public enum EmailMode {
        OFF, IMMEDIATE, DAILY
    }

    public record Channel(boolean inApp, EmailMode email) {}
}
