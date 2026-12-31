import type { taskHelpVi } from './taskHelp.vi';

export const taskHelpEn: Record<keyof typeof taskHelpVi, string> = {
  'taskHelp.loading': 'Loading…',
  'taskHelp.error.badAnswer': 'The server sent data that cannot be read.',

  'taskHelp.blockers.title': 'What is blocking this?',
  'taskHelp.blockers.failed': 'Could not check what is blocking this task.',
  'taskHelp.blockers.done': 'This task is finished.',
  'taskHelp.blockers.none': 'Nothing seems to be blocking this task.',
  'taskHelp.blockers.waiting': 'Waiting for these tasks:',
  'taskHelp.blockers.ciFailed': 'CI is failing.',
  'taskHelp.blockers.openPr': 'PR #{number} is not merged yet:',
  'taskHelp.blockers.overdue': 'The task is overdue since {date}.',
  'taskHelp.blockers.overdueNoDate': 'The task is overdue.',
  'taskHelp.blockers.unassigned': 'Nobody has this task.',

  'taskHelp.summary.title': 'Summary',
  'taskHelp.summary.create': 'Summarize task',
  'taskHelp.summary.again': 'Summarize again',
  'taskHelp.summary.cost': 'Uses one AI turn. Everybody who can see the task sees the summary.',
  'taskHelp.summary.busy': 'Summarizing…',
  'taskHelp.summary.generating': 'Somebody is summarizing this task…',
  'taskHelp.summary.slow': 'The summary is still not ready.',
  'taskHelp.summary.check': 'Check again',
  'taskHelp.summary.stale': 'This summary is old: the task changed after it was made.',
  'taskHelp.summary.decisions': 'Decisions',
  'taskHelp.summary.openQuestions': 'Open questions',
  'taskHelp.summary.nextActions': 'Next actions',
  'taskHelp.summary.madeAt': 'Summarized: {when}',
  'taskHelp.summary.readFailed': 'Could not read the summary.',
  'taskHelp.summary.failed': 'Could not make the summary. Try again in a few minutes.',
  'taskHelp.summary.limit': 'No AI turns left. Try again in',
  'taskHelp.summary.noInput': 'There is nothing to summarize yet. Add a description or a comment.',

  'taskHelp.scope.answered': 'Answered for task {key}.',
  'taskHelp.scope.askProject': 'Ask the whole project',
  'taskHelp.checklistComplete': 'The checklist already has these steps. There is nothing to add.',
};
