package io.devflow.board.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** Unit tests for {@link LexoRankUtil} fractional base-36 ordering, boundaries, and rebalance triggers. */
class LexoRankUtilTest {

    @Test
    void generatesSpacedInitialRanksInStrictLexicographicOrder() {
        List<String> ranks = LexoRankUtil.generateInitialRanks(100);
        assertThat(ranks).hasSize(100);
        assertThat(ranks.get(0)).isEqualTo("000010");
        assertThat(ranks.get(1)).isEqualTo("000020");
        assertThat(ranks.get(9)).isEqualTo("0000a0");
        assertThat(ranks.get(35)).isEqualTo("000100");
        for (int i = 1; i < ranks.size(); i++) {
            assertThat(ranks.get(i - 1)).isLessThan(ranks.get(i));
            assertThat(LexoRankUtil.isValidRank(ranks.get(i))).isTrue();
            assertThat(LexoRankUtil.needsRebalance(ranks.get(i))).isFalse();
        }
    }

    @Test
    void computesDeterministicMidpointsBetweenNeighbors() {
        String a = LexoRankUtil.initialRank(0); // 000010
        String b = LexoRankUtil.initialRank(1); // 000020

        String mid = LexoRankUtil.between(a, b);
        assertThat(mid).isEqualTo("00001i");
        assertThat(a).isLessThan(mid);
        assertThat(mid).isLessThan(b);

        String leftMid = LexoRankUtil.between(a, mid);
        String rightMid = LexoRankUtil.between(mid, b);
        assertThat(a).isLessThan(leftMid);
        assertThat(leftMid).isLessThan(mid);
        assertThat(mid).isLessThan(rightMid);
        assertThat(rightMid).isLessThan(b);
    }

    @Test
    void handlesEmptyPrependAndAppendBoundaries() {
        assertThat(LexoRankUtil.between(null, null)).isEqualTo("000010");

        String first = "000010";
        String prepended = LexoRankUtil.between(null, first);
        assertThat(prepended).isLessThan(first);
        assertThat(prepended).isGreaterThan("000000");

        String prependedAgain = LexoRankUtil.between(null, prepended);
        assertThat(prependedAgain).isLessThan(prepended);
        assertThat(prependedAgain).isGreaterThan("000000");

        String appended = LexoRankUtil.between("000010", null);
        assertThat(appended).isEqualTo("000020");
        assertThat(appended).isGreaterThan("000010");

        String appendedAfterMid = LexoRankUtil.between("00001i", null);
        assertThat(appendedAfterMid).isEqualTo("000020");

        String appendedNearTop = LexoRankUtil.between("zzzzz0", null);
        assertThat(appendedNearTop).isGreaterThan("zzzzz0");
        assertThat(LexoRankUtil.isValidRank(appendedNearTop)).isTrue();
    }

    @Test
    void triggersRebalanceSignalWhenRepeatedInsertionsExceedMaxLength() {
        String left = "000010";
        String right = "000020";
        List<String> inserted = new ArrayList<>();
        boolean hitRebalance = false;

        for (int i = 0; i < 300; i++) {
            Optional<String> candidate = LexoRankUtil.tryBetween(left, right);
            if (candidate.isEmpty()) {
                hitRebalance = true;
                String raw = LexoRankUtil.between(left, right);
                assertThat(raw.length()).isGreaterThan(LexoRankUtil.MAX_RANK_LENGTH);
                assertThat(LexoRankUtil.needsRebalance(raw)).isTrue();
                assertThat(left).isLessThan(raw);
                assertThat(raw).isLessThan(right);
                break;
            }
            String next = candidate.get();
            assertThat(left).isLessThan(next);
            assertThat(next).isLessThan(right);
            assertThat(next.length()).isLessThanOrEqualTo(LexoRankUtil.MAX_RANK_LENGTH);
            inserted.add(next);
            right = next;
        }

        assertThat(hitRebalance).isTrue();
        assertThat(inserted).hasSizeGreaterThan(100);

        List<String> sorted = new ArrayList<>(inserted);
        sorted.sort(Comparator.naturalOrder());
        List<String> expectedAscending = inserted.reversed();
        assertThat(sorted).containsExactlyElementsOf(expectedAscending);
    }

    @Test
    void handlesRepeatedPrependsAndTriggersRebalanceBeforeOverflow() {
        String current = "000010";
        boolean hitRebalance = false;
        for (int i = 0; i < 300; i++) {
            Optional<String> candidate = LexoRankUtil.tryBetween(null, current);
            if (candidate.isEmpty()) {
                hitRebalance = true;
                break;
            }
            String prev = candidate.get();
            assertThat(prev).isLessThan(current);
            current = prev;
        }
        assertThat(hitRebalance).isTrue();
    }

    @Test
    void rejectsReversedOrMalformedRanksAndSignalsRebalanceForZeroExtendedPair() {
        assertThatThrownBy(() -> LexoRankUtil.between("000020", "000010"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> LexoRankUtil.between("000010", "000010"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> LexoRankUtil.between("00001A", "000020"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> LexoRankUtil.between("", "000020"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(LexoRankUtil.tryBetween("000010", "0000100")).isEmpty();
        assertThat(LexoRankUtil.tryBetween(null, "000000")).isEmpty();
    }
}
