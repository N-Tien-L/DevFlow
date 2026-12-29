package io.devflow.notification.internal;

import io.devflow.notification.api.NotificationPreferences.Category;
import java.util.Map;

/** The fixed words of the notification emails in one language. */
record NotificationEmailText(String language, String digestSubject, String digestHeading, String open, String more,
        Map<Category, String> labels) {
    private static final int MAX_TITLE = 120;

    private static final NotificationEmailText VI = new NotificationEmailText("vi",
            "Bản tin hằng ngày của DevFlow", "Bản tin hằng ngày của DevFlow", "Mở trong DevFlow",
            "Mở DevFlow để xem thêm hoạt động", Map.of(
                    Category.ASSIGNMENT, "Công việc được giao",
                    Category.COMMENT, "Bình luận mới",
                    Category.MENTION, "Bạn được nhắc tên",
                    Category.CI_FAILURE, "CI thất bại",
                    Category.DEADLINE_RISK, "Nguy cơ trễ hạn"));
    private static final NotificationEmailText EN = new NotificationEmailText("en",
            "Your DevFlow daily digest", "DevFlow daily digest", "Open in DevFlow",
            "Open DevFlow for more activity", Map.of(
                    Category.ASSIGNMENT, "Task assigned",
                    Category.COMMENT, "New task comment",
                    Category.MENTION, "Comment mention",
                    Category.CI_FAILURE, "CI failure",
                    Category.DEADLINE_RISK, "Deadline at risk"));

    static NotificationEmailText in(String language) {
        return EN.language.equals(language) ? EN : VI;
    }

    String label(Category category) {
        return labels.get(category);
    }

    /** One short line without anything a mail client would turn into a link. Not escaped for HTML. */
    static String safeTitle(String title) {
        if (title == null) {
            return "";
        }
        var kept = new StringBuilder();
        title.codePoints().forEach(point -> {
            switch (Character.getType(point)) {
                case Character.CONTROL, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR,
                        Character.SPACE_SEPARATOR -> kept.append(' ');
                case Character.FORMAT, Character.SURROGATE, Character.UNASSIGNED, Character.PRIVATE_USE -> { }
                default -> kept.appendCodePoint(point);
            }
        });
        String line = kept.toString().strip().replaceAll(" {2,}", " ");
        if (line.codePointCount(0, line.length()) > MAX_TITLE) {
            line = line.substring(0, line.offsetByCodePoints(0, MAX_TITLE - 1)).stripTrailing() + "…";
        }
        // An invisible break inside addresses. Only the application's own links may be clickable.
        return line.replace("://", ":\u200B//").replace("@", "@\u200B").replaceAll("\\.(?=\\p{L})", ".\u200B");
    }
}
