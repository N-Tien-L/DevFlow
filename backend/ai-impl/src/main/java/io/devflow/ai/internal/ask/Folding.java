package io.devflow.ai.internal.ask;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

/** Reduces text to what is compared: lower case ASCII words without accents. */
public final class Folding {
    private static final Pattern MARKS = Pattern.compile("\\p{M}+");
    private static final Pattern OTHER = Pattern.compile("[^a-z0-9#-]+");

    private Folding() {
    }

    public static String fold(String text) {
        String plain = MARKS.matcher(Normalizer.normalize(text, Normalizer.Form.NFD)).replaceAll("")
                .replace('đ', 'd').replace('Đ', 'D').toLowerCase(Locale.ROOT);
        return OTHER.matcher(plain).replaceAll(" ").trim();
    }
}
