import type { I18nContextValue } from '../../i18n/I18nProvider';
import type { NotificationResponse } from '../../types/notification';

const TEXT_BY_TYPE = {
  'task.created': 'assigned',
  'task.assigned': 'assigned',
  TASK_ASSIGNED: 'assigned', // the split stack's name for a new assignment
  'task.status_changed': 'statusChanged',
  'task.commented': 'commented',
  'task.comment_mentioned': 'mentioned',
  'task.watcher_subscribed': 'watching',
  'git.pr_opened': 'prOpened',
  'git.pr_merged': 'prMerged',
  'ci.task_failed': 'ciFailed',
  'ci.failure_summarized': 'ciAnalyzed',
  'risk.deadline_flagged': 'deadlineRisk',
} as const;

/** The API has no separate fields for these, so they come out of the fixed sentence around them. */
const COMMENT = /^(?:A new comment was added to|You were mentioned in a comment on) (\S+): ([\s\S]+)$/;

const ANALYZED = 'A CI failure linked to your task has been analyzed. Open the task to review it.';
const TEAM_FIX = 'Your team has a fix for a CI failure linked to your task. Open the task to review it.';

/** Any other text in a CI alert is the analysis of the failure, which must stay visible. */
const FIXED_CI_TEXT = new Set([
  'A CI pipeline linked to your task failed.',
  'A CI run failed for a commit linked to your task.',
  ANALYZED,
  TEAM_FIX,
]);

/** Title and body in the current language. Unknown types keep the text of the server. */
export function notificationText(
  { type, title, content }: Pick<NotificationResponse, 'type' | 'title' | 'content'>,
  t: I18nContextValue['t'],
): { title: string; content: string } {
  if (!Object.hasOwn(TEXT_BY_TYPE, type)) return { title, content };
  // One alert per failure: its title says how the analysis ended. The text can be the summary.
  const name = type === 'ci.task_failed' && title === 'CI failure: team fix available' ? 'ciTeamFix'
    : type === 'ci.task_failed' && title === 'CI failure analyzed' ? 'ciAnalyzed'
      : TEXT_BY_TYPE[type as keyof typeof TEXT_BY_TYPE];
  const localTitle = t(`notification.type.${name}.title`);
  if (name === 'commented' || name === 'mentioned') {
    const [, taskKey, excerpt] = COMMENT.exec(content) ?? [];
    return {
      title: localTitle,
      content: taskKey ? t(`notification.type.${name}.body`, { taskKey, excerpt }) : content,
    };
  }
  const analysis = (name === 'ciFailed' || name === 'ciAnalyzed' || name === 'ciTeamFix') && !FIXED_CI_TEXT.has(content);
  return { title: localTitle, content: analysis ? content : t(`notification.type.${name}.body`) };
}
