import { describe, expect, it } from 'vitest';
import { scopesFromBoardMutation } from '../board/boardSyncCoordinator';
import { parseBoardMutationMessage } from './boardMutation';

const BOARD_ID = '22222222-2222-4222-8222-222222222222';
const EVENT_ID = '11111111-1111-4111-8111-111111111111';
const CORR_ID = '33333333-3333-4333-8333-333333333333';
const ACTOR_ID = '44444444-4444-4444-8444-444444444444';
const TASK_ID = '55555555-5555-4555-8555-555555555555';
const COL_ID = '66666666-6666-4666-8666-666666666666';
const COL_2_ID = '77777777-7777-4777-8777-777777777777';

describe('parseBoardMutationMessage', () => {
  it('accepts CARD_ATTACHMENTS_CHANGED board mutations', () => {
    const parsed = parseBoardMutationMessage(
      JSON.stringify({
        schemaVersion: 1,
        eventId: EVENT_ID,
        type: 'CARD_ATTACHMENTS_CHANGED',
        boardId: BOARD_ID,
        occurredAt: '2026-12-13T04:00:00Z',
        correlationId: CORR_ID,
        actorId: ACTOR_ID,
        data: {
          taskId: TASK_ID,
          columnId: COL_ID,
          sourceColumnId: null,
          destinationColumnId: null,
          fromPosition: null,
          toPosition: null,
          affectedColumnIds: [COL_ID],
          changedFields: ['attachments'],
          refresh: ['TASK_LISTS', 'TASK_DETAIL'],
        },
      }),
      BOARD_ID,
    );

    expect(parsed).not.toBeNull();
    expect(parsed?.type).toBe('CARD_ATTACHMENTS_CHANGED');
    expect(parsed?.data.taskId).toBe(TASK_ID);
    expect(parsed?.data.refresh).toEqual(['TASK_LISTS', 'TASK_DETAIL']);
  });

  it('accepts BOARD_BULK_MUTATED and computes coalesced refresh scopes', () => {
    const parsed = parseBoardMutationMessage(
      JSON.stringify({
        schemaVersion: 1,
        eventId: EVENT_ID,
        type: 'BOARD_BULK_MUTATED',
        boardId: BOARD_ID,
        occurredAt: '2026-12-13T07:00:00Z',
        correlationId: CORR_ID,
        actorId: ACTOR_ID,
        data: {
          taskId: null,
          columnId: null,
          sourceColumnId: null,
          destinationColumnId: COL_2_ID,
          fromPosition: null,
          toPosition: null,
          affectedColumnIds: [COL_ID, COL_2_ID],
          changedFields: ['columnId', 'position'],
          refresh: ['TASK_LISTS', 'TASK_DETAIL', 'ARCHIVE_DRAWER'],
        },
      }),
      BOARD_ID,
    );

    expect(parsed).not.toBeNull();
    expect(parsed?.type).toBe('BOARD_BULK_MUTATED');

    const scopes = scopesFromBoardMutation(parsed!, TASK_ID, COL_ID, false);
    expect(scopes.full).toBe(false);
    expect([...scopes.refreshColumns]).toEqual([COL_ID, COL_2_ID]);
    expect(scopes.refreshTaskDetail).toBe(true);
    expect(scopes.refreshArchive).toBe(true);
  });

  it('accepts SPRINT_UPDATED and BACKLOG_UPDATED board mutations', () => {
    const sprintMsg = parseBoardMutationMessage(
      JSON.stringify({
        schemaVersion: 1,
        eventId: EVENT_ID,
        type: 'SPRINT_UPDATED',
        boardId: BOARD_ID,
        occurredAt: '2026-12-13T05:00:00Z',
        correlationId: CORR_ID,
        actorId: ACTOR_ID,
        data: {
          taskId: null,
          columnId: null,
          sourceColumnId: null,
          destinationColumnId: null,
          fromPosition: null,
          toPosition: null,
          affectedColumnIds: [COL_ID],
          changedFields: ['sprints', 'sprintId'],
          refresh: ['SPRINTS', 'BACKLOG', 'TASK_LISTS'],
        },
      }),
      BOARD_ID,
    );
    expect(sprintMsg?.type).toBe('SPRINT_UPDATED');
    expect(sprintMsg?.data.refresh).toEqual(['SPRINTS', 'BACKLOG', 'TASK_LISTS']);

    const backlogMsg = parseBoardMutationMessage(
      JSON.stringify({
        schemaVersion: 1,
        eventId: EVENT_ID,
        type: 'BACKLOG_UPDATED',
        boardId: BOARD_ID,
        occurredAt: '2026-12-13T05:01:00Z',
        correlationId: CORR_ID,
        actorId: ACTOR_ID,
        data: {
          taskId: TASK_ID,
          columnId: COL_ID,
          sourceColumnId: null,
          destinationColumnId: null,
          fromPosition: null,
          toPosition: null,
          affectedColumnIds: [],
          changedFields: ['backlogRank'],
          refresh: ['BACKLOG'],
        },
      }),
      BOARD_ID,
    );
    expect(backlogMsg?.type).toBe('BACKLOG_UPDATED');
    expect(backlogMsg?.data.refresh).toEqual(['BACKLOG']);
  });

  it('refreshes open task comments when CARD_UPDATED includes commentReactions', () => {
    const parsed = parseBoardMutationMessage(
      JSON.stringify({
        schemaVersion: 1,
        eventId: EVENT_ID,
        type: 'CARD_UPDATED',
        boardId: BOARD_ID,
        occurredAt: '2026-12-14T08:00:00Z',
        correlationId: CORR_ID,
        actorId: ACTOR_ID,
        data: {
          taskId: TASK_ID,
          columnId: COL_ID,
          sourceColumnId: null,
          destinationColumnId: null,
          fromPosition: null,
          toPosition: 0,
          affectedColumnIds: [COL_ID],
          changedFields: ['commentReactions'],
          refresh: ['TASK_DETAIL'],
        },
      }),
      BOARD_ID,
    );

    expect(parsed).not.toBeNull();
    const scopes = scopesFromBoardMutation(parsed!, TASK_ID, COL_ID, false);
    expect(scopes.refreshTaskDetail).toBe(true);
    expect(scopes.refreshComments).toBe(true);
    expect(scopes.full).toBe(false);
  });
});
