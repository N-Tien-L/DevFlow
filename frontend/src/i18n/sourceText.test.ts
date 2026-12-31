/// <reference types="vite/client" />
import { describe, expect, it } from 'vitest';

const sources = import.meta.glob<string>(['../**/*.{ts,tsx}', '!../**/*.test.{ts,tsx}', '!./areas/**', '!./messages.*'], {
  query: '?raw', import: 'default', eager: true,
});
const VIETNAMESE = /[àáảãạăằắẳẵặâầấẩẫậđèéẻẽẹêềếểễệìíỉĩịòóỏõọôồốổỗộơờớởỡợùúủũụưừứửữựỳýỷỹỵ]/i;
/** Text that is Vietnamese by design: the word forms of one language, not a missing translation. */
const ALLOWED = [
  'components/account/NotificationSettingsSection.tsx', // names a language in that language
  'components/ciAnalysis/CiAnalysisSettingsForm.tsx', // names a language in that language
  'components/common/UiPrimitives.tsx', // strips a "(Tôi)" suffix from names
  'utils/formatRelativeTime.ts', // holds both languages
];

describe('source text', () => {
  it('keeps Vietnamese text in the message catalogs', () => {
    expect(Object.keys(sources).length).toBeGreaterThan(100);
    const found = Object.entries(sources)
      .filter(([path]) => !ALLOWED.some((allowed) => path.endsWith(allowed)))
      .flatMap(([path, source]) => source.split('\n')
        .map((line, index) => ({ line: line.replace(/\/\/.*$|\/\*.*?\*\/|^\s*\*.*$/g, ''), index }))
        .filter(({ line }) => VIETNAMESE.test(line))
        .map(({ line, index }) => `${path}:${index + 1} ${line.trim()}`));
    expect(found).toEqual([]);
  });
});
