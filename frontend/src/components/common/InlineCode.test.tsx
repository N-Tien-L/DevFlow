import { renderToStaticMarkup } from 'react-dom/server';
import { expect, it } from 'vitest';
import { InlineCode } from './InlineCode';

it('shows only closed backticks as code and never parses anything else', () => {
  const html = renderToStaticMarkup(<InlineCode text={'Run `npm ci` in <b>web</b>, not `yarn'} />);
  expect(html).toMatch(/^Run <code [^>]*>npm ci<\/code> in &lt;b&gt;web&lt;\/b&gt;, not `yarn$/);
});
