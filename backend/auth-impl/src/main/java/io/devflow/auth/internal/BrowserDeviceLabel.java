package io.devflow.auth.internal;

import java.util.Locale;

/** Reduces an untrusted user agent to fixed browser and platform labels before persistence. */
final class BrowserDeviceLabel {

    private static final int MAX_SCANNED_LENGTH = 512;

    private BrowserDeviceLabel() {}

    static String fromUserAgent(String userAgent) {
        if (userAgent == null || userAgent.length() > MAX_SCANNED_LENGTH) {
            return null;
        }
        String agent = userAgent.toLowerCase(Locale.ROOT);
        String browser = browser(agent);
        String platform = platform(agent);
        if (browser == null || platform == null) {
            return browser == null ? platform : browser;
        }
        return browser + " on " + platform;
    }

    private static String browser(String agent) {
        if (agent.contains("edg/") || agent.contains("edga/") || agent.contains("edgios/")) {
            return "Edge";
        }
        if (agent.contains("opr/") || agent.contains("opera/")) {
            return "Opera";
        }
        if (agent.contains("firefox/") || agent.contains("fxios/")) {
            return "Firefox";
        }
        if (agent.contains("chrome/") || agent.contains("crios/")) {
            return "Chrome";
        }
        if (agent.contains("safari/")) {
            return "Safari";
        }
        return null;
    }

    private static String platform(String agent) {
        if (agent.contains("iphone") || agent.contains("ipad") || agent.contains("ipod")) {
            return "iOS";
        }
        if (agent.contains("android")) {
            return "Android";
        }
        if (agent.contains("windows")) {
            return "Windows";
        }
        if (agent.contains("macintosh")) {
            return "macOS";
        }
        if (agent.contains("linux")) {
            return "Linux";
        }
        return null;
    }
}
