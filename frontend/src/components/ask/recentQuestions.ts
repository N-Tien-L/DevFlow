/** The last questions per person and workspace, never answers. Storage may be blocked or full; then nothing is kept. */
const LIMIT = 3;
const keyOf = (owner: string) => `devflow.ask.recent.${owner}`;

export function readRecentQuestions(owner: string): string[] {
  try {
    const stored: unknown = JSON.parse(window.localStorage.getItem(keyOf(owner)) ?? '[]');
    return Array.isArray(stored) ? stored.filter((item): item is string => typeof item === 'string').slice(0, LIMIT) : [];
  } catch {
    return [];
  }
}

export function rememberQuestion(owner: string, question: string): void {
  const next = [question, ...readRecentQuestions(owner).filter((item) => item !== question)].slice(0, LIMIT);
  try {
    window.localStorage.setItem(keyOf(owner), JSON.stringify(next));
  } catch {
    // The list is a shortcut only.
  }
}
