"""Writes a copy of the production classifier that also says whether a rule matched. Rules are unchanged."""
import sys
from pathlib import Path

from common import REPO

s = (REPO / "backend/ai-impl/src/main/java/io/devflow/ai/internal/ChatIntentClassifier.java").read_text()
for old, new in (
        ("        if (QA_INTERROGATIVE_PREFIX.matcher(candidate).find()) {\n            return",
         "        if (QA_INTERROGATIVE_PREFIX.matcher(candidate).find()) {\n            explicit = true;\n            return"),
        ("            return ChatIntent.TASK_BREAKDOWN;\n        }\n        return",
         "            return ChatIntent.TASK_BREAKDOWN;\n        }\n        explicit = VI_QUESTION.matcher(candidate).find();\n        return"),
        ("    private ChatIntentClassifier() {", "    static boolean explicit;\n\n    private ChatIntentClassifier() {")):
    assert s.count(old) == 1, old
    s = s.replace(old, new)
Path(sys.argv[1]).write_text(s)
