/** Shows `code` in plain AI text as code. Nothing else is interpreted, so the text cannot add links or HTML. */
export function InlineCode({ text }: { text: string }) {
  return text.split(/`([^`\n]+)`/).map((part, index) => (index % 2
    ? <code key={index} className="rounded bg-[var(--df-surface-subtle)] px-1 py-0.5 font-mono text-[0.9em]">{part}</code>
    : part));
}
