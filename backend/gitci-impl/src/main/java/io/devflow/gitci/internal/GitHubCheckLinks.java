package io.devflow.gitci.internal;

import java.util.regex.Pattern;

/** Matches the original string so a URL parser cannot normalize an unsafe path into an allowed one. */
final class GitHubCheckLinks {
    private static final String NUMBER = "[1-9][0-9]{0,18}";
    private static final String HTTPS_GITHUB = "(?i:https://github\\.com)";

    private GitHubCheckLinks() {}

    static String job(String url, String repository, String checkId) {
        return exact(url, repository, checkId,
                "(?:/actions/runs/" + NUMBER + "/job/|/runs/" + NUMBER + "/jobs/)");
    }

    static String check(String url, String repository, String checkId) {
        return exact(url, repository, checkId, "/runs/");
    }

    private static String exact(String url, String repository, String id, String suffix) {
        if (url == null || url.length() > 1024 || !id.matches(NUMBER)) {
            return null;
        }
        String path = repository.substring("https://github.com".length());
        String pattern = HTTPS_GITHUB + "(?i:" + Pattern.quote(path) + ")" + suffix + id;
        return url.matches(pattern) ? url : null;
    }
}
