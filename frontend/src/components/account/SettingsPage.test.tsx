// @vitest-environment jsdom
import { renderToStaticMarkup } from 'react-dom/server';
import { expect, it } from 'vitest';
import { SettingsPage } from './SettingsPage';

it('keeps the section icon decorative and separates actions from the heading', () => {
  const root = document.createElement('div');
  root.innerHTML = renderToStaticMarkup(
    <SettingsPage section="audit" title="Audit" action={<button>Export</button>}>Events</SettingsPage>,
  );
  expect(root.querySelector('header svg')?.getAttribute('aria-hidden')).toBe('true');
  expect(root.querySelector('h1')?.textContent).toBe('Audit');
  expect(root.querySelector('header button')?.textContent).toBe('Export');
  expect(root.querySelector('main')?.textContent).toContain('Events');
});
