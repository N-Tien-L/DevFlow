package io.devflow.board.internal;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Deterministic base-36 ({@code 0-9a-z}) fractional LexoRank generator for O(1)-row backlog ordering.
 *
 * <p>Canonical invariants preserved by every generated key:
 * <ul>
 *   <li>Alphabet is strictly {@code [0-9a-z]} so Java {@link String#compareTo} matches ASCII / PostgreSQL
 *       {@code COLLATE "C"} byte order.</li>
 *   <li>Every generated rank has length {@code >= 6} and is strictly greater than {@code "000000"}.</li>
 *   <li>Any generated rank longer than {@code 6} characters never ends with {@code '0'}, guaranteeing that no
 *       canonical pair {@code (a, b)} with {@code a < b} can ever degenerate to {@code b = a + "0+"}.</li>
 *   <li>When a computed midpoint exceeds {@link #MAX_RANK_LENGTH} (48 characters), callers rebalance the board's
 *       active backlog ranks under the Board write lock so values never approach the {@code VARCHAR(64)} limit.</li>
 * </ul>
 */
public final class LexoRankUtil {

    public static final int RADIX = 36;
    public static final int INITIAL_WIDTH = 6;
    public static final int MAX_RANK_LENGTH = 48;

    private static final String ALPHABET = "0123456789abcdefghijklmnopqrstuvwxyz";
    private static final String MIN_SENTINEL = "000000";
    private static final String MAX_SIX = "zzzzzz";
    private static final long INITIAL_STEP = 36L; // '10' in base-36
    private static final long MAX_SIX_SPACE = 2_176_782_336L; // 36^6
    private static final BigInteger TWO = BigInteger.valueOf(2);

    private LexoRankUtil() {}

    /** Returns the spaced initial rank for a zero-based index: {@code 0 -> "000010", 1 -> "000020", ...}. */
    public static String initialRank(int zeroBasedIndex) {
        if (zeroBasedIndex < 0) {
            throw new IllegalArgumentException("zeroBasedIndex must be non-negative");
        }
        BigInteger value = BigInteger.valueOf((long) zeroBasedIndex + 1L)
                .multiply(BigInteger.valueOf(INITIAL_STEP));
        String encoded = value.toString(RADIX);
        if (encoded.length() < INITIAL_WIDTH) {
            return "0".repeat(INITIAL_WIDTH - encoded.length()) + encoded;
        }
        return encoded;
    }

    /** Generates {@code count} strictly increasing, evenly spaced initial backlog ranks. */
    public static List<String> generateInitialRanks(int count) {
        if (count < 0) {
            throw new IllegalArgumentException("count must be non-negative");
        }
        List<String> ranks = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            ranks.add(initialRank(i));
        }
        return ranks;
    }

    /** Returns {@code true} if {@code rank} is absent, invalid, or exceeds the rebalance threshold (48 chars). */
    public static boolean needsRebalance(String rank) {
        return rank == null || rank.isEmpty() || rank.length() > MAX_RANK_LENGTH || !isValidRank(rank);
    }

    /** Validates that {@code rank} is a non-empty lowercase base-36 string up to 64 characters. */
    public static boolean isValidRank(String rank) {
        if (rank == null || rank.isEmpty() || rank.length() > 64) {
            return false;
        }
        for (int i = 0; i < rank.length(); i++) {
            char c = rank.charAt(i);
            boolean digit = c >= '0' && c <= '9';
            boolean lower = c >= 'a' && c <= 'z';
            if (!digit && !lower) {
                return false;
            }
        }
        return true;
    }

    /**
     * Attempts to compute a strictly ordered rank between {@code before} and {@code after}, returning
     * {@link Optional#empty()} when no key can be placed within {@link #MAX_RANK_LENGTH} characters (signaling
     * callers to perform a bounded board-locked rebalance).
     */
    public static Optional<String> tryBetween(String before, String after) {
        if (before != null && !isValidRank(before)) {
            throw new IllegalArgumentException("Invalid before rank");
        }
        if (after != null && !isValidRank(after)) {
            throw new IllegalArgumentException("Invalid after rank");
        }
        if (before != null && after != null && before.compareTo(after) >= 0) {
            throw new IllegalArgumentException("before rank must be strictly less than after rank");
        }
        if (before != null && after != null && isZeroExtendedPrefix(before, after)) {
            return Optional.empty();
        }
        if (before == null && after != null && isAllZeros(after)) {
            return Optional.empty();
        }
        String candidate = between(before, after);
        if (needsRebalance(candidate)) {
            return Optional.empty();
        }
        return Optional.of(candidate);
    }

    /**
     * Computes a strictly ordered fractional base-36 key between {@code before} (nullable for prepend) and
     * {@code after} (nullable for append).
     */
    public static String between(String before, String after) {
        if (before != null && !isValidRank(before)) {
            throw new IllegalArgumentException("Invalid before rank");
        }
        if (after != null && !isValidRank(after)) {
            throw new IllegalArgumentException("Invalid after rank");
        }
        if (before == null && after == null) {
            return initialRank(0);
        }
        if (before == null) {
            return prependBefore(after);
        }
        if (after == null) {
            return appendAfter(before);
        }
        if (before.compareTo(after) >= 0) {
            throw new IllegalArgumentException("before rank must be strictly less than after rank");
        }
        if (isZeroExtendedPrefix(before, after)) {
            throw new IllegalArgumentException("No lexicographic key exists between a rank and its zero-padded extension");
        }
        return midpoint(before, after);
    }

    private static String prependBefore(String after) {
        if (isAllZeros(after)) {
            throw new IllegalArgumentException("Cannot prepend before an all-zero rank");
        }
        int width = Math.max(INITIAL_WIDTH, after.length());
        String zeroBound = "0".repeat(width);
        if (after.compareTo(MIN_SENTINEL) > 0) {
            return midpoint(MIN_SENTINEL, after);
        }
        return midpoint(zeroBound, after);
    }

    private static String appendAfter(String before) {
        String paddedPrefix = padRight(before, INITIAL_WIDTH).substring(0, INITIAL_WIDTH);
        long prefixVal = Long.parseLong(paddedPrefix, RADIX);
        long nextSlot = ((prefixVal / INITIAL_STEP) + 1L) * INITIAL_STEP;
        if (nextSlot < MAX_SIX_SPACE) {
            String candidate = formatFixed(BigInteger.valueOf(nextSlot), INITIAL_WIDTH);
            if (candidate.compareTo(before) > 0) {
                return candidate;
            }
        }
        if (before.compareTo(MAX_SIX) < 0) {
            return midpoint(before, MAX_SIX);
        }
        return before + "i";
    }

    private static String midpoint(String before, String after) {
        int len = Math.max(INITIAL_WIDTH, Math.max(before.length(), after.length()));
        String leftPadded = padRight(before, len);
        String rightPadded = padRight(after, len);

        BigInteger leftVal = new BigInteger(leftPadded, RADIX);
        BigInteger rightVal = new BigInteger(rightPadded, RADIX);
        BigInteger diff = rightVal.subtract(leftVal);

        if (diff.compareTo(BigInteger.ONE) > 0) {
            BigInteger midVal = leftVal.add(rightVal).divide(TWO);
            String candidate = formatFixed(midVal, len);
            candidate = stripTrailingZerosBeyondMinWidth(candidate);
            if (candidate.compareTo(before) > 0 && candidate.compareTo(after) < 0) {
                return candidate;
            }
        }

        // Adjacent values (diff == 1): extend leftPadded by midpoint digit 'i' (18 in base-36).
        return leftPadded + ALPHABET.charAt(RADIX / 2);
    }

    private static String padRight(String value, int length) {
        if (value.length() >= length) {
            return value;
        }
        return value + "0".repeat(length - value.length());
    }

    private static String formatFixed(BigInteger value, int width) {
        String raw = value.toString(RADIX);
        if (raw.length() < width) {
            return "0".repeat(width - raw.length()) + raw;
        }
        return raw;
    }

    private static String stripTrailingZerosBeyondMinWidth(String value) {
        int end = value.length();
        while (end > INITIAL_WIDTH && value.charAt(end - 1) == '0') {
            end--;
        }
        return value.substring(0, end);
    }

    private static boolean isAllZeros(String value) {
        for (int i = 0; i < value.length(); i++) {
            if (value.charAt(i) != '0') {
                return false;
            }
        }
        return true;
    }

    private static boolean isZeroExtendedPrefix(String shorter, String longer) {
        if (longer.length() <= shorter.length() || !longer.startsWith(shorter)) {
            return false;
        }
        for (int i = shorter.length(); i < longer.length(); i++) {
            if (longer.charAt(i) != '0') {
                return false;
            }
        }
        return true;
    }
}
