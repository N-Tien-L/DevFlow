// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { ApiRequest } from '../api/boardApi';
import type { RiskLabel } from '../types/risk';
import { RISK_REFRESH_INTERVAL_MS, useBoardRiskLabels } from './useBoardRiskLabels';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const WS = '11111111-1111-4111-8111-111111111111';
const BOARD = '33333333-3333-4333-8333-333333333333';
const TASK = '55555555-5555-4555-8555-555555555555';

function label(taskId: string, severity: RiskLabel['severity'] = 'HIGH'): RiskLabel {
  return { taskId, severity, reasons: [{ code: 'OVERDUE', hours: 3 }] };
}

describe('useBoardRiskLabels', () => {
  let root: Root | null = null;
  let container: HTMLDivElement | null = null;
  let latest: ReadonlyMap<string, RiskLabel>;

  function Harness(props: {
    request: ApiRequest;
    workspaceId: string;
    boardId?: string;
    sessionGeneration: number;
    enabled: boolean;
    revision: string;
  }) {
    latest = useBoardRiskLabels(props);
    return null;
  }

  beforeEach(() => {
    container = document.createElement('div');
    document.body.appendChild(container);
    root = createRoot(container);
  });

  afterEach(() => {
    vi.useRealTimers();
    if (root) {
      act(() => root?.unmount());
      root = null;
    }
    container?.remove();
    container = null;
  });

  it('asks once after the board loads and at most once per 30 seconds after changes', async () => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date('2027-01-01T10:00:00Z'));
    const requestMock = vi.fn(async (path: string) => {
      expect(path).toContain('/api/v1/ai/deadline-risks');
      return { gitKnown: true, items: [label(TASK)] };
    });
    const request = requestMock as unknown as ApiRequest;

    await act(async () => {
      root?.render(<Harness request={request} workspaceId={WS} boardId={BOARD} sessionGeneration={1} enabled={false} revision="r1" />);
    });
    expect(requestMock).not.toHaveBeenCalled();

    await act(async () => {
      root?.render(<Harness request={request} workspaceId={WS} boardId={BOARD} sessionGeneration={1} enabled revision="r1" />);
      await Promise.resolve();
    });
    expect(requestMock).toHaveBeenCalledTimes(1);
    expect(String(requestMock.mock.calls[0][0])).toContain(`/api/v1/ai/deadline-risks?workspaceId=${WS}&boardId=${BOARD}`);
    expect(latest.get(TASK)?.severity).toBe('HIGH');

    await act(async () => {
      vi.advanceTimersByTime(10_000);
    });
    await act(async () => {
      root?.render(<Harness request={request} workspaceId={WS} boardId={BOARD} sessionGeneration={1} enabled revision="r2" />);
    });
    expect(requestMock).toHaveBeenCalledTimes(1);

    await act(async () => {
      await vi.advanceTimersByTimeAsync(RISK_REFRESH_INTERVAL_MS - 10_000);
    });
    expect(requestMock).toHaveBeenCalledTimes(2);

    await act(async () => {
      vi.advanceTimersByTime(RISK_REFRESH_INTERVAL_MS);
    });
    await act(async () => {
      root?.render(<Harness request={request} workspaceId={WS} boardId={BOARD} sessionGeneration={1} enabled revision="r3" />);
      await Promise.resolve();
    });
    expect(requestMock).toHaveBeenCalledTimes(3);
  });

  it('shows no label when the request fails', async () => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date('2027-01-01T10:00:00Z'));
    const requestMock = vi.fn()
      .mockResolvedValueOnce({ gitKnown: true, items: [label(TASK)] })
      .mockRejectedValueOnce(new Error('404'));
    const request = requestMock as unknown as ApiRequest;

    await act(async () => {
      root?.render(<Harness request={request} workspaceId={WS} boardId={BOARD} sessionGeneration={1} enabled revision="r1" />);
      await Promise.resolve();
    });
    expect(latest.get(TASK)).toBeDefined();

    await act(async () => {
      root?.render(<Harness request={request} workspaceId={WS} boardId={BOARD} sessionGeneration={1} enabled revision="r2" />);
      await vi.advanceTimersByTimeAsync(RISK_REFRESH_INTERVAL_MS);
    });
    expect(requestMock).toHaveBeenCalledTimes(2);
    expect(latest.size).toBe(0);
  });
});
