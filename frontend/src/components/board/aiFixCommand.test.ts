// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { SuggestedFix } from '../../types/ai';
import { buildMcpCommand, copyText, formatRemediationMarkdown } from './aiFixCommand';

function makeFix(overrides: Partial<SuggestedFix> = {}): SuggestedFix {
  return {
    workspaceId: 'ws-1',
    taskId: 'task-1',
    pipelineId: '12345',
    providerRunId: '987',
    runAttempt: 2,
    summary: 'Thiếu import nên build thất bại.',
    steps: ['Thêm import còn thiếu', 'Chạy lại gradlew test'],
    diff: null,
    confidence: 'MEDIUM',
    caveats: ['Chưa xác nhận với môi trường CI thật.'],
    ...overrides,
  };
}

function stubClipboard(writeText: (text: string) => Promise<void>) {
  Object.defineProperty(navigator, 'clipboard', {
    configurable: true,
    value: { writeText: vi.fn(writeText) },
  });
}

describe('buildMcpCommand', () => {
  it('emits a two-argument lookupTaskFailure call with no nullable ids', () => {
    expect(buildMcpCommand('2f1c9d8e-0000-4000-8000-000000000001', '2f1c9d8e-0000-4000-8000-000000000002')).toBe(
      'lookupTaskFailure(workspaceId="2f1c9d8e-0000-4000-8000-000000000001", taskId="2f1c9d8e-0000-4000-8000-000000000002")',
    );
  });
});

describe('copyText', () => {
  afterEach(() => {
    Reflect.deleteProperty(navigator, 'clipboard');
    Reflect.deleteProperty(document, 'execCommand');
  });

  it('reports copied when the clipboard API accepts the text', async () => {
    stubClipboard(async () => undefined);

    await expect(copyText('lookupTaskFailure(workspaceId="ws-1", taskId="task-1")')).resolves.toEqual({ status: 'copied' });
    expect(navigator.clipboard.writeText).toHaveBeenCalledWith('lookupTaskFailure(workspaceId="ws-1", taskId="task-1")');
  });

  it('falls back to the manual field when the clipboard refuses, without throwing', async () => {
    stubClipboard(async () => {
      throw new DOMException('denied', 'NotAllowedError');
    });
    Object.defineProperty(document, 'execCommand', { configurable: true, value: vi.fn(() => false) });

    const text = 'lookupTaskFailure(workspaceId="ws-1", taskId="task-1")';
    await expect(copyText(text)).resolves.toEqual({ status: 'manual', text });
    expect(document.execCommand).toHaveBeenCalledWith('copy');
    // The hidden textarea used for the fallback never stays in the document.
    expect(document.querySelectorAll('textarea')).toHaveLength(0);
  });

  it('reports copied when the deprecated execCommand fallback succeeds', async () => {
    stubClipboard(async () => {
      throw new DOMException('denied', 'NotAllowedError');
    });
    Object.defineProperty(document, 'execCommand', { configurable: true, value: vi.fn(() => true) });

    await expect(copyText('# an toàn')).resolves.toEqual({ status: 'copied' });
  });
});

describe('formatRemediationMarkdown', () => {
  it('writes summary, numbered steps, caveats and a fenced diff as plain text', () => {
    const markdown = formatRemediationMarkdown(makeFix({ diff: '--- a/A.java\n+++ b/A.java\n@@ -1 +1 @@\n-old\n+new\n' }));

    expect(markdown).toContain('Thiếu import nên build thất bại.');
    expect(markdown).toContain('1. Thêm import còn thiếu');
    expect(markdown).toContain('2. Chạy lại gradlew test');
    expect(markdown).toContain('Chưa xác nhận với môi trường CI thật.');
    expect(markdown).toContain('```diff\n--- a/A.java\n+++ b/A.java\n@@ -1 +1 @@\n-old\n+new\n```');
  });

  it('omits the diff fence entirely when the fix has no diff', () => {
    const markdown = formatRemediationMarkdown(makeFix({ diff: null }));

    expect(markdown).not.toContain('```');
  });

  it('uses a fence longer than any backtick run inside the diff', () => {
    const diff = '```js\nconsole.log("hi")\n```';
    const markdown = formatRemediationMarkdown(makeFix({ diff }));

    expect(markdown).toContain('````diff\n```js\nconsole.log("hi")\n```\n````');
  });

  it('keeps hostile model output inert as literal plain text', () => {
    const hostile = '<script>alert(1)</script><img src=x onerror="steal()">';
    const markdown = formatRemediationMarkdown(makeFix({
      summary: hostile,
      steps: [`<b>bước</b> ${hostile}`],
      caveats: [`<iframe src="https://evil.test"></iframe>`],
      diff: `+${hostile}`,
    }));

    // Literal characters survive; nothing is escaped into an entity or stripped into rendered markup.
    expect(markdown).toContain(hostile);
    expect(markdown).toContain(`<iframe src="https://evil.test"></iframe>`);
    expect(markdown).not.toContain('&lt;script&gt;');
  });
});
