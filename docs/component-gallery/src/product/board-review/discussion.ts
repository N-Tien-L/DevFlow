import type { State } from "./model.ts";
import { codePointLength, COMMENT_MAX_LENGTH } from "./taskOps.ts";

export interface CommentRecord {
  id: string;
  taskId: string;
  boardId: string;
  authorId: string;
  authorName: string;
  body: string;
  parentId: string | null;
  createdAt: string;
  updatedAt: string | null;
  version: number;
  /** emoji -> list of user IDs who reacted */
  reactions: Record<string, string[]>;
  mentions: string[];
}

export interface DiscussionState {
  comments: CommentRecord[];
  seenClientIds: string[];
  simulateSendError?: boolean;
}

export const WORKSPACE_DIRECTORY: Record<string, ReadonlyArray<{ id: string; handle: string; name: string }>> = {
  devflow: [
    { id: "TL", handle: "tienlam", name: "Tien Lam" },
    { id: "XL", handle: "xuanle", name: "Xuan Le" },
    { id: "AL", handle: "anhly", name: "Anh Ly" },
    { id: "MK", handle: "minhkhoa", name: "Minh Khoa" },
  ],
  mobile: [
    { id: "TL", handle: "tienlam", name: "Tien Lam" },
    { id: "XL", handle: "xuanle", name: "Xuan Le" },
  ],
  studio: [
    { id: "TL", handle: "tienlam", name: "Tien Lam" },
    { id: "AL", handle: "anhly", name: "Anh Ly" },
  ],
};

export function mentionCandidates(state: State, boardId: string) {
  const board = state.boards.find(b => b.id === boardId);
  if (!board) return [];
  return WORKSPACE_DIRECTORY[board.workspaceId] ?? [];
}

export function extractValidMentions(state: State, boardId: string, body: string): string[] {
  const allowed = new Map(mentionCandidates(state, boardId).map(m => [m.handle.toLowerCase(), m.handle]));
  const found = new Set<string>();
  const regex = /@([a-zA-Z0-9_.-]+)/g;
  let match: RegExpExecArray | null;
  while ((match = regex.exec(body)) !== null) {
    const canonical = allowed.get(match[1].toLowerCase());
    if (canonical) found.add(canonical);
  }
  return [...found];
}

export function validateCommentBody(body: string): { ok: true; value: string } | { ok: false; code: string } {
  const value = body.trim();
  if (!value) return { ok: false, code: "COMMENT_REQUIRED" };
  if (codePointLength(value) > COMMENT_MAX_LENGTH) return { ok: false, code: "COMMENT_TOO_LONG" };
  return { ok: true, value };
}

function assertBoardWritable(state: State, boardId: string) {
  const board = state.boards.find(b => b.id === boardId);
  const ws = state.workspaces.find(w => w.id === board?.workspaceId);
  if (!board || !ws?.role) throw new Error("NOT_FOUND");
  if (board.archived) throw new Error("BOARD_ARCHIVED");
  return { board, ws };
}

export function seedDiscussion(state: State): DiscussionState {
  const comments: CommentRecord[] = [];
  if (state.tasks.some(t => t.boardId === "platform" && t.id === "T-201")) {
    comments.push(
      {
        id: "cmt-seed-1",
        taskId: "T-201",
        boardId: "platform",
        authorId: "MK",
        authorName: "Minh Khoa",
        body: "Mình tái hiện được trên hai cửa sổ. Bộ lọc vẫn còn, nhưng thẻ không đổi cột.",
        parentId: null,
        createdAt: "2026-12-20T09:10:00Z",
        updatedAt: null,
        version: 1,
        reactions: { "👍": ["TL"] },
        mentions: [],
      },
      {
        id: "cmt-seed-2",
        taskId: "T-201",
        boardId: "platform",
        authorId: "XL",
        authorName: "Xuan Le",
        body: "CI #882 tái hiện lỗi đồng bộ. Mình đã liên kết log với PR #142 để @tienlam cùng xem.",
        parentId: "cmt-seed-1",
        createdAt: "2026-12-21T14:25:00Z",
        updatedAt: null,
        version: 1,
        reactions: { "👍": ["TL", "AL"], "❤️": ["TL"] },
        mentions: ["tienlam"],
      },
    );
  }
  return { comments, seenClientIds: [], simulateSendError: false };
}

export function addComment(
  state: State,
  disc: DiscussionState,
  input: {
    boardId: string;
    taskId: string;
    authorId: string;
    authorName: string;
    body: string;
    parentId?: string | null;
    clientRequestId?: string;
    nowIso?: string;
  },
): { disc: DiscussionState; comment: CommentRecord; duplicate: boolean } {
  assertBoardWritable(state, input.boardId);
  if (disc.simulateSendError) throw new Error("SEND_FAILED");
  if (input.clientRequestId && disc.seenClientIds.includes(input.clientRequestId)) {
    const existing = disc.comments.find(c => c.id === input.clientRequestId);
    if (existing) return { disc, comment: existing, duplicate: true };
  }
  const validated = validateCommentBody(input.body);
  if (!validated.ok) throw new Error(validated.code);

  const id = input.clientRequestId ?? `cmt-${crypto.randomUUID().slice(0, 8)}`;
  const comment: CommentRecord = {
    id,
    taskId: input.taskId,
    boardId: input.boardId,
    authorId: input.authorId,
    authorName: input.authorName,
    body: validated.value,
    parentId: input.parentId ?? null,
    createdAt: input.nowIso ?? new Date().toISOString(),
    updatedAt: null,
    version: 1,
    reactions: {},
    mentions: extractValidMentions(state, input.boardId, validated.value),
  };
  return {
    disc: {
      ...disc,
      comments: [...disc.comments, comment],
      seenClientIds: input.clientRequestId ? [...disc.seenClientIds, input.clientRequestId] : disc.seenClientIds,
    },
    comment,
    duplicate: false,
  };
}

export function editComment(
  state: State,
  disc: DiscussionState,
  input: {
    boardId: string;
    commentId: string;
    actorId: string;
    body: string;
    expectedVersion: number;
    nowIso?: string;
  },
): DiscussionState {
  assertBoardWritable(state, input.boardId);
  const existing = disc.comments.find(c => c.id === input.commentId && c.boardId === input.boardId);
  if (!existing) throw new Error("NOT_FOUND");
  // Strictly author-only edit: even ADMIN/OWNER cannot edit another user's comment
  if (existing.authorId !== input.actorId) throw new Error("FORBIDDEN");
  if (existing.version !== input.expectedVersion) throw new Error("VERSION_CONFLICT");

  const validated = validateCommentBody(input.body);
  if (!validated.ok) throw new Error(validated.code);

  return {
    ...disc,
    comments: disc.comments.map(c =>
      c.id === input.commentId
        ? {
            ...c,
            body: validated.value,
            mentions: extractValidMentions(state, input.boardId, validated.value),
            updatedAt: input.nowIso ?? new Date().toISOString(),
            version: c.version + 1,
          }
        : c,
    ),
  };
}

export function deleteComment(
  state: State,
  disc: DiscussionState,
  input: {
    boardId: string;
    commentId: string;
    actorId: string;
  },
): DiscussionState {
  const { ws } = assertBoardWritable(state, input.boardId);
  const existing = disc.comments.find(c => c.id === input.commentId && c.boardId === input.boardId);
  if (!existing) throw new Error("NOT_FOUND");
  const isAuthor = existing.authorId === input.actorId;
  const isModerator = ws.role === "ADMIN" || ws.role === "OWNER";
  if (!isAuthor && !isModerator) throw new Error("FORBIDDEN");

  return {
    ...disc,
    comments: disc.comments.filter(c => c.id !== input.commentId),
  };
}

export function toggleCommentReaction(
  state: State,
  disc: DiscussionState,
  input: {
    boardId: string;
    commentId: string;
    userId: string;
    emoji: string;
  },
): DiscussionState {
  assertBoardWritable(state, input.boardId);
  const existing = disc.comments.find(c => c.id === input.commentId && c.boardId === input.boardId);
  if (!existing) throw new Error("NOT_FOUND");
  const currentUsers = existing.reactions[input.emoji] ?? [];
  const nextUsers = currentUsers.includes(input.userId)
    ? currentUsers.filter(u => u !== input.userId)
    : [...currentUsers, input.userId];
  return {
    ...disc,
    comments: disc.comments.map(c =>
      c.id === input.commentId
        ? { ...c, reactions: { ...c.reactions, [input.emoji]: nextUsers } }
        : c,
    ),
  };
}

export function listCommentsPage(
  disc: DiscussionState,
  boardId: string,
  taskId: string,
  page = 0,
  size = 10,
) {
  const all = disc.comments.filter(c => c.boardId === boardId && c.taskId === taskId);
  const start = page * size;
  return {
    total: all.length,
    page,
    size,
    rows: all.slice(start, start + size),
  };
}
