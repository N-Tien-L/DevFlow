package io.devflow.support;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.stream.Collectors;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordedFrame;
import jdk.jfr.consumer.RecordedStackTrace;
import jdk.jfr.consumer.RecordingFile;
import org.junit.jupiter.api.extension.AfterAllCallback;
import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Fails a test class when a virtual thread was pinned to its carrier for 20 ms or more while running DevFlow code
 * (T-050, design D7). Registered for every {@code app} test class through JUnit's extension auto-detection
 * ({@code junit-platform.properties} and {@code META-INF/services}).
 *
 * <p>A {@code jdk.jfr.Recording} runs for the whole class; at the end it is dumped and read back, because a
 * {@code RecordingStream} closed before its one-second flush drops events. Events whose stack holds an
 * {@code io.devflow} frame fail the class; library-only events are only reported. The test JVM raises the JFR
 * stack depth (see {@code app/build.gradle.kts}) so DevFlow frames below deep framework stacks are still seen.
 */
public final class VirtualThreadPinningExtension implements BeforeAllCallback, AfterAllCallback {

    static final String EVENT = "jdk.VirtualThreadPinned";
    static final Duration THRESHOLD = Duration.ofMillis(20);

    private static final Logger log = LoggerFactory.getLogger(VirtualThreadPinningExtension.class);
    private static final ExtensionContext.Namespace NAMESPACE =
            ExtensionContext.Namespace.create(VirtualThreadPinningExtension.class);
    private static final int REPORTED_FRAMES = 12;

    @Override
    public void beforeAll(ExtensionContext context) {
        Recording recording = new Recording();
        recording.setName("devflow-pinning-" + context.getDisplayName());
        recording.enable(EVENT).withThreshold(THRESHOLD).withStackTrace();
        recording.start();
        // Closed by JUnit if afterAll never runs; afterAll removes and closes it itself.
        context.getStore(NAMESPACE).put(ActiveRecording.class, new ActiveRecording(recording));
    }

    @Override
    public void afterAll(ExtensionContext context) throws Exception {
        ActiveRecording active = context.getStore(NAMESPACE).remove(ActiveRecording.class, ActiveRecording.class);
        if (active == null) {
            return;
        }
        Recording recording = active.recording();
        List<RecordedEvent> events;
        Path dump = Files.createTempFile("devflow-pinning", ".jfr");
        try {
            recording.stop();
            recording.dump(dump);
            events = RecordingFile.readAllEvents(dump).stream()
                    .filter(event -> EVENT.equals(event.getEventType().getName()))
                    .toList();
        } finally {
            recording.close();
            Files.deleteIfExists(dump);
        }

        List<RecordedEvent> devflow = events.stream().filter(VirtualThreadPinningExtension::hasDevflowFrame).toList();
        events.stream().filter(event -> !hasDevflowFrame(event)).forEach(event ->
                log.warn("Virtual thread pinned in library code only ({} ms):{}", event.getDuration().toMillis(),
                        describe(event)));
        if (!devflow.isEmpty()) {
            throw new AssertionError(devflow.size() + " virtual-thread pinning event(s) with io.devflow frames in "
                    + context.getDisplayName() + ":" + devflow.stream()
                    .map(event -> "\n--- pinned " + event.getDuration().toMillis() + " ms" + describe(event))
                    .collect(Collectors.joining()));
        }
    }

    private record ActiveRecording(Recording recording) implements ExtensionContext.Store.CloseableResource {
        @Override
        public void close() {
            recording.close();
        }
    }

    static boolean hasDevflowFrame(RecordedEvent event) {
        RecordedStackTrace stack = event.getStackTrace();
        return stack != null && stack.getFrames().stream()
                .anyMatch(frame -> frame.getMethod().getType().getName().startsWith("io.devflow."));
    }

    private static String describe(RecordedEvent event) {
        RecordedStackTrace stack = event.getStackTrace();
        if (stack == null) {
            return " (no stack trace)";
        }
        return stack.getFrames().stream().limit(REPORTED_FRAMES)
                .map(VirtualThreadPinningExtension::frame)
                .collect(Collectors.joining("\n    at ", "\n    at ", stack.isTruncated() ? "\n    ..." : ""));
    }

    private static String frame(RecordedFrame frame) {
        return frame.getMethod().getType().getName() + "." + frame.getMethod().getName() + ":" + frame.getLineNumber();
    }
}
