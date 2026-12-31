import { describe, expect, it } from 'vitest';
import type { ChatMessage, ChatMessageStatus } from '../../types/chat';
import { actionTurn, MAX_BODY_BYTES, recentTurns, withHistory } from './chatHistory';

const turn = (question: string, answer: string, status: ChatMessageStatus = 'done', workspaceId = 'ws-1'): ChatMessage[] => [
  { id: `q-${question}`, role: 'user', content: question, timestamp: '' },
  { id: `a-${question}`, role: 'assistant', content: answer, timestamp: '', status, workspaceId },
];
const bytes = (value: unknown) => new TextEncoder().encode(JSON.stringify(value)).length;
const request = { conversationId: 'c', workspaceId: 'ws-1', message: 'Thế còn của Quốc Bảo?', timeZone: 'Asia/Ho_Chi_Minh' };

describe('recentTurns', () => {
  it('takes the three newest answered turns of this workspace', () => {
    const messages = [
      ...turn('1', 'one'),
      ...turn('2', 'two'),
      ...turn('failed', 'error text', 'error'),
      ...turn('3', 'three'),
      ...turn('stopped', 'half', 'cancelled'),
      ...turn('elsewhere', 'secret', 'done', 'ws-2'),
      ...turn('4', 'four'),
      ...turn('running', 'so far', 'streaming'),
    ];

    expect(recentTurns(messages, 'ws-1')).toEqual([
      { question: '2', answer: 'two' },
      { question: '3', answer: 'three' },
      { question: '4', answer: 'four' },
    ]);
  });

  it('cuts long texts without splitting a character and leaves out empty answers', () => {
    const [cut] = recentTurns(turn('q'.repeat(299) + '😀', 'a'.repeat(500)), 'ws-1');

    expect(cut.question).toBe('q'.repeat(299));
    expect(cut.answer).toHaveLength(400);
    expect(recentTurns(turn('empty', ' '), 'ws-1')).toEqual([]);
  });

  it('describes a proposal by its titles', () => {
    const messages = turn('Phân task hoàn tiền', 'Dưới đây là gợi ý:');
    messages[1].proposals = [{ title: 'API hoàn tiền', description: 'x' }, { title: 'Màn hình', description: 'y' }];

    expect(recentTurns(messages, 'ws-1')[0].answer).toBe('Dưới đây là gợi ý: API hoàn tiền; Màn hình');
  });
});

describe('withHistory', () => {
  const full = Array.from({ length: 3 }, (_, index) => ({ question: `${index}`.padEnd(300, 'ệ'), answer: 'ệ'.repeat(400) }));

  it('leaves out the oldest turns until the frame fits and keeps the question whole', () => {
    const sent = withHistory(request, full);
    expect(sent.history).toEqual(full);

    const longer = withHistory({ ...request, message: 'ệ'.repeat(1_000) }, full);
    expect(longer.history).toEqual(full.slice(1));
    expect(bytes(longer)).toBeLessThanOrEqual(MAX_BODY_BYTES);

    const longest = withHistory({ ...request, message: 'ệ'.repeat(2_000) }, full);
    expect(longest.message).toHaveLength(2_000);
    expect(longest).not.toHaveProperty('history');
    expect(bytes(longest)).toBeLessThanOrEqual(MAX_BODY_BYTES);
  });

  it('adds nothing to a first question', () => {
    expect(withHistory(request, [])).toEqual(request);
  });
});

describe('actionTurn', () => {
  it('sends a draft with its last item', () => {
    const draft = `${'- một bước của bản nháp\n'.repeat(30)}- bước cuối`;
    expect(actionTurn('Tách bước 2', draft).answer.endsWith('bước cuối')).toBe(true);
  });
});
