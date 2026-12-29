import { useI18n, type MessageKey } from '../../i18n/I18nProvider';
import { translate } from '../../i18n/translate';
import { useState, type ReactNode } from 'react';
import clsx from 'clsx';
import { workspaceRoleLabel } from '../../auth/workspaceRole';
import type { ColumnStatusCategory, TaskIssueType, TaskPriority } from '../../types/board';
import { BanIcon, PrioritySignalIcon } from './Icons';

export type BadgeTone = 'neutral' | 'brand' | 'info' | 'violet' | 'success' | 'warning' | 'danger';

const BADGE_TONES: Record<BadgeTone, string> = {
  neutral: 'bg-slate-100 text-slate-700 ring-slate-200/80',
  brand: 'bg-indigo-50 text-indigo-700 ring-indigo-200/80',
  info: 'bg-sky-50 text-sky-700 ring-sky-200/80',
  violet: 'bg-violet-50 text-violet-700 ring-violet-200/80',
  success: 'bg-emerald-50 text-[var(--success)] ring-emerald-200/80',
  warning: 'bg-amber-50 text-[var(--warning)] ring-amber-200/90',
  danger: 'bg-rose-50 text-[var(--destructive)] ring-rose-200/90',
};

export function Badge({
  tone = 'neutral',
  children,
  className,
}: {
  tone?: BadgeTone;
  children: ReactNode;
  className?: string;
}) {
  return (
    <span
      className={clsx(
        'inline-flex shrink-0 items-center gap-1.5 whitespace-nowrap rounded-md px-2 py-0.5 text-xs font-semibold leading-4',
        BADGE_TONES[tone],
        className,
      )}
    >
      {children}
    </span>
  );
}

export const PRIORITY_KEY = {
  LOW: 'ui.priorityLow',
  MEDIUM: 'ui.priorityMedium',
  HIGH: 'ui.priorityHigh',
  URGENT: 'ui.priorityUrgent',
} as const satisfies Record<TaskPriority, MessageKey>;

// Getters so that importers outside React read the label in the current language.
export const PRIORITY_LABEL: Record<TaskPriority, string> = {
  get LOW() { return translate(PRIORITY_KEY.LOW); },
  get MEDIUM() { return translate(PRIORITY_KEY.MEDIUM); },
  get HIGH() { return translate(PRIORITY_KEY.HIGH); },
  get URGENT() { return translate(PRIORITY_KEY.URGENT); },
};

const PRIORITY_STYLE: Record<TaskPriority, string> = {
  LOW: 'bg-slate-100 text-slate-700 ring-slate-200/90',
  MEDIUM: 'bg-sky-50 text-sky-700 ring-sky-200/90',
  HIGH: 'bg-amber-50 text-amber-800 ring-amber-200/90',
  URGENT: 'bg-rose-50 text-rose-700 ring-rose-200/90',
};

export function PriorityBadge({ priority, className }: { priority: TaskPriority; className?: string }) {
  const { t } = useI18n();
  return (
    <span
      className={clsx(
        'inline-flex items-center gap-1 rounded-md px-2 py-0.5 text-[11px] font-semibold leading-4 ring-1 ring-inset',
        PRIORITY_STYLE[priority],
        className,
      )}
    >
      <PrioritySignalIcon priority={priority} />
      <span>{t(PRIORITY_KEY[priority])}</span>
    </span>
  );
}

export const ISSUE_TYPE_KEY = {
  TASK: 'ui.issueTypeTask',
  BUG: 'ui.issueTypeBug',
  FEATURE: 'ui.issueTypeFeature',
  CHORE: 'ui.issueTypeChore',
} as const satisfies Record<TaskIssueType, string>;

const ISSUE_TYPE_STYLE: Record<TaskIssueType, string> = {
  TASK: 'text-slate-600',
  BUG: 'text-rose-700',
  FEATURE: 'text-emerald-700',
  CHORE: 'text-sky-700',
};

export function IssueTypeBadge({ issueType, className }: { issueType: TaskIssueType; className?: string }) {
  const { t } = useI18n();
  return (
    <span
      data-testid="task-issue-type-badge"
      data-issue-type={issueType}
      className={clsx(
        'inline-flex shrink-0 items-center gap-1.5 text-xs font-semibold leading-4 before:size-1.5 before:rounded-full before:bg-current',
        ISSUE_TYPE_STYLE[issueType] ?? ISSUE_TYPE_STYLE.TASK,
        className,
      )}
    >
      {t(ISSUE_TYPE_KEY[issueType] ?? ISSUE_TYPE_KEY.TASK)}
    </span>
  );
}

export function StoryPointsBadge({
  storyPoints,
  className,
}: {
  storyPoints: number | null | undefined;
  className?: string;
}) {
  if (storyPoints === null || storyPoints === undefined) {
    return null;
  }
  return (
    <span
      data-testid="task-story-points-badge"
      title={`${storyPoints} story points`}
      className={clsx(
        'tabular-nums inline-flex shrink-0 items-center gap-1.5 text-xs font-medium leading-4 text-slate-600',
        className,
      )}
    >
      {storyPoints} pts
    </span>
  );
}

export function BlockedBadge({
  blockedByCount,
  className,
}: {
  blockedByCount?: number;
  className?: string;
}) {
  const { t } = useI18n();
  const count = blockedByCount && blockedByCount > 0 ? blockedByCount : 1;
  return (
    <span
      data-testid="task-blocked-badge"
      title={t('ui.blockedBy', { count })}
      className={clsx(
        'inline-flex shrink-0 items-center gap-1 rounded-md bg-rose-100/90 px-1.5 py-0.5 text-[10px] font-bold leading-4 text-rose-800 ring-1 ring-inset ring-rose-300/90',
        className,
      )}
    >
      <BanIcon className="size-3 shrink-0" />
      <span>{t('taskDetail.blockedCount', { count })}</span>
    </span>
  );
}

export const STATUS_CATEGORY_META: Record<
  ColumnStatusCategory,
  { label: string; key: MessageKey; tone: BadgeTone; dot: string; bar: string }
> = {
  TODO: { get label() { return translate('ui.statusTodo'); }, key: 'ui.statusTodo', tone: 'neutral', dot: 'bg-slate-400', bar: 'bg-slate-400/80' },
  IN_PROGRESS: { get label() { return translate('ui.statusDoing'); }, key: 'ui.statusDoing', tone: 'info', dot: 'bg-sky-500', bar: 'bg-sky-500' },
  IN_REVIEW: { get label() { return translate('ui.statusReview'); }, key: 'ui.statusReview', tone: 'violet', dot: 'bg-violet-500', bar: 'bg-violet-500' },
  DONE: { get label() { return translate('ui.statusDone'); }, key: 'ui.statusDone', tone: 'success', dot: 'bg-emerald-500', bar: 'bg-emerald-500' },
};

export function StatusCategoryBadge({ category, className }: { category: ColumnStatusCategory; className?: string }) {
  const { t } = useI18n();
  const meta = STATUS_CATEGORY_META[category] ?? STATUS_CATEGORY_META.TODO;
  return (
    <Badge tone={meta.tone} className={className}>
      <span className={clsx('size-1.5 rounded-full', meta.dot)} aria-hidden="true" />
      <span>{t(meta.key)}</span>
    </Badge>
  );
}

export function RoleBadge({ role, className }: { role: string; className?: string }) {
  const { t } = useI18n();
  const tone: BadgeTone = role === 'OWNER' ? 'brand' : role === 'ADMIN' ? 'violet' : 'neutral';
  return (
    <Badge tone={tone} className={className}>
      {workspaceRoleLabel(role, t)}
    </Badge>
  );
}

const AVATAR_PALETTES = [
  'bg-indigo-100 text-indigo-700 ring-indigo-200/80',
  'df-avatar-sky bg-sky-100 text-sky-700 ring-sky-200/80',
  'bg-violet-100 text-violet-700 ring-violet-200/80',
  'df-avatar-emerald bg-emerald-100 text-emerald-700 ring-emerald-200/80',
  'bg-amber-100 text-amber-800 ring-amber-200/80',
  'bg-rose-100 text-rose-700 ring-rose-200/80',
  'bg-teal-100 text-teal-700 ring-teal-200/80',
];

function hashString(seed: string) {
  let hash = 0;
  for (let i = 0; i < seed.length; i += 1) {
    hash = (hash * 31 + seed.charCodeAt(i)) >>> 0;
  }
  return hash;
}

export function initialsFrom(name: string) {
  const clean = name.trim().replace(/\s+\((?:Tôi|Bạn|You)\)$/, '');
  if (!clean) return '?';
  const parts = clean.split(/\s+/).filter(Boolean);
  if (parts.length >= 2) {
    return `${parts[0].charAt(0)}${parts[parts.length - 1].charAt(0)}`.toUpperCase();
  }
  return clean.slice(0, 2).toUpperCase();
}

interface AvatarProps {
  seed: string;
  name: string;
  avatarUrl?: string | null;
  size?: 'xs' | 'sm' | 'card' | 'people' | 'md' | 'lg';
  /** One quiet colour for everybody, where the avatar only says who and need not stand out. */
  brand?: boolean;
  className?: string;
}

export function Avatar(props: AvatarProps) {
  // A different URL starts a fresh image load, even when returning to a previously failed URL.
  return <AvatarContent key={props.avatarUrl} {...props} />;
}

function AvatarContent({ seed, name, avatarUrl, size = 'sm', brand, className }: AvatarProps) {
  const [failed, setFailed] = useState(false);
  const sizeClass =
    size === 'xs'
      ? 'size-5 text-[10px]'
      : size === 'sm'
        ? 'size-6 text-[10px]'
        : size === 'card'
          ? 'size-7 text-xs'
        : size === 'people'
          ? 'size-9 text-xs'
        : size === 'lg'
          ? 'size-11 text-sm'
          : 'size-8 text-xs';

  if (avatarUrl && !failed) {
    return (
      <img
        src={avatarUrl}
        alt=""
        aria-hidden="true"
        onError={() => setFailed(true)}
        className={clsx('shrink-0 rounded-full object-cover ring-1 ring-slate-200', sizeClass, className)}
      />
    );
  }

  const palette = brand ? 'bg-[var(--df-tint)] text-[var(--df-on-tint)] ring-transparent' : AVATAR_PALETTES[hashString(seed || name) % AVATAR_PALETTES.length];
  return (
    <span
      className={clsx(
        'inline-grid shrink-0 place-items-center rounded-full font-bold tracking-tight ring-1 ring-inset',
        sizeClass,
        palette,
        className,
      )}
      aria-hidden="true"
    >
      {initialsFrom(name)}
    </span>
  );
}

export function LoadingSpinner({ className }: { className?: string }) {
  return (
    <svg
      className={clsx('size-4 animate-spin motion-reduce:animate-none', className)}
      viewBox="0 0 24 24"
      fill="none"
      aria-hidden="true"
    >
      <circle className="opacity-25" cx="12" cy="12" r="9.5" stroke="currentColor" strokeWidth="3" />
      <path className="opacity-85" fill="currentColor" d="M4 12a8 8 0 0 1 8-8V1.5C6.2 1.5 1.5 6.2 1.5 12H4Z" />
    </svg>
  );
}

export function EmptyStatePanel({
  icon,
  eyebrow,
  title,
  description,
  actions,
  className,
}: {
  icon: ReactNode;
  eyebrow?: string;
  title: string;
  description: ReactNode;
  actions?: ReactNode;
  className?: string;
}) {
  return (
    <section
      className={clsx(
        'rounded-2xl border border-dashed border-[var(--df-input)] bg-[var(--df-surface)] bg-[radial-gradient(var(--df-border)_1px,transparent_1px)] [background-size:16px_16px] px-5 py-10 text-center sm:px-8 sm:py-12',
        className,
      )}
    >
      <div className="mx-auto mb-4 grid size-12 place-items-center rounded-2xl border border-[var(--df-border)] bg-[var(--df-surface)] text-[var(--df-brand)] shadow-xs">
        {icon}
      </div>
      {eyebrow && (
        <p className="text-[11px] font-bold uppercase tracking-[0.16em] text-indigo-600">{eyebrow}</p>
      )}
      <h2 className="mt-1.5 text-lg font-bold tracking-tight text-slate-950 sm:text-xl">{title}</h2>
      <p className="mx-auto mt-2 max-w-md text-sm leading-6 text-[var(--df-ink-muted)]">{description}</p>
      {actions && <div className="mt-6 flex flex-wrap items-center justify-center gap-3">{actions}</div>}
    </section>
  );
}
