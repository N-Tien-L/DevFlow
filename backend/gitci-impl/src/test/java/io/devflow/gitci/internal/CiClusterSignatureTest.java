package io.devflow.gitci.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class CiClusterSignatureTest {
    @Test
    void extractsVersionTwoAndSelectsInnermostCausedBy() {
        String chained = """
                org.springframework.web.util.NestedServletException: Request processing failed
                    at com.acme.web.OrderController.create(OrderController.java:42)
                Caused by: java.sql.SQLTransientConnectionException: timeout after 30s
                    at com.acme.db.Pool.acquire(Pool.java:18)
                Caused by: java.net.ConnectException: Connection refused to 10.0.1.5:5432
                    at com.acme.net.SocketClient.open(SocketClient.java:91) ~[app.jar:1.0]
                """;
        var sig = CiClusterSignature.extract(chained);
        assertThat(sig).isNotNull();
        assertThat(sig.version()).isEqualTo(2);
        assertThat(sig.hash()).matches("[0-9a-f]{64}");
        assertThat(sig.safeLabel()).isEqualTo("ConnectException");
        assertThat(sig.exportSignature())
                .startsWith("error ConnectException: Connection refused to <HOST>")
                .contains("\nat net.SocketClient.open")
                .doesNotContain("OrderController")
                .doesNotContain("10.0.1.5");

        assertThat(CiClusterSignature.extract("Error: generic\nCaused by: ValueError: specific"))
                .isEqualTo(CiClusterSignature.extract("ValueError: specific"));
    }

    @Test
    void hashesTheSameSymbolsOnLinuxAndWindowsWhenOnlyDynamicTokensDiffer() {
        var linux = CiClusterSignature.extract("""
                2026-12-14T01:02:03.456Z ##[error]java.lang.IllegalStateException: request 018a1e6f-38a8-4faf-908e-714b85317ef5
                    at com.example.Worker$1.run(/home/alice/project/Worker.java:22:4)
                    at com.sun.proxy.$Proxy42.execute(Unknown Source)
                """);
        var windows = CiClusterSignature.extract("""
                \u001b[31mException in thread "worker-15" java.lang.IllegalStateException: request ffffffff-1111-2222-3333-444444444444\u001b[0m
                    at com.example.Worker$9.run(C:\\Users\\bob\\repo\\Worker.java:88:10)
                    at com.sun.proxy.$Proxy99.execute(Unknown Source)
                """);
        assertThat(linux).isNotNull();
        assertThat(windows).isNotNull();
        assertThat(linux.version()).isEqualTo(2);
        assertThat(linux.hash()).isEqualTo(windows.hash());
        assertThat(linux.exportSignature()).isEqualTo(windows.exportSignature())
                .isEqualTo("error IllegalStateException: request <UUID>\nat example.Worker.run\nat proxy.$Proxy.execute");
        assertThat(linux.safeLabel()).isEqualTo("IllegalStateException");
    }

    @Test
    void exportsMultiLanguageApplicationStackTraces() {
        var springJunit = CiClusterSignature.extract("""
                org.opentest4j.AssertionFailedError: expected 1 but was 2
                    at io.devflow.board.TaskServiceTest.createsTask(TaskServiceTest.java:55)
                    at org.junit.jupiter.engine.descriptor.TestMethodTestDescriptor.invokeTestMethod(TestMethodTestDescriptor.java:214)
                """);
        assertThat(springJunit).isNotNull();
        assertThat(springJunit.exportSignature()).contains("at board.TaskServiceTest.createsTask");

        var python = CiClusterSignature.extract("""
                Traceback (most recent call last):
                  File "/workspace/src/orders.py", line 42, in create_order
                    raise KeyError(user_id)
                  File "C:\\repo\\src\\main.py", line 10, in <module>
                    create_order()
                KeyError: missing
                """);
        assertThat(python).isNotNull();
        assertThat(python.exportSignature())
                .startsWith("error KeyError: missing")
                .contains("\nat orders.py:create_order")
                .contains("\nat main.py:<module>")
                .doesNotContain("/workspace")
                .doesNotContain("line 42");

        var node = CiClusterSignature.extract("""
                TypeError: Cannot read properties of undefined
                    at async handleOrder (/app/src/handler.ts:19:11)
                    at /app/src/server.js:88:5
                    at C:\\repo\\dist\\index.mjs:12:3
                    at file:///app/boot.mjs:4:1
                    at node:internal/process/task_queues:95:5
                """);
        assertThat(node).isNotNull();
        assertThat(node.exportSignature())
                .isEqualTo("""
                        error TypeError
                        at handleOrder
                        at server.js:<anonymous>
                        at index.mjs:<anonymous>
                        at boot.mjs:<anonymous>
                        at task_queues:<anonymous>""");

        var go = CiClusterSignature.extract("""
                runtime.TypeAssertionError: interface conversion
                github.com/devflow/svc/internal/api.(*Server).Handle(0xc00012a000, {0x0, 0x0})
                    /go/src/github.com/devflow/svc/internal/api/server.go:44 +0x12
                main.main()
                    /go/src/github.com/devflow/svc/main.go:10 +0x05
                """);
        assertThat(go).isNotNull();
        assertThat(go.exportSignature())
                .contains("at com/devflow/svc/internal/api.(*Server).Handle")
                .doesNotContain("main.main");

        var rust = CiClusterSignature.extract("""
                CustomError: index out of bounds
                   0: 0x55a1b2c3 - my_crate::engine::eval
                   1: std::panicking::begin_panic_handler
                """);
        assertThat(rust).isNotNull();
        assertThat(rust.exportSignature())
                .contains("at my_crate::engine::eval")
                .contains("at std::panicking::begin_panic_handler");
    }

    @Test
    void filtersBoilerplateWithEmptyGuardCollapsesCyclesAndCapsAtTenFrames() {
        String mixed = """
                NullPointerException: boom
                    at java.awt.EventDispatchThread.run(EventDispatchThread.java:90)
                    at java.lang.reflect.Method.invoke(Method.java:580)
                    at sun.reflect.NativeMethodAccessorImpl.invoke0(Native Method)
                    at jdk.internal.reflect.DirectMethodHandleAccessor.invoke(DirectMethodHandleAccessor.java:103)
                    at java.util.concurrent.ThreadPoolExecutor$Worker.run(ThreadPoolExecutor.java:642)
                    at java.security.AccessController.doPrivileged(AccessController.java:319)
                    at org.netbeans.core.TimableEventQueue.dispatchEvent(TimableEventQueue.java:136)
                    at com.acme.app.RealService.call(RealService.java:17)
                """;
        var filtered = CiClusterSignature.extract(mixed);
        assertThat(filtered).isNotNull();
        assertThat(filtered.exportSignature())
                .isEqualTo("error NullPointerException: boom\nat app.RealService.call");

        String onlyBoilerplate = """
                IllegalStateException: stuck
                    at java.lang.reflect.Method.invoke(Method.java:580)
                    at java.lang.Thread.run(Thread.java:1583)
                """;
        var kept = CiClusterSignature.extract(onlyBoilerplate);
        assertThat(kept).isNotNull();
        assertThat(kept.exportSignature())
                .contains("at reflect.Method.invoke")
                .contains("at lang.Thread.run");

        // Cycle lengths 1 through 5 collapse cleanly.
        assertThat(CiClusterSignature.collapseCycles(List.of("A", "A", "A", "B"))).containsExactly("A", "B");
        assertThat(CiClusterSignature.collapseCycles(List.of("A", "B", "A", "B", "C"))).containsExactly("A", "B", "C");
        assertThat(CiClusterSignature.collapseCycles(List.of("A", "B", "C", "A", "B", "C"))).containsExactly("A", "B", "C");
        assertThat(CiClusterSignature.collapseCycles(List.of("A", "B", "C", "D", "A", "B", "C", "D")))
                .containsExactly("A", "B", "C", "D");
        assertThat(CiClusterSignature.collapseCycles(List.of("A", "B", "C", "D", "E", "A", "B", "C", "D", "E", "F")))
                .containsExactly("A", "B", "C", "D", "E", "F");

        var sb = new StringBuilder("ValueError: many\n");
        for (int i = 1; i <= 14; i++) {
            sb.append("    at com.acme.F").append(i).append(".run(F").append(i).append(".java:1)\n");
        }
        var capped = CiClusterSignature.extract(sb.toString());
        assertThat(capped).isNotNull();
        long frameCount = capped.exportSignature().lines().filter(line -> line.startsWith("at ")).count();
        assertThat(frameCount).isEqualTo(10);
        // Sparse message omitted when > 3 frames.
        assertThat(capped.exportSignature().lines().findFirst().orElse("")).isEqualTo("error ValueError");
    }

    @Test
    void includesSparseMessageUpToThreeFramesAndOmitsAboveThree() {
        String threeFrames = """
                ValueError: timeout on shard 4
                    at com.a.F1.r(F1.java:1)
                    at com.a.F2.r(F2.java:1)
                    at com.a.F3.r(F3.java:1)
                """;
        var withThree = CiClusterSignature.extract(threeFrames);
        assertThat(withThree.exportSignature().lines().findFirst().orElse(""))
                .isEqualTo("error ValueError: timeout on shard <NUM>");

        String fourFramesA = threeFrames + "    at com.a.F4.r(F4.java:1)\n";
        String fourFramesB = fourFramesA.replace("timeout on shard 4", "completely unrelated message");
        assertThat(CiClusterSignature.extract(fourFramesA).hash())
                .isEqualTo(CiClusterSignature.extract(fourFramesB).hash());
        assertThat(CiClusterSignature.extract(fourFramesA).exportSignature().lines().findFirst().orElse(""))
                .isEqualTo("error ValueError");
    }

    @Test
    void redactsSecretsEmailsPathsUrlsAndDistinguishesPureDigitsFromHex() {
        String log = "ValueError: user alice@example.com failed at 2026-12-14T01:02:03Z "
                + "https://api.example.com/v1?sig=1 192.168.1.10:8080 "
                + "/var/log/app.log C:\\Users\\dev\\file.txt "
                + "id 12345678 hash deadbeef01 obj@1a2b3c4d "
                + "github_pat_1234567890abcdef123456 ghp_1234567890abcdef123456 "
                + "glpat-1234567890abcdef123456 xoxb-1234567890abcdef "
                + "sk-1234567890abcdef123456 AKIAIOSFODNN7EXAMPLE "
                + "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.signature123456789 "
                + "password=supersecret postgresql://admin:pw123@db.local:5432/app "
                + "Authorization: Bearer raw-bearer-token-999";
        var sig = CiClusterSignature.extract(log);
        assertThat(sig).isNotNull();
        String export = sig.exportSignature();
        assertThat(export).contains("<EMAIL>", "<TS>", "<URL>", "<HOST>", "<PATH>");
        assertThat(export).doesNotContain(
                "alice@example.com", "sig=1", "192.168.1.10", "/var/log/app.log", "C:\\Users",
                "github_pat_", "ghp_", "glpat-", "xoxb-", "sk-123", "AKIAIOSF", "eyJhbG",
                "supersecret", "pw123", "raw-bearer-token", "Bearer ");

        var digitsVsHex = CiClusterSignature.extract("ValueError: order 123456789 commit deadbeef01");
        assertThat(digitsVsHex.exportSignature())
                .isEqualTo("error ValueError: order <NUM> commit <HEX>");

        var privateKey = CiClusterSignature.extract(
                "ValueError: bad key\n-----BEGIN RSA PRIVATE KEY-----\nMIIEowIBAAKCAQEA\n-----END RSA PRIVATE KEY-----");
        assertThat(privateKey.exportSignature()).doesNotContain("PRIVATE KEY", "MIIEow");

        for (String[] pair : new String[][] {
                {"github_pat_1234567890abcdef123456", "github_pat_"},
                {"ghp_1234567890abcdef123456", "ghp_"},
                {"glpat-1234567890abcdef123456", "glpat-"},
                {"xoxb-1234567890abcdef", "xoxb-"},
                {"sk-1234567890abcdef123456", "sk-123"},
                {"AKIAIOSFODNN7EXAMPLE", "AKIAIOSF"},
                {"eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.signature123456789", "eyJhbG"},
                {"password=supersecret", "supersecret"},
                {"postgresql://admin:pw123@db.local:5432/app", "pw123"},
                {"Authorization: Bearer raw-bearer-token-999", "raw-bearer-token"},
                {"alice@example.com", "alice@example.com"}
        }) {
            var item = CiClusterSignature.extract("ValueError: leak " + pair[0]);
            assertThat(item).isNotNull();
            assertThat(item.exportSignature()).doesNotContain(pair[1]);
        }
    }

    @Test
    void fallsBackToNormalizedLogTemplateAndReturnsNullForBlankOrSecretOnly() {
        var logSig = CiClusterSignature.extract("""
                2026-12-14 10:00:00 WARN retrying connection to 10.2.3.4:6379
                attempt 3 failed for /etc/app/config.yaml
                exiting with code 1
                fourth line ignored
                """);
        assertThat(logSig).isNotNull();
        assertThat(logSig.version()).isEqualTo(2);
        assertThat(logSig.safeLabel()).isEqualTo("CI failure");
        assertThat(CiClusterSignature.extract("Run npm ci\nnpm error code ERESOLVE\nnpm error While resolving: a@1")
                .safeLabel()).isEqualTo("npm ERESOLVE");
        assertThat(CiClusterSignature.extract("Run npm run build\nsrc/a.ts(4,1): error TS2322: Type 'x' is not y.")
                .safeLabel()).isEqualTo("TypeScript TS2322");
        assertThat(logSig.exportSignature())
                .startsWith("log ")
                .contains("<TS>", "<HOST>", "<PATH>", "<NUM>")
                .doesNotContain("fourth line");
        assertThat(logSig.exportSignature().length()).isLessThanOrEqualTo(1024);

        var codeSig = CiClusterSignature.extract("##[error]TS2322: types don't match");
        assertThat(codeSig).isNotNull();
        assertThat(codeSig.exportSignature()).isEqualTo("error TS2322: types don't match");

        assertThat(CiClusterSignature.extract(null)).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "   \n\t  ",
            "[redacted]",
            "[Failed job 3]\n[redacted]",
            "Authorization: Bearer super-secret-token-123456",
            "github_pat_1234567890abcdef1234567890",
            "-----BEGIN PRIVATE KEY-----\nabcdef123456\n-----END PRIVATE KEY-----",
            "password=hunter2"
    })
    void returnsNullForBlankOrUnusableSecretOnlySnippets(String input) {
        assertThat(CiClusterSignature.extract(input)).isNull();
    }

    @Test
    void preservesOrderCaseAndNeverSlicesMidLineAtExportCap() {
        String traceA = "ValueError: msg\n    at app.Foo.run(Foo.java:1)\n    at app.Bar.run(Bar.java:2)\n";
        assertThat(CiClusterSignature.extract(traceA.replace("Foo", "foo")).hash())
                .isNotEqualTo(CiClusterSignature.extract(traceA).hash());
        String traceB = "ValueError: msg\n    at app.Bar.run(Bar.java:2)\n    at app.Foo.run(Foo.java:1)\n";
        assertThat(CiClusterSignature.extract(traceB).hash())
                .isNotEqualTo(CiClusterSignature.extract(traceA).hash());

        String longFrame = "pkg." + "A".repeat(180) + ".run";
        var sb = new StringBuilder("ValueError\n");
        for (int i = 0; i < 10; i++) {
            sb.append("    at ").append(longFrame.replace("A".repeat(180), "A".repeat(179) + i)).append("(A.java:1)\n");
        }
        var sig = CiClusterSignature.extract(sb.toString());
        assertThat(sig).isNotNull();
        assertThat(sig.exportSignature().length()).isLessThanOrEqualTo(1024);
        for (String line : sig.exportSignature().lines().skip(1).toList()) {
            assertThat(line).endsWith(".run");
        }
    }

    @Test
    void redactsUriCredentialsLinearlyIncludingComplexPasswordsAndIpv6() {
        assertThat(CiClusterSignature.redactUriCredentials("postgresql://app:a@secret,part@10.0.0.1:5432/prod"))
                .isEqualTo("postgresql://app:[REDACTED]@10.0.0.1:5432/prod");
        assertThat(CiClusterSignature.redactUriCredentials("\"postgresql://admin:s3cr3t@db.local:5432\""))
                .isEqualTo("\"postgresql://admin:[REDACTED]@db.local:5432\"");
        assertThat(CiClusterSignature.redactUriCredentials("redis://default:pw@redis:6379,"))
                .isEqualTo("redis://default:[REDACTED]@redis:6379,");
        assertThat(CiClusterSignature.redactUriCredentials("(mongodb://u:pw@mongo:27017)"))
                .isEqualTo("(mongodb://u:[REDACTED]@mongo:27017)");
        assertThat(CiClusterSignature.redactUriCredentials("https://u:pw@host:8443: refused"))
                .isEqualTo("https://u:[REDACTED]@host:8443: refused");
        assertThat(CiClusterSignature.redactUriCredentials("postgresql://u:pw@[::1]:5432/db"))
                .isEqualTo("postgresql://u:[REDACTED]@[::1]:5432/db");
        assertThat(CiClusterSignature.redactUriCredentials("postgresql://u:pw@[::1]: refused"))
                .isEqualTo("postgresql://u:[REDACTED]@[::1]: refused");
        assertThat(CiClusterSignature.redactUriCredentials("redis://u1:p1@h1:6379,redis://u2:p2@h2:6379"))
                .isEqualTo("redis://u1:[REDACTED]@h1:6379,redis://u2:[REDACTED]@h2:6379");
        assertThat(CiClusterSignature.redactUriCredentials("https://host:8443/path/@scope/pkg"))
                .isEqualTo("https://host:8443/path/@scope/pkg");

        var extracted = CiClusterSignature.extract("ValueError: leak postgresql://app:a@secret,part@10.0.0.1:5432/prod");
        assertThat(extracted).isNotNull();
        assertThat(extracted.exportSignature()).doesNotContain("secret", "part@");

        String adversarial = "http://a:".repeat(1820);
        long startNanos = System.nanoTime();
        assertThat(CiClusterSignature.redactUriCredentials(adversarial)).isEqualTo(adversarial);
        assertThat(System.nanoTime() - startNanos).isLessThan(java.time.Duration.ofMillis(250).toNanos());

        // Dangling '@' suffixes after a valid host must not mask earlier credentials (nextAt-bounded backward scan).
        for (String suffix : List.of(",x@", ",x@)", ",x@:", ",x@.", ",x@,", ",x@[::1")) {
            String raw = "postgresql://app:a@secret,part@10.0.0.1:5432" + suffix;
            assertThat(CiClusterSignature.redactUriCredentials(raw))
                    .as("suffix %s", suffix)
                    .isEqualTo("postgresql://app:[REDACTED]@10.0.0.1:5432" + suffix);
            var sig = CiClusterSignature.extract("ValueError: leak " + raw);
            assertThat(sig).isNotNull();
            assertThat(sig.exportSignature()).doesNotContain("secret", "part@");
        }
        assertThat(CiClusterSignature.redactUriCredentials("redis://u1:p1@h1:6379."))
                .isEqualTo("redis://u1:[REDACTED]@h1:6379.");
        String dualDangling = "redis://u1:p1@h1:6379,x@,redis://u2:p2@h2:6379";
        assertThat(CiClusterSignature.redactUriCredentials(dualDangling))
                .isEqualTo("redis://u1:[REDACTED]@h1:6379,x@,redis://u2:[REDACTED]@h2:6379");
        var dualSig = CiClusterSignature.extract("2026-12-14 WARN failed " + dualDangling);
        assertThat(dualSig).isNotNull();
        assertThat(dualSig.exportSignature()).doesNotContain("p1", "p2");

        assertThat(CiClusterSignature.redactUriCredentials("redis://h1:6379,redis://u2:p2@h2:6379"))
                .isEqualTo("redis://h1:6379,redis://u2:[REDACTED]@h2:6379");
        assertThat(CiClusterSignature.redactUriCredentials("redis://h1:6379,x@,redis://u2:p2@h2:6379"))
                .isEqualTo("redis://h1:6379,x@,redis://u2:[REDACTED]@h2:6379");
        assertThat(CiClusterSignature.redactUriCredentials("redis://u1:p1@.,redis://u2:p2@h2:6379"))
                .isEqualTo("redis://u1:p1@.,redis://u2:[REDACTED]@h2:6379");

        String adversarialBrackets = "http://u:" + "@[".repeat(8_000);
        long bracketStart = System.nanoTime();
        assertThat(CiClusterSignature.redactUriCredentials(adversarialBrackets)).isEqualTo(adversarialBrackets);
        assertThat(System.nanoTime() - bracketStart).isLessThan(java.time.Duration.ofMillis(500).toNanos());
    }
}
