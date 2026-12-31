package io.devflow.ai.internal;

import java.nio.file.Files;
import java.nio.file.Path;

/** Runs the real production classifier over one message per line. */
public class RegexBaseline {
    public static void main(String[] args) throws Exception {
        var lines = Files.readAllLines(Path.of(args[0]));
        var out = new StringBuilder();
        for (String line : lines) out.append(ChatIntentClassifier.classify(line)).append('\n');
        long start = System.nanoTime();
        int rounds = 200;
        for (int i = 0; i < rounds; i++) for (String line : lines) ChatIntentClassifier.classify(line);
        System.err.printf("%.2f us per message%n", (System.nanoTime() - start) / 1000.0 / rounds / lines.size());
        Files.writeString(Path.of(args[1]), out);
    }
}
