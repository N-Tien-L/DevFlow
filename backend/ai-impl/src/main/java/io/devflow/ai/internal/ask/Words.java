package io.devflow.ai.internal.ask;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

/**
 * The words of one question. Rules take the words they understand; what nobody took was not understood.
 *
 * <p>Rules are written without accents. A word typed with accents that is not in {@link #VOCABULARY} keeps them, so it
 * cannot be mistaken for a word of a rule: "gặp" is not "gấp", and "Lâm" is not "làm".
 */
final class Words {
    static final String TAKEN = "|";
    static final String FILLER = "_";
    static final String PERSON = "@p";
    static final String ME = "@me";

    private static final Pattern WORD = Pattern.compile("[tT]-\\d{1,9}(?![\\p{L}\\p{N}])|[\\p{L}\\p{M}\\p{N}#]+");
    private static final String VOCABULARY = """
            việc công nhiệm vụ các những nào gì cái của và là ở trong trên thuộc có được đang đã sẽ cho xem biết hỏi hãy
            giúp vui lòng làm ơn muốn cần phải liệt kê tìm danh sách tất cả toàn bộ bao nhiêu mấy tổng số lượng
            thế thì sao vậy mà còn lại với ạ à nhé nhỉ hiện tại giờ dự án này nay người ai
            chưa không xong hoàn thành tất rồi hết vẫn dở dang mở đóng tồn đọng bắt đầu động đến thực hiện tiến hành
            xử lý triển khai duyệt mới vừa gần đây qua tuần ngày hôm vòng ba nữa sắp hạn chót đặt quá trễ bị
            giao phân gán nhận phụ trách giữ đảm khẩn cấp gấp bách ưu tiên cao quan trọng mức độ trung bình thường thấp
            ngoài vào nằm xếp sau tiếp theo kế chạy lỗi hỏng đỏ thất bại chặn khác nhãn gắn mang thẻ
            về liên chữ từ tiêu đề thay đổi cập nhật tin xảy ra kịp đúng tiến về đích liệu chúng ta nhóm đội cột
            trạng thái""";
    private static final Map<String, String> KNOWN = known();

    /** @param to index after the last word */
    record Span(int from, int to) {
    }

    /** A word prepared once for many comparisons. */
    record Folded(String fold, String letters, boolean marked) {
        static Folded of(String word) {
            return new Folded(Folding.fold(word), Words.letters(word), Words.marked(word));
        }
    }

    private final List<Folded> folded = new ArrayList<>();
    private final List<String> shown = new ArrayList<>();
    private final List<String> lower = new ArrayList<>();
    private final List<String> words = new ArrayList<>();
    private final List<String> state = new ArrayList<>();
    private boolean accented;

    /** @param parts pieces of the question; what stood between two pieces counts as taken */
    Words(String... parts) {
        for (int part = 0; part < parts.length; part++) {
            if (part > 0) {
                add("", "", TAKEN);
                state.set(size() - 1, TAKEN);
            }
            Matcher word = WORD.matcher(Normalizer.normalize(parts[part], Normalizer.Form.NFC));
            while (word.find()) {
                String small = word.group().toLowerCase(Locale.ROOT);
                accented |= marked(small);
                add(word.group(), small, canonical(small));
            }
        }
    }

    private void add(String text, String small, String word) {
        shown.add(text);
        lower.add(small);
        folded.add(Folded.of(small));
        words.add(word);
        state.add(null);
    }

    /** A pattern for whole words. Words are separated by one space, with one before the first and after the last. */
    static Pattern pattern(String words) {
        return Pattern.compile("(?<= )(?:" + words + ")(?= )");
    }

    int size() {
        return words.size();
    }

    /** Whether the writer uses accents at all. */
    boolean accented() {
        return accented;
    }

    String word(int index) {
        return index < 0 || index >= size() ? "" : words.get(index);
    }

    Folded folded(int index) {
        return folded.get(index);
    }

    boolean free(int index) {
        return index >= 0 && index < size() && state.get(index) == null;
    }

    boolean filler(int index) {
        return index >= 0 && index < size() && FILLER.equals(state.get(index));
    }

    boolean taken(int index) {
        return !free(index) && !filler(index);
    }

    boolean has(Pattern pattern) {
        return pattern.matcher(line()).find();
    }

    /** The first match, or {@code null}. */
    Span find(Pattern pattern) {
        String line = line();
        Matcher match = pattern.matcher(line);
        if (!match.find()) {
            return null;
        }
        int from = spaces(line.substring(0, match.start())) - 1;
        return new Span(from, from + spaces(match.group()) + 1);
    }

    /** Marks the first match and returns it, or {@code null}. */
    Span take(Pattern pattern, String mark) {
        Span span = find(pattern);
        if (span != null) {
            take(span.from(), span.to(), mark);
        }
        return span;
    }

    private static int spaces(String text) {
        return (int) text.chars().filter(c -> c == ' ').count();
    }

    void takeAll(Pattern pattern, String mark) {
        while (take(pattern, mark) != null) {
            // Every round takes at least one word.
        }
    }

    void take(int from, int to, String mark) {
        for (int i = from; i < to; i++) {
            state.set(i, mark);
        }
    }

    String text(Span span) {
        return text(span.from(), span.to());
    }

    /** The words as typed. */
    String text(int from, int to) {
        return String.join(" ", shown.subList(from, to)).strip();
    }

    /** What nobody took, as typed. */
    String rest() {
        var rest = new ArrayList<String>();
        for (int i = 0; i < size(); i++) {
            if (free(i)) {
                rest.add(shown.get(i));
            }
        }
        return String.join(" ", rest);
    }

    private String line() {
        var line = new StringBuilder(" ");
        for (int i = 0; i < size(); i++) {
            line.append(state.get(i) == null ? words.get(i) : state.get(i)).append(' ');
        }
        return line.toString();
    }

    /** Whether a typed word is the given one. Without accents it matches any, unless {@code strict}. */
    static boolean same(Folded typed, Folded other, boolean strict) {
        return typed.fold().equals(other.fold())
                && (typed.letters().equals(other.letters()) || !strict && !typed.marked());
    }

    static List<Folded> folded(String text) {
        return split(text).stream().map(Folded::of).toList();
    }

    static List<String> split(String text) {
        return WORD.matcher(Normalizer.normalize(text, Normalizer.Form.NFC).toLowerCase(Locale.ROOT)).results()
                .map(result -> result.group()).toList();
    }

    static boolean marked(String word) {
        return !Folding.fold(word).equals(word);
    }

    /** Whether the word belongs to the language of the rules, so it is no name. */
    boolean known(int index) {
        return accented ? KNOWN.containsKey(letters(lower.get(index))) : KNOWN.containsValue(words.get(index));
    }

    private static String canonical(String word) {
        if (!marked(word)) {
            return word;
        }
        return KNOWN.getOrDefault(letters(word), word);
    }

    /** The letters, then the accents in a fixed order, so "hoà" equals "hòa". */
    private static String letters(String word) {
        int[] parts = Normalizer.normalize(word, Normalizer.Form.NFD).chars().toArray();
        var letters = new StringBuilder();
        IntStream.of(parts).filter(c -> !isAccent(c)).forEach(c -> letters.append((char) c));
        IntStream.of(parts).filter(Words::isAccent).sorted().forEach(c -> letters.append((char) c));
        return letters.toString();
    }

    private static boolean isAccent(int c) {
        return Character.getType(c) == Character.NON_SPACING_MARK;
    }

    private static Map<String, String> known() {
        var known = new HashMap<String, String>();
        for (String word : VOCABULARY.split("\\s+")) {
            known.put(letters(word), Folding.fold(word));
        }
        known.put(letters("tôi"), ME);
        known.put(letters("mình"), ME);
        known.put(letters("tớ"), ME);
        known.put(letters("thẻ"), "viec");
        return Map.copyOf(known);
    }
}
