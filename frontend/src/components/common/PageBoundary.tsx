import { Component, type ReactNode } from 'react';
import { translate as t } from '../../i18n/translate';

/** What stands in place of a page that cannot be shown. */
export function PageFailure() {
  return (
    <div role="alert" className="mx-auto flex min-h-[60dvh] max-w-md flex-col justify-center gap-3 px-6">
      <h1 className="text-xl font-bold text-[var(--df-ink)]">{t('pageBoundary.title')}</h1>
      <p className="text-sm text-[var(--df-ink-secondary)]">
        {t('pageBoundary.hint')}
      </p>
      <div className="flex flex-wrap items-center gap-3 text-sm font-semibold">
        <button type="button" className="min-h-10 rounded-lg bg-indigo-600 px-4 text-white hover:bg-indigo-700"
          onClick={() => window.location.reload()}>{t('common.refresh')}</button>
        <a className="py-2 text-[var(--df-brand)] hover:underline" href="/workspaces">{t('pageBoundary.back')}</a>
      </div>
    </div>
  );
}

/** Keep navigation usable if a page fails to render or a lazy chunk is no longer available. */
export class PageBoundary extends Component<{ children: ReactNode }> {
  state = { failed: false };

  static getDerivedStateFromError() {
    return { failed: true };
  }

  render() {
    if (!this.state.failed) return this.props.children;
    return <PageFailure />;
  }
}
