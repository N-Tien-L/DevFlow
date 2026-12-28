/** What the user enters: a day and, if wanted, a time, both on the clock of the browser. */
export interface DateTimeFields {
  date: string;
  time: string;
}

type Bound = 'from' | 'to';

const MINUTE = 60_000;
const DAY = 24 * 60 * MINUTE;

/** The clock on the wall at `instant`, written as if it were UTC. */
function wallClock(instant: number): number {
  return instant - new Date(instant).getTimezoneOffset() * MINUTE;
}

/**
 * The instant at which the local clock shows `wall`. A change of the clock can show a time twice, then `pick` decides,
 * or never, then this is the moment of the change.
 */
function instantOf(wall: number, pick: 'first' | 'last'): number {
  // A day away on either side the clock is surely before and after any change.
  const guesses = [wall - DAY, wall + DAY].map((near) => wall - (wallClock(near) - near)).sort((left, right) => left - right);
  const matches = guesses.filter((guess) => wallClock(guess) === wall);
  if (matches.length > 0) return pick === 'first' ? matches[0] : matches[matches.length - 1];
  let [before, after] = guesses;
  while (after - before > MINUTE) {
    const middle = before + Math.floor((after - before) / 2 / MINUTE) * MINUTE;
    if (wallClock(middle) < wall) before = middle;
    else after = middle;
  }
  return after;
}

/**
 * Orders two instants by the digits after the milliseconds too, which `Date` drops and the server compares.
 * `NaN`, neither before nor after, when one of them is missing or unreadable.
 */
export function compareInstants(left: string, right: string): number {
  const rest = (iso: string) => Number((/\.(\d+)/.exec(iso)?.[1] ?? '').padEnd(9, '0').slice(3, 9));
  const milliseconds = Date.parse(left) - Date.parse(right);
  return milliseconds === 0 ? rest(left) - rest(right) : milliseconds;
}

/** `null` without a valid day. The end includes its whole day or minute, down to the microseconds the log keeps. */
export function fieldsToInstant({ date, time }: DateTimeFields, bound: Bound): string | null {
  const day = Date.parse(`${date}T00:00:00Z`);
  if (!/^\d{4}-\d{2}-\d{2}$/.test(date) || Number.isNaN(day) || new Date(day).toISOString().slice(0, 10) !== date) return null;
  const clock = /^(\d{2}):(\d{2})/.exec(time);
  const wall = day + (clock ? (Number(clock[1]) * 60 + Number(clock[2])) * MINUTE : 0);
  if (bound === 'from') return new Date(instantOf(wall, 'first')).toISOString().replace('.000Z', 'Z');
  let end = clock ? instantOf(wall, 'last') : instantOf(day + DAY, 'first');
  // A skipped minute has no length: the change itself is the end.
  if (clock && wallClock(end) === wall) end += MINUTE;
  return new Date(end - 1).toISOString().replace('Z', '999Z');
}

/** Shows a bound in the fields; a whole day has no time. Unreadable text gives empty fields. */
export function instantToFields(iso: string, bound: Bound): DateTimeFields {
  const instant = Date.parse(iso);
  if (Number.isNaN(instant)) return { date: '', time: '' };
  const day = new Date(wallClock(instant)).toISOString().slice(0, 10);
  // `Date` keeps milliseconds only, so compare those.
  const edge = fieldsToInstant({ date: day, time: '' }, bound);
  const wholeDay = edge !== null && Date.parse(edge) === instant;
  return { date: day, time: wholeDay ? '' : new Date(wallClock(instant)).toISOString().slice(11, 16) };
}
