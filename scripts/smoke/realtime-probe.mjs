#!/usr/bin/env node
// DevFlow realtime smoke probe: board sync, per-user notifications and streaming chat.
// Invoked by smoke-test.sh with a context JSON file containing two users' access tokens.
// Exits non-zero on the first failed check.
//
// The context may also name what differs between the monolith and the split stack:
//   connectTo      address for the API host only, like curl --resolve
//   chat           false skips the chat check
//   chatOffline    the stack has no AI provider key: the END frame must say that the answer is an offline one
//   bRefreshToken  signs user B out at the end and expects B's socket to close, while A's stays open
// For a self-signed certificate set NODE_EXTRA_CA_CERTS. Certificates are always verified.

import dns from 'node:dns';
import fs from 'node:fs';

const contextPath = process.argv[2];
if (!contextPath) {
  console.error('usage: realtime-probe.mjs <context.json>');
  process.exit(2);
}
const ctx = JSON.parse(fs.readFileSync(contextPath, 'utf8'));
const api = ctx.api.replace(/\/$/, '');
const wsUrl = api.replace(/^http/, 'ws') + '/ws';
// Asks for a keepalive in both directions: the split gateway refuses a client that announces none.
const HEARTBEAT_MS = 10000;
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

if (typeof WebSocket !== 'function') {
  console.error('FAIL G11-01 Node.js WebSocket global is unavailable (need Node.js 22+)');
  process.exit(1);
}

if (ctx.connectTo) {
  const apiHost = new URL(api).hostname;
  const lookup = dns.lookup;
  dns.lookup = (host, options, callback) =>
    lookup(host === apiHost ? ctx.connectTo : host, options, callback);
}

function frame(command, headers = {}, body = '') {
  const head = Object.entries(headers).map(([k, v]) => `${k}:${v}`).join('\n');
  return `${command}\n${head}\n\n${body}\0`;
}

class StompClient {
  constructor(jwt, label) {
    this.jwt = jwt;
    this.label = label;
    this.ws = null;
    this.frames = [];
    this.waiters = [];
    this.closed = new Promise((resolve) => { this.reportClose = resolve; });
  }

  connect() {
    return new Promise((resolve, reject) => {
      const ws = new WebSocket(wsUrl);
      this.ws = ws;
      const timer = setTimeout(() => reject(new Error(`${this.label}: CONNECT timeout`)), 8000);
      ws.onopen = () => ws.send(frame('CONNECT', {
        'accept-version': '1.2',
        host: 'localhost',
        'heart-beat': `${HEARTBEAT_MS},${HEARTBEAT_MS}`,
        Authorization: `Bearer ${this.jwt}`,
      }));
      ws.onerror = () => { clearTimeout(timer); reject(new Error(`${this.label}: WebSocket error`)); };
      ws.onclose = (event) => {
        clearTimeout(timer);
        clearInterval(this.keepalive);
        this.reportClose(event.code);
        reject(new Error(`${this.label}: socket closed before CONNECTED (${event.code})`));
      };
      ws.onmessage = (event) => {
        for (const raw of String(event.data).split('\0')) {
          const clean = raw.replace(/^\n+/, '');
          if (!clean.trim()) continue;
          const split = clean.indexOf('\n\n');
          if (split === -1) continue;
          const lines = clean.slice(0, split).split('\n');
          const command = lines.shift();
          const headers = {};
          for (const line of lines) {
            const i = line.indexOf(':');
            if (i > 0) headers[line.slice(0, i)] = line.slice(i + 1);
          }
          const parsed = { command, headers, body: clean.slice(split + 2) };
          if (command === 'CONNECTED') {
            clearTimeout(timer);
            this.keepalive = setInterval(() => ws.send('\n'), HEARTBEAT_MS * 0.8);
            resolve();
            continue;
          }
          if (command === 'ERROR') {
            clearTimeout(timer);
            reject(new Error(`${this.label}: STOMP ERROR ${headers.message ?? ''} ${parsed.body}`));
            continue;
          }
          const waiter = this.waiters.shift();
          if (waiter) waiter(parsed); else this.frames.push(parsed);
        }
      };
    });
  }

  subscribe(id, destination) {
    this.ws.send(frame('SUBSCRIBE', { id, destination }));
  }

  send(destination, body) {
    this.ws.send(frame('SEND', { destination, 'content-type': 'application/json' }, JSON.stringify(body)));
  }

  async message(timeoutMs = 10000) {
    const deadline = Date.now() + timeoutMs;
    while (Date.now() < deadline) {
      const next = this.frames.length
        ? Promise.resolve(this.frames.shift())
        : new Promise((resolve) => this.waiters.push(resolve));
      const candidate = await Promise.race([
        next,
        sleep(Math.max(1, deadline - Date.now())).then(() => null),
      ]);
      if (candidate && candidate.command === 'MESSAGE' && candidate.body) return candidate;
    }
    throw new Error(`${this.label}: no MESSAGE frame within ${timeoutMs}ms`);
  }

  close() {
    clearInterval(this.keepalive);
    try { this.ws?.close(); } catch { /* already closed */ }
  }
}

async function apiCall(method, path, token, body) {
  const response = await fetch(`${api}${path}`, {
    method,
    headers: { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json' },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  const text = await response.text();
  let parsed = null;
  try { parsed = text ? JSON.parse(text) : null; } catch { /* non-JSON error body */ }
  return { status: response.status, body: parsed };
}

function check(id, description, condition, detail = '') {
  if (condition) {
    console.log(`  \x1b[32mPASS\x1b[0m ${id} ${description}`);
    return true;
  }
  console.log(`  \x1b[31mFAIL\x1b[0m ${id} ${description}${detail ? ` — ${detail}` : ''}`);
  return false;
}

const a = new StompClient(ctx.aToken, 'user A');
const b = new StompClient(ctx.bToken, 'user B');
let ok = true;
try {
  await Promise.all([a.connect(), b.connect()]);
  ok = check('G11-03', 'STOMP CONNECT authenticates both users', true) && ok;

  a.subscribe('smoke-board', `/topic/boards/${ctx.boardId}`);
  await sleep(1000);
  const created = await apiCall('POST', `/api/v1/columns/${ctx.columnId}/tasks`, ctx.bToken, {
    title: `Realtime board probe ${Date.now()}`,
    priority: 'LOW',
  });
  ok = check('G11-04', 'member creates a task for the board probe', created.status === 201,
    `HTTP ${created.status}`) && ok;
  const boardFrame = await a.message();
  const boardEvent = JSON.parse(boardFrame.body);
  ok = check('G11-05', 'board topic broadcasts the mutation',
    boardEvent.boardId === ctx.boardId && typeof boardEvent.type === 'string') && ok;

  b.subscribe('smoke-notifications', '/user/queue/notifications');
  await sleep(1000);
  const assigned = await apiCall('POST', `/api/v1/columns/${ctx.columnId}/tasks`, ctx.aToken, {
    title: `Realtime notification probe ${Date.now()}`,
    priority: 'LOW',
    assigneeId: ctx.bUserId,
  });
  ok = check('G11-06', 'task creation with an assignee succeeds', assigned.status === 201,
    `HTTP ${assigned.status}`) && ok;
  const notification = JSON.parse((await b.message(20000)).body);
  // The monolith notifies about the created task, the split service about the assignment.
  ok = check('G11-07', 'assignee receives /user/queue/notifications',
    ['task.created', 'TASK_ASSIGNED'].includes(notification.type) && notification.title === 'Task assigned'
      && notification.referenceId === assigned.body.id) && ok;
  await sleep(1500);
  const repeated = b.frames.filter((next) => next.body && JSON.parse(next.body).id === notification.id);
  ok = check('G11-17', 'the inbox item arrives once', repeated.length === 0, `${repeated.length} repeated`) && ok;

  if (ctx.chat !== false) await probeChat();
  if (ctx.bRefreshToken) await probeSignOut();
} catch (error) {
  console.log(`  \x1b[31mFAIL\x1b[0m G11-01 realtime probe — ${error.message}`);
  ok = false;
} finally {
  a.close();
  b.close();
}
process.exit(ok ? 0 : 1);

async function probeChat() {
  a.subscribe('smoke-chat', '/user/queue/chat');
  await sleep(400);
  const conversationId = globalThis.crypto.randomUUID();
  a.send('/app/chat', {
    conversationId,
    workspaceId: ctx.workspaceId,
    message: 'How many tasks are on this board?',
  });
  const chunks = [];
  let ended = false;
  let offline = false;
  const deadline = Date.now() + 20000;
  while (!ended && Date.now() < deadline) {
    const frame = await a.message(10000);
    const message = JSON.parse(frame.body);
    if (message.conversationId !== conversationId) continue;
    if (message.type === 'ERROR') throw new Error(`chat error: ${JSON.stringify(message)}`);
    if (message.type === 'CHUNK') chunks.push(message.content);
    if (message.type === 'END') {
      ended = true;
      offline = message.metadata?.offline === true;
    }
  }
  ok = check('G11-08', 'chat streams CHUNK frames and terminates with END',
    ended && chunks.length > 0 && chunks.join('').trim().length > 0,
    `chunks=${chunks.length}`) && ok;
  if (ctx.chatOffline) ok = check('G11-21', 'the chat answer is labelled offline', offline) && ok;
}

async function probeSignOut() {
  const signedOut = await apiCall('POST', '/api/v1/auth/logout', ctx.bToken, { refreshToken: ctx.bRefreshToken });
  const started = Date.now();
  ok = check('G11-18', 'user B signs out', signedOut.status === 204, `HTTP ${signedOut.status}`) && ok;
  // The gateway asks Auth about every quiet socket each 5 seconds, and one answer may take 2 more.
  const code = await Promise.race([b.closed, sleep(10000).then(() => null)]);
  ok = check('G11-19', 'the socket of the ended session closes', code === 1008,
    code === null ? 'still open' : `code ${code}`) && ok;
  console.log(`       closed after ${Date.now() - started} ms`);
  ok = check('G11-20', 'the other session keeps its socket', a.ws.readyState === WebSocket.OPEN) && ok;
}
