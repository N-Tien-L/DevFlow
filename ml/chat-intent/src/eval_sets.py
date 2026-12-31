from common import ROOT, load_challenge, load_repo_tests
repo, hard = load_repo_tests()
SETS = {"challenge": load_challenge(), "hard36": hard, "repo_tests": repo}
if load_challenge("human_test"):
    SETS["human"] = load_challenge("human_test")
if __name__ == "__main__":
    for name, rows in SETS.items():
        (ROOT / f"results/{name}.in").write_text("\n".join(t for t, _ in rows) + "\n")
