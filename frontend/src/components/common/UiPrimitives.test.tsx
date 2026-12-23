/// <reference types="node" />
// @vitest-environment jsdom
import { act, type ReactNode } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { readFileSync } from 'node:fs';
import { I18nProvider } from '../../i18n/I18nProvider';
import {
  Avatar,
  Badge,
  BlockedBadge,
  initialsFrom,
  PriorityBadge,
  RoleBadge,
  StatusCategoryBadge,
  type BadgeTone,
} from './UiPrimitives';

// Vitest stubs stylesheets, so read the source before mounting the token rules in jsdom.
const indexCss = readFileSync(import.meta.dirname + '/../../index.css', 'utf8');

const EXPECTED_LIGHT_TOKENS = {
  '--success': '#116452',
  '--warning': '#884400',
  '--destructive': '#b42318',
  '--chart-1': '#dc5521',
  '--chart-2': '#0f766e',
  '--chart-3': '#b45309',
  '--chart-4': '#6d28d9',
  '--chart-5': '#047857',
} as const;

const EXPECTED_DARK_TOKENS = {
  '--success': '#7bdfb7',
  '--warning': '#ffc46f',
  '--destructive': '#ff968c',
  '--chart-1': '#ff9d70',
  '--chart-2': '#5eead4',
  '--chart-3': '#fbbf24',
  '--chart-4': '#c4b5fd',
  '--chart-5': '#6ee7b7',
} as const;

const PRESERVED_DF_TOKENS = [
  '--df-canvas',
  '--df-surface',
  '--df-surface-subtle',
  '--df-border',
  '--df-ink',
  '--df-ink-secondary',
  '--df-ink-muted',
  '--df-brand',
  '--df-brand-hover',
  '--df-tint',
] as const;

// Tailwind v4 default 50-level subtle surfaces used by Badge in light mode.
const LIGHT_BADGE_SURFACES = {
  success: '#ecfdf5',
  warning: '#fffbeb',
  danger: '#fff1f2',
} as const;

const EXPECTED_DARK_AVATAR_FILLS = {
  '.dark .df-avatar-sky': '#0369a1',
  '.dark .df-avatar-emerald': '#047857',
} as const;

type ActGlobal = typeof globalThis & { IS_REACT_ACT_ENVIRONMENT?: boolean };

function extractRuleBlock(css: string, selector: string): string {
  const escaped = selector.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
  const match = css.match(new RegExp(`(?:^|\\r?\\n)${escaped}\\s*\\{([^}]*)\\}`));
  if (!match) {
    throw new Error(`Missing CSS block for selector "${selector}"`);
  }
  return match[1];
}

function parseCustomProperties(block: string): Record<string, string> {
  const properties: Record<string, string> = {};
  for (const match of block.matchAll(/(--[a-z0-9-]+)\s*:\s*([^;]+);/gi)) {
    properties[match[1]] = match[2].trim();
  }
  return properties;
}

function normalizeHex(value: string): string {
  const hex = value.trim().toLowerCase();
  if (/^#[0-9a-f]{3}$/.test(hex)) {
    return `#${hex[1]}${hex[1]}${hex[2]}${hex[2]}${hex[3]}${hex[3]}`;
  }
  return hex;
}

function hexToRgb(value: string): [number, number, number] {
  const hex = normalizeHex(value);
  if (!/^#[0-9a-f]{6}$/.test(hex)) {
    throw new Error(`Expected hex color, got "${value}"`);
  }
  return [
    Number.parseInt(hex.slice(1, 3), 16),
    Number.parseInt(hex.slice(3, 5), 16),
    Number.parseInt(hex.slice(5, 7), 16),
  ];
}

function channelToLinear(channel: number): number {
  const srgb = channel / 255;
  return srgb <= 0.04045 ? srgb / 12.92 : ((srgb + 0.055) / 1.055) ** 2.4;
}

function relativeLuminance(hex: string): number {
  const [r, g, b] = hexToRgb(hex);
  return 0.2126 * channelToLinear(r) + 0.7152 * channelToLinear(g) + 0.0722 * channelToLinear(b);
}

function contrastRatio(foreground: string, background: string): number {
  const a = relativeLuminance(foreground);
  const b = relativeLuminance(background);
  return (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
}

let container: HTMLDivElement;
let root: Root;
let styleEl: HTMLStyleElement | null = null;
let previousActEnvironment: boolean | undefined;

function render(node: ReactNode): HTMLElement {
  act(() => {
    root.render(node);
  });
  return container;
}

function mountThemeStyles() {
  const rootBlock = extractRuleBlock(indexCss, ':root');
  const darkBlock = extractRuleBlock(indexCss, ':root.dark');
  const el = document.createElement('style');
  el.textContent = `:root { ${rootBlock} }\n:root.dark { ${darkBlock} }`;
  document.head.appendChild(el);
  styleEl = el;
}

beforeEach(() => {
  previousActEnvironment = (globalThis as ActGlobal).IS_REACT_ACT_ENVIRONMENT;
  (globalThis as ActGlobal).IS_REACT_ACT_ENVIRONMENT = true;
  container = document.createElement('div');
  document.body.appendChild(container);
  root = createRoot(container);
});

afterEach(() => {
  act(() => {
    root.unmount();
  });
  container.remove();
  styleEl?.remove();
  styleEl = null;
  document.documentElement.classList.remove('dark');
  (globalThis as ActGlobal).IS_REACT_ACT_ENVIRONMENT = previousActEnvironment;
});

describe('theme tokens and typography', () => {
  it('switches semantic and chart tokens between light and dark without reload', () => {
    mountThemeStyles();
    for (const dark of [false, true, false]) {
      document.documentElement.classList.toggle('dark', dark);
      const styles = getComputedStyle(document.documentElement);
      for (const [token, expected] of Object.entries(dark ? EXPECTED_DARK_TOKENS : EXPECTED_LIGHT_TOKENS)) {
        expect(normalizeHex(styles.getPropertyValue(token)), token).toBe(expected);
      }
    }
  });

  it('preserves existing --df-* tokens in light and dark themes', () => {
    const lightProps = parseCustomProperties(extractRuleBlock(indexCss, ':root'));
    const darkProps = parseCustomProperties(extractRuleBlock(indexCss, ':root.dark'));

    for (const token of PRESERVED_DF_TOKENS) {
      expect(lightProps[token]).toBeTruthy();
      expect(darkProps[token]).toBeTruthy();
    }
  });

  it('meets 4.5:1 contrast for semantic foregrounds against theme surfaces and badge tints', () => {
    const lightProps = parseCustomProperties(extractRuleBlock(indexCss, ':root'));
    const darkProps = parseCustomProperties(extractRuleBlock(indexCss, ':root.dark'));
    const darkStatusPalette = parseCustomProperties(extractRuleBlock(indexCss, '.dark'));

    const tones = [
      ['--success', LIGHT_BADGE_SURFACES.success, '--color-emerald-50'],
      ['--warning', LIGHT_BADGE_SURFACES.warning, '--color-amber-50'],
      ['--destructive', LIGHT_BADGE_SURFACES.danger, '--color-rose-50'],
    ];
    for (const [token, lightTint, darkTint] of tones) {
      for (const [theme, background] of [[lightProps, lightTint], [darkProps, darkStatusPalette[darkTint]]] as const) {
        for (const surface of [theme['--df-surface'], theme['--df-surface-subtle'], background]) {
          expect(contrastRatio(theme[token], surface), token + ' on ' + surface).toBeGreaterThanOrEqual(4.5);
        }
      }
    }
  });

  it('keeps white initials legible on dark-theme blue and green avatar fills', () => {
    for (const [selector, expectedBg] of Object.entries(EXPECTED_DARK_AVATAR_FILLS)) {
      const block = extractRuleBlock(indexCss, selector);
      const actualBg = block.match(/background-color\s*:\s*([^;]+);/i)?.[1]?.trim();
      expect(actualBg, selector).toBeTruthy();
      expect(normalizeHex(actualBg ?? '')).toBe(expectedBg);
      expect(contrastRatio('#ffffff', expectedBg), `white on ${expectedBg}`).toBeGreaterThanOrEqual(4.5);
    }
  });

  it('serves local Manrope subsets including Vietnamese with font-display swap and system fallbacks', () => {
    const fontFaces = [...indexCss.matchAll(/@font-face\s*\{([^}]*)\}/gi)].map((match) => match[1]);
    expect(fontFaces).toHaveLength(3);

    for (const block of fontFaces) {
      expect(block).toMatch(/font-family:\s*manrope\s*;/i);
      expect(block).toMatch(/font-display:\s*swap\s*;/i);
      expect(block).not.toMatch(/fonts\.(googleapis|gstatic)\.com/i);
    }

    expect(fontFaces.some((block) => block.includes('/fonts/manrope-latin-wght-normal.woff2'))).toBe(true);
    expect(fontFaces.some((block) => block.includes('/fonts/manrope-latin-ext-wght-normal.woff2'))).toBe(true);
    const vietnameseFace = fontFaces.find((block) =>
      block.includes('/fonts/manrope-vietnamese-wght-normal.woff2'),
    );
    expect(vietnameseFace).toBeDefined();
    expect(vietnameseFace).toContain('U+1EA0-1EF9');
    expect(vietnameseFace).toContain('U+0110-0111');

    const themeProps = parseCustomProperties(extractRuleBlock(indexCss, '@theme'));
    expect(themeProps['--font-sans']).toBe('Manrope, system-ui, sans-serif');
    expect(themeProps['--font-display']).toBe('var(--font-sans)');
  });
});

describe('Badge primitives', () => {
  it('maps success, warning and danger tones to semantic foreground tokens while keeping neutral tones', () => {
    const colors: Record<BadgeTone, string> = {
      neutral: 'text-slate-700', brand: 'text-indigo-700', info: 'text-sky-700', violet: 'text-violet-700',
      success: 'text-[var(--success)]', warning: 'text-[var(--warning)]', danger: 'text-[var(--destructive)]',
    };
    for (const tone of Object.keys(colors) as BadgeTone[]) {
      const badge = render(<Badge tone={tone} className="custom-badge">{tone}</Badge>).querySelector('span');
      expect(badge?.textContent).toBe(tone);
      expect(badge?.classList.contains('custom-badge')).toBe(true);
      expect(badge?.classList.contains(colors[tone]), tone).toBe(true);
    }
  });

  it('communicates failure with text labels in both Vietnamese and English', () => {
    const hostVi = render(<Badge tone="danger">Lỗi đồng bộ</Badge>);
    const badgeVi = hostVi.querySelector('span');
    expect(badgeVi?.textContent).toBe('Lỗi đồng bộ');
    expect(badgeVi?.classList.contains('text-[var(--destructive)]')).toBe(true);

    const hostEn = render(<Badge tone="danger">Sync failed</Badge>);
    const badgeEn = hostEn.querySelector('span');
    expect(badgeEn?.textContent).toBe('Sync failed');
    expect(badgeEn?.classList.contains('text-[var(--destructive)]')).toBe(true);
  });

  it('preserves priority, status category, blocked and locale-aware role badge semantics', () => {
    const hostPriority = render(<PriorityBadge priority="URGENT" />);
    expect(hostPriority.textContent).toBe('Khẩn cấp');
    expect(hostPriority.querySelector('svg')?.getAttribute('aria-hidden')).toBe('true');

    const hostStatus = render(<StatusCategoryBadge category="DONE" />);
    expect(hostStatus.textContent).toBe('Hoàn thành');
    expect(hostStatus.querySelector('span')?.classList.contains('text-[var(--success)]')).toBe(true);
    expect(hostStatus.querySelector('[aria-hidden="true"]')).not.toBeNull();

    const hostBlocked = render(<BlockedBadge blockedByCount={3} />);
    const blocked = hostBlocked.querySelector('[data-testid="task-blocked-badge"]');
    expect(blocked?.textContent).toBe('Blocked (3)');
    expect(blocked?.getAttribute('title')).toContain('3');

    const hostViRoles = render(
      <I18nProvider key="vi" initialLocale="vi">
        <RoleBadge role="OWNER" />
        <RoleBadge role="ADMIN" />
        <RoleBadge role="MEMBER" />
      </I18nProvider>,
    );
    const viSpans = Array.from(hostViRoles.querySelectorAll('span'));
    expect(viSpans.map((el) => el.textContent)).toEqual(['Chủ sở hữu', 'Quản trị', 'Thành viên']);
    expect(viSpans[0].classList.contains('text-indigo-700')).toBe(true);
    expect(viSpans[1].classList.contains('text-violet-700')).toBe(true);
    expect(viSpans[2].classList.contains('text-slate-700')).toBe(true);

    const hostEnRoles = render(
      <I18nProvider key="en" initialLocale="en">
        <RoleBadge role="OWNER" />
        <RoleBadge role="ADMIN" />
        <RoleBadge role="MEMBER" />
      </I18nProvider>,
    );
    expect(Array.from(hostEnRoles.querySelectorAll('span')).map((el) => el.textContent)).toEqual([
      'Owner',
      'Admin',
      'Member',
    ]);
  });
});

describe('Avatar fallback and initials', () => {
  it('computes initials cleanly for Vietnamese names and empty inputs', () => {
    expect(initialsFrom('Nguyễn Văn An')).toBe('NA');
    for (const suffix of ['(Tôi)', '(Bạn)', '(You)']) {
      expect(initialsFrom('An Nguyễn ' + suffix)).toBe('AN');
    }
    expect(initialsFrom('Trần Thị Bích (Tôi)')).toBe('TB');
    expect(initialsFrom('Đức')).toBe('ĐỨ');
    expect(initialsFrom('')).toBe('?');
    expect(initialsFrom('   ')).toBe('?');
  });

  it('renders decorative initials fallback when avatarUrl is omitted', () => {
    const host = render(<Avatar seed="user-1" name="Nguyễn Văn An" size="md" />);
    const avatar = host.querySelector('span');
    expect(avatar).not.toBeNull();
    expect(avatar?.textContent).toBe('NA');
    expect(avatar?.getAttribute('aria-hidden')).toBe('true');
    expect(avatar?.classList.contains('size-8')).toBe(true);
  });

  it('falls back to initials when an avatar image fails to load and retries on a new url', () => {
    const host = render(
      <Avatar seed="user-2" name="Lê Hoàng Phúc" avatarUrl="https://example.invalid/broken.png" />,
    );
    const img = host.querySelector('img');
    expect(img).not.toBeNull();
    expect(img?.getAttribute('alt')).toBe('');
    expect(img?.getAttribute('aria-hidden')).toBe('true');

    act(() => {
      img?.dispatchEvent(new Event('error'));
    });

    expect(host.querySelector('img')).toBeNull();
    const fallback = host.querySelector('span');
    expect(fallback?.textContent).toBe('LP');
    expect(fallback?.getAttribute('aria-hidden')).toBe('true');

    render(
      <Avatar seed="user-2" name="Lê Hoàng Phúc" avatarUrl="https://example.invalid/next.png" />,
    );
    expect(host.querySelector('img')?.getAttribute('src')).toBe('https://example.invalid/next.png');
    const firstUrl = img?.getAttribute('src');
    render(<Avatar seed="user-2" name="Lê Hoàng Phúc" avatarUrl={firstUrl} />);
    expect(host.querySelector('img')?.getAttribute('src')).toBe(firstUrl);
  });

  it.each([
    ['G', 'df-avatar-sky'],
    ['B', 'df-avatar-emerald'],
  ])('applies the accessible dark palette to initials for seed %s', (seed, palette) => {
    const avatar = render(<Avatar seed={seed} name="An Bình" />).querySelector('span');
    expect(avatar?.classList.contains(palette)).toBe(true);
    expect(avatar?.textContent).toBe('AB');
    expect(extractRuleBlock(indexCss, '.dark .' + palette)).toMatch(/color:\s*#fff;/);
  });
});
