package io.devflow.ai.internal.security;

import java.text.Normalizer;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Deterministic, linear-time English/Vietnamese language detector for AI prompts, localized abstentions,
 * and chat replies (T-082). Defaults to {@link Language#EN} on empty, neutral, or tied inputs.
 */
public final class LanguageDetector {

    public enum Language {
        EN, VI
    }

    private static final int VI_EXTENDED_MIN = 0x1EA0;
    private static final int VI_EXTENDED_MAX = 0x1EF9;
    private static final Pattern COMBINING_MARKS = Pattern.compile("\\p{M}++");

    /** Common Vietnamese words (NFC lowercase, accented) unlikely to appear as English text. */
    private static final Set<String> VI_ACCENTED_WORDS = Set.of(
            "chào", "còn", "tôi", "mình", "bạn", "tính", "nào", "gì", "của", "không", "những",
            "đang", "chưa", "được", "cần", "làm", "vào", "với", "trên", "hoặc", "nhưng", "này",
            "các", "một", "mấy", "hãy", "giúp", "quá", "hạn", "trễ", "gán", "xóa", "xoá", "tìm",
            "trước", "ngày", "tuần", "tháng", "hôm", "tốt", "mới", "hết", "nữa", "vậy", "nhé",
            "vâng", "thì", "là", "có", "đã", "sẽ", "bị", "bởi", "từ", "tới", "về", "lên", "xuống",
            "việc", "công", "dự", "án", "gợi", "nhỏ", "tạo", "phân", "rã", "tách", "năng", "toán",
            "trực", "tuyến", "hoàn", "thành", "người", "phụ", "trách", "nhận", "tiến", "độ", "số",
            "lượng", "nhãn", "cột", "danh", "sách", "nhất", "đều", "để", "nếu", "khi", "đâu",
            "lỗi", "phát", "hành", "chỉ", "rồi", "đúng", "nhiều", "ít", "cách", "thêm", "cập",
            "nhật", "xong", "tất", "cả", "mọi", "ngoài", "trừ", "phải", "nên", "muốn", "biết",
            "hỏi", "thế", "tại", "bằng", "cùng", "đến", "lại", "như", "rất", "vẫn", "đây", "đó",
            "nhỉ", "giải", "đáp", "thắc", "mắc", "hỗ", "trợ", "bên", "dưới", "chia");

    /** Distinctive unaccented Vietnamese words that do not collide with common English words. */
    private static final Set<String> VI_ASCII_WORDS = Set.of(
            "chao", "khong", "nhieu", "nhung", "chua", "duoc", "nguoi", "viec", "thang", "tuan",
            "ngay", "giup", "phan", "tinh", "nang", "thanh", "toan", "truc", "tuyen", "hoan",
            "xong", "chia", "tach", "phai", "muon", "biet", "cua", "toi", "minh",
            "nhe", "nha", "voi", "goi", "nho", "han", "gan", "lam", "nao",
            "cac", "mot", "phu", "trach", "nhan", "tien", "luong", "danh", "sach", "nhat", "neu",
            "loi", "phat", "hanh", "cach", "tat", "ngoai", "tru", "gi",
            "xin", "cong", "sao", "dau", "cung", "lai", "nhu");

    /** Unambiguous unaccented two-word Vietnamese phrases. */
    private static final Set<String> VI_ASCII_BIGRAMS = Set.of(
            "xin chao", "chao ban", "chao bot", "du an", "bao nhieu", "chua xong", "chua hoan",
            "cong viec", "goi y", "chia nho", "chia task", "tao task", "them task", "cap nhat",
            "phan ra", "qua han", "ai dang", "so luong", "giao cho", "ho tro", "hom nay",
            "tuan nay", "tuan truoc", "con bao", "con may", "hoan thanh", "phu trach",
            "khong co", "chua giao", "cua toi");

    /** Common English function and DevFlow query words (lowercase ASCII). */
    private static final Set<String> EN_WORDS = Set.of(
            "how", "many", "much", "what", "who", "where", "when", "why", "which", "whose",
            "are", "is", "was", "were", "be", "been", "being", "am", "the", "this", "that",
            "these", "those", "does", "do", "did", "have", "has", "had", "will", "would", "could",
            "should", "can", "hello", "hi", "hey", "greetings", "morning", "afternoon", "evening",
            "please", "thanks", "thank", "break", "down", "breakdown", "split", "decompose",
            "divide", "create", "generate", "suggest", "propose", "list", "show", "tell", "give",
            "find", "count", "check", "summarize", "explain", "fix", "add", "delete", "update",
            "assign", "close", "me", "my", "mine", "our", "your", "you", "we", "they", "them",
            "it", "him", "her", "us", "he", "she", "yes", "no", "left", "remaining", "open",
            "overdue", "late", "assigned", "unassigned", "working", "doing", "done", "finished",
            "completed", "pending", "blocked", "with", "without", "for", "from", "into", "about",
            "under", "over", "between", "except", "not", "and", "or", "but", "by", "of", "in",
            "on", "to", "at", "status", "summary", "tasks", "subtasks", "cards", "tickets",
            "issues", "feature", "project", "board", "day", "today", "tomorrow", "yesterday",
            "week", "month", "next", "last", "due", "deadline", "all", "any", "still", "yet",
            "only", "help");

    private LanguageDetector() {
    }

    /**
     * Detects whether {@code text} is predominantly Vietnamese ({@link Language#VI}) or English
     * ({@link Language#EN}). Returns {@link Language#EN} for {@code null}, blank, neutral, or tied text.
     */
    public static Language detect(String text) {
        if (text == null || text.isBlank()) {
            return Language.EN;
        }
        String nfc = isAscii(text) ? text : Normalizer.normalize(text, Normalizer.Form.NFC);
        int viScore = 0;
        int enScore = 0;
        int tokenIndex = 0;
        String prevAscii = null;

        int len = nfc.length();
        int i = 0;
        while (i < len) {
            int cp = nfc.codePointAt(i);
            if (!Character.isLetter(cp)) {
                i += Character.charCount(cp);
                continue;
            }
            int start = i;
            boolean startsUpper = Character.isUpperCase(cp);
            while (i < len && Character.isLetter(nfc.codePointAt(i))) {
                i += Character.charCount(nfc.codePointAt(i));
            }
            String token = nfc.substring(start, i);
            String lower = token.toLowerCase(Locale.ROOT);
            String ascii = foldToAscii(lower);
            boolean hasUniqueVi = containsUniqueVietnameseChar(lower);

            if (VI_ACCENTED_WORDS.contains(lower)) {
                viScore += hasUniqueVi ? 3 : 2;
            } else if (hasUniqueVi) {
                // Down-weight mid-sentence TitleCase tokens (e.g. Vietnamese proper names in English queries).
                viScore += (startsUpper && tokenIndex > 0) ? 1 : 3;
            } else if (VI_ASCII_WORDS.contains(ascii)) {
                viScore += 2;
            }

            if (EN_WORDS.contains(lower)) {
                enScore += 2;
            }
            if (prevAscii != null && VI_ASCII_BIGRAMS.contains(prevAscii + " " + ascii)) {
                viScore += 4;
            }

            prevAscii = ascii;
            tokenIndex++;
        }
        return viScore > enScore ? Language.VI : Language.EN;
    }

    private static boolean containsUniqueVietnameseChar(String lowerNfc) {
        int len = lowerNfc.length();
        for (int i = 0; i < len; ) {
            int cp = lowerNfc.codePointAt(i);
            if (cp == '\u0111' || cp == '\u0103' || cp == '\u01A1' || cp == '\u01B0'
                    || (cp >= VI_EXTENDED_MIN && cp <= VI_EXTENDED_MAX)) {
                return true;
            }
            i += Character.charCount(cp);
        }
        return false;
    }

    private static String foldToAscii(String lower) {
        if (isAscii(lower)) {
            return lower;
        }
        String decomposed = Normalizer.normalize(lower, Normalizer.Form.NFD);
        return COMBINING_MARKS.matcher(decomposed).replaceAll("").replace('\u0111', 'd');
    }

    private static boolean isAscii(String text) {
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) >= 0x80) {
                return false;
            }
        }
        return true;
    }
}
