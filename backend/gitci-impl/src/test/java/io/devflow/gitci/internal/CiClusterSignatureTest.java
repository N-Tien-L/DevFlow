package io.devflow.gitci.internal;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class CiClusterSignatureTest {
    @Test
    void requiresMoreEvidenceThanAGenericErrorMarker() {
        assertThat(CiClusterSignature.extract("Error: first cause")).isNull();
        assertThat(CiClusterSignature.extract("Exception: unrelated cause")).isNull();
        assertThat(CiClusterSignature.extract("java.lang.Exception: generic")).isNull();
        assertThat(CiClusterSignature.extract("Error: generic\nCaused by: ValueError: specific"))
                .isEqualTo(CiClusterSignature.extract("ValueError: specific"));
        assertThat(CiClusterSignature.extract("Error: generic\n at java.lang.Thread.run(Thread.java:1)"))
                .isNotNull();
    }

    @Test
    void hashesTheSameSymbolsOnLinuxAndWindows() {
        var linux = CiClusterSignature.extract("""
                2026-12-14T01:02:03.456Z ##[error]java.lang.IllegalStateException: request 018a1e6f-38a8-4faf-908e-714b85317ef5
                    at com.example.Worker.run(/home/alice/project/Worker.java:22:4)
                    at com.example.Task.start(Task.java:30)
                """);
        var windows = CiClusterSignature.extract("""
                \u001b[31mException in thread "worker-15" java.lang.IllegalStateException: request 992410\u001b[0m
                    at com.example.Worker.run(C:\\Users\\bob\\repo\\Worker.java:88:10)
                    at com.example.Task.start(Task.java:60)
                """);
        assertThat(linux.hash()).isEqualTo(windows.hash())
                .isEqualTo("ded603996c161242709f0cef794d4734b96edfa147da59a983dbc14ac22d3365");
        assertThat(linux.version()).isEqualTo(1);
        assertThat(linux.exportSignature()).isNull();
        assertThat(linux.safeLabel()).isEqualTo("IllegalStateException");
        assertThat(CiClusterSignature.extract("java.lang.IllegalStateException").hash())
                .isEqualTo(CiClusterSignature.extract("java.lang.IllegalStateException: another message").hash());
    }

    @Test
    void preservesCaseAndFrameOrderAndLimitsToFiveFrames() {
        String trace = "ValueError: message\n    at app.Foo.run(Foo.java:1)\n    at app.Bar.run(Bar.java:2)\n";
        var signature = CiClusterSignature.extract(trace);
        assertThat(CiClusterSignature.extract(trace.replace("Foo", "foo")).hash()).isNotEqualTo(signature.hash());
        assertThat(CiClusterSignature.extract(trace.lines().toList().getFirst()
                + "\n    at app.Bar.run(Bar.java:2)\n    at app.Foo.run(Foo.java:1)").hash()).isNotEqualTo(signature.hash());
        String firstFive = trace + " at app.C.run(C.java:1)\n at app.D.run(D.java:1)\n at app.E.run(E.java:1)\n";
        assertThat(CiClusterSignature.extract(firstFive + " at app.F.run(F.java:1)").hash())
                .isEqualTo(CiClusterSignature.extract(firstFive).hash());
    }

    @Test
    void ignoresFreeTextAndSensitiveTokensAndHasLocalOnlyEvidence() {
        assertThat(CiClusterSignature.extract(null)).isNull();
        assertThat(CiClusterSignature.extract("""
                [Failed job 3]
                error: hello alice@example.com http://example.com?token=abc
                at github_pat_AAAAAAAAAAAA.run(Foo.java:1)
                [redacted]
                """)).isNull();
        var local = CiClusterSignature.extract("acme.AccountException: Bob's account token was [redacted]");
        assertThat(local.hash()).matches("[a-f0-9]{64}");
        assertThat(local.exportSignature()).isNull();
        assertThat(local.safeLabel()).isEqualTo("CI failure");
        assertThat(CiClusterSignature.extract("##[error]TS2322: types don't match")).isNotNull();
        assertThat(CiClusterSignature.extract("""
                TypeError: secret payload
                  at java.lang.Thread.run(/home/alice/Thread.java:90)
                """).exportSignature()).isEqualTo("error TypeError\nat java.lang.Thread.run");
    }
}
