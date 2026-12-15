import { useEffect, useRef, useState, type FormEvent } from 'react';
import {
  createPersonalAccessToken,
  listPersonalAccessTokens,
  revokePersonalAccessToken,
} from '../../api/authApi';
import { useAuth } from '../../auth/AuthProvider';
import { personalAccessTokenErrorMessage } from '../../auth/authErrorMessage';
import type { CreatedPersonalAccessTokenResponse, PersonalAccessTokenSummary } from '../../types/auth';
import { FormAlert } from '../auth/FormControls';

export function PersonalAccessTokenSection() {
  const { user } = useAuth();
  return <PersonalAccessTokenManager key={user?.id ?? 'signed-out'} />;
}

function PersonalAccessTokenManager() {
  const { request } = useAuth();
  const [tokens, setTokens] = useState<PersonalAccessTokenSummary[]>([]);
  const [name, setName] = useState('');
  const [expiry, setExpiry] = useState('30');
  const [created, setCreated] = useState<CreatedPersonalAccessTokenResponse | null>(null);
  const [copyState, setCopyState] = useState<'idle' | 'success' | 'failure'>('idle');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [revokeId, setRevokeId] = useState<string | null>(null);
  const [revokeError, setRevokeError] = useState<string | null>(null);
  const revokeDialogRef = useRef<HTMLDialogElement>(null);
  const active = useRef(true);
  const pendingRequests = useRef(new Set<AbortController>());

  function beginRequest() {
    const controller = new AbortController();
    pendingRequests.current.add(controller);
    return controller;
  }

  function endRequest(controller: AbortController) {
    pendingRequests.current.delete(controller);
  }

  function isCurrent(controller: AbortController) {
    return active.current && !controller.signal.aborted;
  }

  useEffect(() => {
    active.current = true;
    const pending = pendingRequests.current;
    const controller = beginRequest();
    listPersonalAccessTokens(request, controller.signal).then((result) => {
      if (isCurrent(controller)) setTokens(result);
    }).catch((reason) => {
      if (isCurrent(controller)) setError(personalAccessTokenErrorMessage(reason, 'Không tải được personal access token.'));
    }).finally(() => {
      endRequest(controller);
    });
    return () => {
      active.current = false;
      for (const requestController of pending) requestController.abort();
      pending.clear();
    };
  }, [request]);

  useEffect(() => {
    if (revokeId) revokeDialogRef.current?.showModal();
  }, [revokeId]);

  async function reload(signal?: AbortSignal) {
    const result = await listPersonalAccessTokens(request, signal);
    if (active.current && !signal?.aborted) setTokens(result);
  }

  async function create(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setBusy(true);
    setError(null);
    setCopyState('idle');
    const controller = beginRequest();
    try {
      const expiresInDays = expiry === 'never' ? null : Number(expiry);
      const result = await createPersonalAccessToken(request, name, expiresInDays, controller.signal);
      if (!isCurrent(controller)) return;
      setCreated(result);
      setName('');
      try {
        await reload(controller.signal);
      } catch {
        if (isCurrent(controller)) {
          setError('Token đã được tạo, nhưng không thể tải lại danh sách token. Bí mật vẫn hiển thị bên dưới.');
        }
      }
    } catch (reason) {
      if (isCurrent(controller)) setError(personalAccessTokenErrorMessage(reason, 'Không tạo được personal access token.'));
    } finally {
      endRequest(controller);
      if (isCurrent(controller)) setBusy(false);
    }
  }

  async function copy(text: string) {
    try {
      await navigator.clipboard.writeText(text);
      setCopyState('success');
    } catch {
      setCopyState('failure');
    }
  }

  function dismissSecret() {
    setCreated(null);
    setCopyState('idle');
  }

  async function revoke() {
    if (!revokeId || busy) return;
    setBusy(true);
    setError(null);
    setRevokeError(null);
    const controller = beginRequest();
    try {
      await revokePersonalAccessToken(request, revokeId, controller.signal);
      if (!isCurrent(controller)) return;
      revokeDialogRef.current?.close();
      setRevokeId(null);
      try {
        await reload(controller.signal);
      } catch (reason) {
        if (isCurrent(controller)) {
          setError(personalAccessTokenErrorMessage(reason, 'Token đã được thu hồi nhưng không thể tải lại danh sách.'));
        }
      }
    } catch (reason) {
      if (isCurrent(controller)) setRevokeError(personalAccessTokenErrorMessage(reason, 'Không thu hồi được token.'));
    } finally {
      endRequest(controller);
      if (isCurrent(controller)) setBusy(false);
    }
  }

  const snippet = created ? JSON.stringify({
    mcpServers: {
      devflow: {
        url: `${window.location.origin}/sse`,
        headers: { Authorization: `Bearer ${created.token}` },
      },
    },
  }, null, 2) : '';

  return (
    <section aria-labelledby="pat-heading" className="rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)] p-4">
      <h2 id="pat-heading" className="text-base font-bold text-[var(--df-ink)]">Personal access token (MCP)</h2>
      <p className="mt-1 text-sm text-slate-600 dark:text-slate-400">Token chỉ hiển thị một lần sau khi tạo. Không lưu token trong mã nguồn hoặc tệp <code>.mcp.json</code> đã commit.</p>
      {error && <div className="mt-3"><FormAlert tone="error">{error}</FormAlert></div>}

      <form onSubmit={create} className="mt-3 grid items-end gap-3 sm:grid-cols-[minmax(0,1fr)_minmax(0,9rem)_auto]">
        <label className="min-w-0 text-sm font-semibold">
          Tên token
          <input value={name} onChange={(event) => setName(event.target.value)} required maxLength={100} placeholder="Tên token"
            className="mt-1 min-h-11 w-full rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] px-3 text-base focus-visible:outline-2 focus-visible:outline-indigo-500 sm:text-sm" />
        </label>
        <label className="min-w-0 text-sm font-semibold">
          Thời hạn
          <select value={expiry} onChange={(event) => setExpiry(event.target.value)} className="mt-1 min-h-11 w-full rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] px-3 text-sm">
            <option value="30">30 ngày</option><option value="90">90 ngày</option><option value="365">365 ngày</option><option value="never">Không hết hạn</option>
          </select>
        </label>
        <button disabled={busy} className="min-h-11 rounded-lg bg-indigo-600 px-4 text-sm font-semibold text-white hover:bg-indigo-700 disabled:opacity-60">Tạo token</button>
      </form>

      {created && (
        <div className="mt-4 space-y-3 rounded-xl border border-amber-300 bg-amber-50 p-3 dark:border-amber-500/40 dark:bg-amber-500/10">
          <p className="text-sm font-bold">Đây là lần duy nhất token được hiển thị.</p>
          <code className="block select-all break-all rounded-lg bg-white px-3 py-2 text-xs dark:bg-slate-950">{created.token}</code>
          <div className="flex flex-wrap gap-2">
            <button type="button" onClick={() => copy(created.token)} className="min-h-9 rounded-lg border px-3 text-xs font-semibold">Sao chép token</button>
            <button type="button" onClick={() => copy(snippet)} className="min-h-9 rounded-lg border px-3 text-xs font-semibold">Sao chép MCP snippet</button>
            <button type="button" onClick={dismissSecret} className="min-h-9 rounded-lg border px-3 text-xs font-semibold">Đóng</button>
          </div>
          {copyState === 'success' && <p role="status" className="text-xs text-emerald-700 dark:text-emerald-300">Đã sao chép.</p>}
          {copyState === 'failure' && <p role="alert" className="text-xs text-rose-700 dark:text-rose-300">Không sao chép được. Hãy sao chép thủ công.</p>}
          <pre className="max-h-48 overflow-auto rounded-lg bg-slate-950 p-3 text-xs text-slate-100"><code>{snippet}</code></pre>
        </div>
      )}

      <ul className="mt-4 space-y-2">
        {tokens.map((token) => (
          <li key={token.id} className="flex flex-wrap items-center gap-3 rounded-xl border border-slate-200 p-3 text-sm dark:border-slate-800">
            <div className="min-w-0 flex-1">
              <p className="font-semibold [overflow-wrap:anywhere]">{token.name}</p>
              <p className="mt-1 text-xs leading-5 text-[var(--df-ink-muted)] [overflow-wrap:anywhere]"><code>{token.tokenPrefix}</code> • Tạo {new Date(token.createdAt).toLocaleDateString('vi-VN')} • {token.expired ? 'Đã hết hạn' : token.expiresAt ? `Hết hạn ${new Date(token.expiresAt).toLocaleDateString('vi-VN')}` : 'Không hết hạn'} • Lần dùng {token.lastUsedAt ? new Date(token.lastUsedAt).toLocaleString('vi-VN') : 'chưa có'}</p>
            </div>
            <button type="button" onClick={() => { setRevokeError(null); setRevokeId(token.id); }} disabled={busy} className="min-h-9 rounded-lg border border-rose-300 px-3 text-xs font-semibold text-rose-700 dark:border-rose-500/40 dark:text-rose-300">Thu hồi</button>
          </li>
        ))}
      </ul>

      {revokeId && (
        <dialog aria-labelledby="pat-revoke-heading" aria-describedby="pat-revoke-description" ref={revokeDialogRef} onCancel={(event) => { event.preventDefault(); if (!busy) { revokeDialogRef.current?.close(); setRevokeId(null); setRevokeError(null); } }} className="devflow-dialog m-auto w-[calc(100vw-24px)] max-w-md rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)] p-5 text-[var(--df-ink)]">
          <h3 id="pat-revoke-heading" className="font-bold">Thu hồi personal access token?</h3>
          <p id="pat-revoke-description" className="mt-2 text-sm leading-6 text-[var(--df-ink-secondary)] [overflow-wrap:anywhere]">
            Các ứng dụng đang dùng token <strong>{tokens.find((item) => item.id === revokeId)?.name}</strong> sẽ mất quyền truy cập MCP.
          </p>
          {revokeError && <div role="alert" className="mt-3"><FormAlert tone="error">{revokeError}</FormAlert></div>}
          <div className="mt-4 flex justify-end gap-2">
            <button type="button" onClick={() => { revokeDialogRef.current?.close(); setRevokeId(null); setRevokeError(null); }} disabled={busy} className="min-h-10 rounded-lg border border-[var(--df-border)] px-4 text-sm">Huỷ</button>
            <button type="button" onClick={revoke} disabled={busy} className="min-h-10 rounded-lg bg-rose-700 px-4 text-sm font-semibold text-white disabled:opacity-60">Thu hồi</button>
          </div>
        </dialog>
      )}
    </section>
  );
}
