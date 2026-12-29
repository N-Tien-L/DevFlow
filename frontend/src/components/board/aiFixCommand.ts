import type { SuggestedFix } from '../../types/ai';
import { translate } from '../../i18n/translate';
import type { Translate } from '../../utils/translate';

/**
 * One-line MCP handoff for the current task (T-060 D6). Both ids are required: agents resolve task ids with
 * `getMyTasks`, so there is no nullable `providerRunId`/`pipelineId` branch to explain.
 */
export function buildMcpCommand(workspaceId: string, taskId: string): string {
  return `lookupTaskFailure(workspaceId="${workspaceId}", taskId="${taskId}")`;
}

/** The longest run of backticks inside `text`, so a fence can always be longer than its content. */
function longestBacktickRun(text: string): number {
  let longest = 0;
  for (const match of text.matchAll(/`+/g)) longest = Math.max(longest, match[0].length);
  return longest;
}

/**
 * Plain-text Markdown for the remediation (T-060 D7). The result is untrusted model output: it is meant for a
 * clipboard and a human reader, never for an HTML renderer.
 */
export function formatRemediationMarkdown(fix: SuggestedFix, t: Translate = translate): string {
  const sections: string[] = [t('aiFixCommand.suggestedCiFix'), '', fix.summary, '', t('aiFixCommand.steps'), ''];
  fix.steps.forEach((step, index) => sections.push(`${index + 1}. ${step}`));

  if (fix.diff !== null && fix.diff.trim().length > 0) {
    // A trailing newline would open a blank line before the closing fence; nothing else is altered.
    const diff = fix.diff.replace(/\n$/, '');
    const fence = '`'.repeat(Math.max(3, longestBacktickRun(diff) + 1));
    sections.push('', t('aiFixCommand.suggestedPatch'), '', `${fence}diff`, diff, fence);
  }

  if (fix.caveats.length > 0) {
    sections.push('', t('aiFixCommand.caveats'), '');
    fix.caveats.forEach((caveat) => sections.push(`- ${caveat}`));
  }

  return sections.join('\n');
}

export type CopyResult = { status: 'copied' } | { status: 'manual'; text: string };

/**
 * Copies text, degrading to a manual field instead of throwing (T-060 D6). Browsers refuse the async clipboard on
 * insecure origins and after a permission denial, so a hidden textarea plus `execCommand('copy')` is tried first and
 * any refusal is reported as `{ status: 'manual', text }` for the caller to show selectable.
 */
export async function copyText(text: string): Promise<CopyResult> {
  try {
    if (navigator.clipboard?.writeText) {
      await navigator.clipboard.writeText(text);
      return { status: 'copied' };
    }
  } catch {
    // Fall through to the legacy path; a refusal is not an error the modal should surface.
  }

  if (copyWithTextarea(text)) return { status: 'copied' };
  return { status: 'manual', text };
}

function copyWithTextarea(text: string): boolean {
  if (typeof document === 'undefined' || typeof document.execCommand !== 'function') return false;
  const textarea = document.createElement('textarea');
  textarea.value = text;
  textarea.setAttribute('readonly', '');
  textarea.setAttribute('aria-hidden', 'true');
  textarea.style.position = 'fixed';
  textarea.style.top = '0';
  textarea.style.left = '-9999px';
  document.body.appendChild(textarea);
  try {
    textarea.select();
    return document.execCommand('copy');
  } catch {
    return false;
  } finally {
    textarea.remove();
  }
}
