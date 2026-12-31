import re
import unicodedata
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
REPO = ROOT.parent.parent
LABELS = ["GREETING", "PROJECT_QA", "TASK_BREAKDOWN", "OUT_OF_SCOPE"]


def fold(text: str) -> str:
    """Same folding as ChatIntentClassifier.normalize: NFC, lower case, no accents, single spaces."""
    text = unicodedata.normalize("NFD", unicodedata.normalize("NFC", text).lower())
    text = "".join(c for c in text if not unicodedata.category(c).startswith("M")).replace("đ", "d")
    return re.sub(r"\s+", " ", text).strip()


def load_challenge(name="challenge"):
    rows, label = [], None
    for line in (ROOT / f"data/{name}.txt").read_text().splitlines():
        if line.startswith("["):
            label = line.strip("[]")
        elif line.strip() and not line.startswith("#"):
            rows.append((line.strip(), label))
    return rows


def load_repo_tests():
    """Labelled messages of ChatIntentClassifierTest. The regex router was tuned on these."""
    src = (REPO / "backend/ai-impl/src/test/java/io/devflow/ai/internal/ChatIntentClassifierTest.java").read_text()
    string = r'"((?:[^"\\]|\\.)*)"'
    rows = {}
    for block, name in re.findall(r"@ValueSource\(strings = \{(.*?)\}\)\s*void (\w+)", src, re.S):
        label = {"standaloneGreetingsClassifyAsGreeting": "GREETING",
                 "informationalQueriesAndGreetingPrefixedQuestionsClassifyAsProjectQa": "PROJECT_QA",
                 "explicitDecompositionImperativesClassifyAsTaskBreakdown": "TASK_BREAKDOWN",
                 "aQuestionAboutExistingWorkIsNoBreakdown": "PROJECT_QA",
                 "aFavourAskedOfTheAssistantIsABreakdown": "TASK_BREAKDOWN"}.get(name)
        if label:
            for text in re.findall(string, block):
                if re.search(r"\w", text):
                    rows[text] = label
    hard = {}
    body = src[src.index("void readsMostOfTheHardMessages"):src.index("int right = 0;")]
    for label, block in re.findall(r"ChatIntent\.(\w+), List\.of\((.*?)\)(?=,\s*ChatIntent|\);)", body, re.S):
        for text in re.findall(string, block):
            hard[text] = label
    return list(rows.items()), list(hard.items())
