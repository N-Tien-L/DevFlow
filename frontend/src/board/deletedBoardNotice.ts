/** Cleared by the AuthProvider with the session, so a name never reaches the next account in this tab. */
const DELETED_BOARD_KEY = 'devflow.deleted-board.v1';

interface DeletedBoard {
  userId: string;
  /** Empty when it is not known. */
  name: string;
  /** The server refused the board without a reason, so neither the name nor a cause is stated. */
  unavailable: boolean;
  /** The board that opened instead; null while the redirect is still looking for one. */
  shownOn: string | null;
}

function read(): DeletedBoard | null {
  try {
    const value = JSON.parse(sessionStorage.getItem(DELETED_BOARD_KEY) ?? 'null') as Partial<DeletedBoard> | null;
    return typeof value?.userId === 'string' && typeof value.name === 'string'
      ? { userId: value.userId, name: value.name, unavailable: value.unavailable === true, shownOn: value.shownOn ?? null }
      : null;
  } catch {
    return null;
  }
}

function write(value: DeletedBoard) {
  try {
    sessionStorage.setItem(DELETED_BOARD_KEY, JSON.stringify(value));
  } catch {
    // Storage can be unavailable in private browsing; then there is no notice.
  }
}

/** Keeps the name for the pages that the redirects after a deletion open. Never put it in the browser history. */
export function rememberDeletedBoard(userId: string, name: string): void {
  write({ userId, name, unavailable: false, shownOn: null });
}

/** For an open board that answers 403 or 404: it may be deleted, or the user may have lost access. */
export function rememberUnavailableBoard(userId: string): void {
  write({ userId, name: '', unavailable: true, shownOn: null });
}

/** The board that opened in place of the lost one. */
export function showDeletedBoardOn(boardId: string): void {
  const value = read();
  if (value) write({ ...value, shownOn: boardId });
}

function lostBoardFor(userId: string | undefined, boardId: string | undefined): DeletedBoard | null {
  const value = read();
  return value && value.userId === userId && value.shownOn === (boardId ?? null) ? value : null;
}

/** The name to show to this user on this board, or null when there is no notice for it. */
export function deletedBoardFor(userId: string | undefined, boardId: string | undefined): string | null {
  const value = lostBoardFor(userId, boardId);
  return value && !value.unavailable ? value.name : null;
}

/** Whether to show the neutral notice to this user on this board. */
export function isBoardUnavailableFor(userId: string | undefined, boardId: string | undefined): boolean {
  return lostBoardFor(userId, boardId)?.unavailable ?? false;
}

export function forgetDeletedBoard(): void {
  try {
    sessionStorage.removeItem(DELETED_BOARD_KEY);
  } catch {
    // Storage can be unavailable in private browsing; nothing to clear.
  }
}
