import { CodeBlockLine } from "@/components/ui/code-block";
import { useHighlightedCode } from "@/hooks/use-highlighted-code";

export function AiCodeHighlight({ value }: { value: string }) {
  const lines = useHighlightedCode(value, "ts");
  return lines.map((line, index) => <CodeBlockLine key={index}>{line}</CodeBlockLine>);
}
