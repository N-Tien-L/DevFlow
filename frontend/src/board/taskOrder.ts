/**
 * The order in which the task detail steps: the current list. The open task can have left the list, because it
 * was deleted or no longer matches the filter; then it keeps its place, so that "next" is still the row after it.
 */
export function orderAround(previous: string[], current: string[], openId: string | null): string[] {
  let next = current;
  const place = openId === null ? -1 : previous.indexOf(openId);
  if (place >= 0 && !current.includes(openId!)) {
    const before = previous.slice(0, place).reverse().find((id) => current.includes(id));
    const at = before === undefined ? 0 : current.indexOf(before) + 1;
    next = [...current.slice(0, at), openId!, ...current.slice(at)];
  }
  return next.length === previous.length && next.every((id, index) => id === previous[index]) ? previous : next;
}
