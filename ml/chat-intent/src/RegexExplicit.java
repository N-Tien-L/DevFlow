package io.devflow.ai.internal;

import java.nio.file.Files;
import java.nio.file.Path;

/** Prints the regex route, or DEFAULT when no rule matched. Needs the instrumented copy of the classifier. */
public class RegexExplicit {
    public static void main(String[] args) throws Exception {
        var out = new StringBuilder();
        for (String line : Files.readAllLines(Path.of(args[0]))) {
            ChatIntentClassifier.explicit = false;
            var intent = ChatIntentClassifier.classify(line);
            boolean fallback = intent == ChatIntentClassifier.ChatIntent.PROJECT_QA && !ChatIntentClassifier.explicit;
            out.append(fallback ? "DEFAULT" : intent).append('\n');
        }
        Files.writeString(Path.of(args[1]), out);
    }
}
