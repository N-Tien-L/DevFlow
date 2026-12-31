// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import type { DraftPrPreview as DraftPrPreviewData } from '../../types/draftPr';
import { DraftPrPreview } from './DraftPrPreview';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const expiresAt = new Date(Date.now() + 15 * 60_000).toISOString();

function preview(overrides: Partial<DraftPrPreviewData> = {}): DraftPrPreviewData {
  return {
    id: '11111111-1111-4111-8111-111111111111',
    digest: 'a'.repeat(64),
    diff: '--- a/src/example.ts\n+++ b/src/example.ts\n@@ -1,1 +1,1 @@\n-<b>old</b>\n+<img src=x onerror="alert(1)">\n',
    files: ['src/example.ts'],
    branch: 'draft/fix-example',
    baseSha: 'b'.repeat(40),
    expiresAt,
    ...overrides,
  };
}

describe('DraftPrPreview', () => {
  let root: Root | null = null;
  let container: HTMLDivElement | null = null;

  beforeEach(() => {
    container = document.createElement('div');
    document.body.appendChild(container);
    root = createRoot(container);
  });

  afterEach(() => {
    if (root) {
      act(() => root?.unmount());
      root = null;
    }
    container?.remove();
    container = null;
  });

  it('renders the exact diff literally, with target, branch and expiry', async () => {
    const data = preview();
    await act(async () => {
      root?.render(<DraftPrPreview preview={data} repositoryName="acme/app" />);
    });

    expect(container!.textContent).toContain('acme/app');
    expect(container!.textContent).toContain('Nhánh đích');
    expect(container!.textContent).not.toContain('Nhánh mới');
    expect(container!.textContent).toContain('draft/fix-example');
    expect(container!.textContent).toContain('b'.repeat(40));

    const expiry = container!.querySelector('time');
    expect(expiry).not.toBeNull();
    expect(expiry!.getAttribute('datetime')).toBe(expiresAt);

    const code = container!.querySelector('pre code');
    expect(code?.textContent).toBe(data.diff);
    expect(code?.textContent).toContain('<img src=x onerror="alert(1)">');
    expect(container!.querySelectorAll('img, script, iframe')).toHaveLength(0);
    expect(container!.textContent).toContain('src/example.ts');
  });

  it('does not render private diff text after the preview deadline', async () => {
    const data = preview({
      diff: 'PRIVATE_EXPIRED_DIFF',
      expiresAt: '2020-01-01T00:00:00.000Z',
    });
    await act(async () => {
      root?.render(<DraftPrPreview preview={data} repositoryName="acme/app" />);
    });

    expect(container!.querySelector('pre')).toBeNull();
    expect(container!.textContent).not.toContain('PRIVATE_EXPIRED_DIFF');
  });
});
