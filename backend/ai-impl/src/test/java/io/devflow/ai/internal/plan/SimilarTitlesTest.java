package io.devflow.ai.internal.plan;

import static org.assertj.core.api.Assertions.assertThat;

import io.devflow.board.api.ProjectFacts;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class SimilarTitlesTest {

    private record Pair(boolean same, String request, String title) {
    }

    @Test
    void theThresholdFindsMostLabelledPairsAndIsRarelyWrong() throws IOException {
        List<Pair> pairs = pairs();
        List<Pair> found = pairs.stream().filter(pair -> similar(pair.request(), pair.title())).toList();
        List<Pair> wrong = found.stream().filter(pair -> !pair.same()).toList();
        List<Pair> missed = pairs.stream().filter(pair -> pair.same() && !found.contains(pair)).toList();
        double right = found.size() - wrong.size();
        double precision = right / found.size();
        double recall = right / (right + missed.size());
        System.out.printf("Similar titles: %d pairs, precision %.3f, recall %.3f%nwrong %s%nmissed %s%n", pairs.size(),
                precision, recall, wrong, missed);

        assertThat(pairs).hasSizeGreaterThanOrEqualTo(60);
        assertThat(precision).isGreaterThanOrEqualTo(0.93);
        assertThat(recall).isGreaterThanOrEqualTo(0.85);
    }

    @Test
    void aTitleIsFoundInARequestThatIsASentence() {
        assertThat(similar("Thanh toán VNPay", "Thanh toán VNPay")).isTrue();
        assertThat(similar("Làm giúp mình chức năng thanh toán VNPay", "Thanh toán VNPay")).isTrue();
        assertThat(similar("Thanh toán VNPay. " + "Khách chọn cách trả tiền. ".repeat(100), "Thanh toán VNPay"))
                .isTrue();
        assertThat(similar("Hoàn tiền đơn thanh toán VNPay", "Thanh toán VNPay")).isFalse();
        assertThat(similar("Đăng nhập bằng Google", "Đăng nhập")).isFalse();
    }

    @Test
    void otherScriptsAreComparedAndNotReducedToNothing() {
        assertThat(similar("支付 API", "支付 API")).isTrue();
        assertThat(similar("退款 API", "支付 API")).isFalse();
        assertThat(similar("!!!", "???")).isFalse();
        assertThat(similar("a ".repeat(2_000), "Thanh toán VNPay")).isFalse();
    }

    @Test
    void theClosestFloorKeepsOnlyNearTitles() {
        assertThat(SimilarTitles.CLOSEST_FLOOR).isEqualTo(0.25);
        assertThat(new SimilarTitles("Thanh toán VNPay", List.of(task("Trang giỏ hàng", "TODO"))).closest(5))
                .isEmpty();
        assertThat(new SimilarTitles("Thanh toán VNPay", List.of(task("Thanh toán VNPay", "TODO"))).closest(5))
                .hasSize(1);
    }

    @Test
    void theClosestFloorStatesHowManyLabelledPairsItKeeps() throws IOException {
        List<Pair> pairs = pairs();
        List<Pair> kept = pairs.stream()
                .filter(pair -> !new SimilarTitles(pair.request(), List.of(task(pair.title(), "TODO")))
                        .closest(5).isEmpty())
                .toList();
        List<Pair> keptSame = kept.stream().filter(Pair::same).toList();
        List<Pair> keptOther = kept.stream().filter(pair -> !pair.same()).toList();
        System.out.printf("Similar titles: closest floor %.2f keeps %d of %d labelled pairs (%d same, %d other)%n",
                SimilarTitles.CLOSEST_FLOOR, kept.size(), pairs.size(), keptSame.size(), keptOther.size());

        assertThat(kept).hasSize(96);
        assertThat(keptSame).hasSize(54);
        assertThat(keptOther).hasSize(42);
    }

    @Test
    void openTasksComeFirstAndTheListIsShort() {
        var tasks = IntStream.range(0, 9).mapToObj(i -> task("Thanh toán VNPay", i < 6 ? "DONE" : "TODO")).toList();

        assertThat(new SimilarTitles("Thanh toán VNPay", tasks).similar(5)).extracting(ProjectFacts.Task::status)
                .containsExactly("TODO", "TODO", "TODO", "DONE", "DONE");
    }

    @Test
    void aLargeWorkspaceIsSearchedQuickly() {
        String request = "Làm giúp mình chức năng thanh toán VNPay cho đơn hàng trên web. ".repeat(60);
        var tasks = IntStream.range(0, 2_000)
                .mapToObj(i -> task("Sửa lỗi hiển thị trang quản lý đơn hàng của khách số " + i, "TODO")).toList();
        long best = Long.MAX_VALUE;
        for (int run = 0; run < 10; run++) {
            long start = System.nanoTime();
            new SimilarTitles(request, tasks).similar(5);
            best = Math.min(best, System.nanoTime() - start);
        }
        System.out.printf("Similar titles: 2000 titles in %.1f ms%n", best / 1e6);
        assertThat(best).isLessThan(100_000_000L);
    }

    private static boolean similar(String request, String title) {
        return !new SimilarTitles(request, List.of(task(title, "TODO"))).similar(5).isEmpty();
    }

    static ProjectFacts.Task task(String title, String status) {
        return new ProjectFacts.Task(UUID.randomUUID(), "T-1", title, PlanServiceTest.BOARD, status, List.of(), null,
                "MEDIUM", null, null, null, List.of(), List.of());
    }

    private static List<Pair> pairs() throws IOException {
        try (var file = SimilarTitlesTest.class.getResourceAsStream("/plan/title-pairs.txt")) {
            return new String(file.readAllBytes(), StandardCharsets.UTF_8).lines().filter(line -> !line.startsWith("#"))
                    .map(line -> line.split(" \\| ")).map(part -> new Pair(part[0].equals("same"), part[1], part[2]))
                    .toList();
        }
    }
}
