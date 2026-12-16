#!/usr/bin/env node
// DevFlow MCP smoke probe: opens the authenticated SSE stream, completes the MCP
// initialize handshake, lists tools and calls getMyTasks + queryProject.
// Invoked by smoke-test.sh with a context JSON file containing the PAT and workspace id.

import fs from 'node:fs';

const contextPath = process.argv[2];
if (!contextPath) {
  console.error('usage: mcp-probe.mjs <context.json>');
  process.exit(2);
}
const ctx = JSON.parse(fs.readFileSync(contextPath, 'utf8'));
const api = ctx.api.replace(/\/$/, '');
const controller = new AbortController();

function check(id, description, condition, detail = '') {
  if (condition) {
    console.log(`  \x1b[32mPASS\x1b[0m ${id} ${description}`);
    return true;
  }
  console.log(`  \x1b[31mFAIL\x1b[0m ${id} ${description}${detail ? ` — ${detail}` : ''}`);
  return false;
}

let ok = true;
let reader;
try {
  const response = await fetch(`${api}/sse`, {
    headers: { Authorization: `Bearer ${ctx.pat}`, Accept: 'text/event-stream' },
    signal: controller.signal,
  });
  ok = check('G11-09', 'MCP SSE accepts the personal access token', response.status === 200,
    `HTTP ${response.status}`) && ok;
  if (response.status !== 200) throw new Error(`SSE refused with HTTP ${response.status}`);
  if (!String(response.headers.get('content-type')).includes('text/event-stream')) {
    throw new Error(`unexpected SSE content type ${response.headers.get('content-type')}`);
  }

  reader = response.body.getReader();
  const decoder = new TextDecoder();
  const events = [];
  const waiters = [];
  let buffer = '';
  (async () => {
    try {
      while (true) {
        const { value, done } = await reader.read();
        if (done) break;
        buffer += decoder.decode(value, { stream: true });
        let index;
        while ((index = buffer.indexOf('\n\n')) !== -1) {
          const block = buffer.slice(0, index);
          buffer = buffer.slice(index + 2);
          let event = 'message';
          const data = [];
          for (const line of block.split('\n')) {
            if (line.startsWith('event:')) event = line.slice(6).trim();
            else if (line.startsWith('data:')) data.push(line.slice(5).trim());
          }
          if (data.length === 0) continue;
          const parsed = { event, data: data.join('\n') };
          const waiter = waiters.shift();
          if (waiter) waiter(parsed); else events.push(parsed);
        }
      }
    } catch { /* aborted or closed */ }
  })();

  const nextEvent = (timeoutMs = 10000) => {
    if (events.length) return Promise.resolve(events.shift());
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => reject(new Error('SSE event timeout')), timeoutMs);
      waiters.push((event) => { clearTimeout(timer); resolve(event); });
    });
  };

  const endpoint = await nextEvent();
  ok = check('G11-10', 'server announces the MCP message endpoint',
    endpoint.event === 'endpoint' && endpoint.data.startsWith('/mcp/message?sessionId='),
    `${endpoint.event} ${endpoint.data}`) && ok;
  const messagePath = endpoint.data;

  let nextId = 1;
  const rpc = async (method, params) => {
    const id = nextId++;
    const post = await fetch(`${api}${messagePath}`, {
      method: 'POST',
      headers: { Authorization: `Bearer ${ctx.pat}`, 'Content-Type': 'application/json' },
      body: JSON.stringify({ jsonrpc: '2.0', id, method, params }),
    });
    if (post.status !== 200) throw new Error(`${method} POST returned HTTP ${post.status}`);
    while (true) {
      const event = await nextEvent();
      const message = JSON.parse(event.data);
      if (message.id === id) return message;
    }
  };

  const initialize = await rpc('initialize', {
    protocolVersion: '2024-11-05',
    capabilities: {},
    clientInfo: { name: 'devflow-smoke', version: '1' },
  });
  ok = check('G11-11', 'initialize returns the DevFlow server identity',
    initialize?.result?.serverInfo?.name === 'devflow',
    JSON.stringify(initialize?.result?.serverInfo)) && ok;

  const initialized = await fetch(`${api}${messagePath}`, {
    method: 'POST',
    headers: { Authorization: `Bearer ${ctx.pat}`, 'Content-Type': 'application/json' },
    body: JSON.stringify({ jsonrpc: '2.0', method: 'notifications/initialized' }),
  });
  ok = check('G11-12', 'notifications/initialized is accepted', initialized.status === 200,
    `HTTP ${initialized.status}`) && ok;

  const tools = await rpc('tools/list', {});
  const names = (tools?.result?.tools ?? []).map((tool) => tool.name).sort();
  const expected = ['getMyTasks', 'lookupCiFailure', 'lookupTaskFailure', 'queryProject'];
  ok = check('G11-13', 'tools/list exposes the four MCP tools',
    JSON.stringify(names) === JSON.stringify(expected), names.join(',')) && ok;

  const myTasks = await rpc('tools/call', { name: 'getMyTasks', arguments: { workspaceId: ctx.workspaceId } });
  const myTasksText = myTasks?.result?.content?.[0]?.text ?? '';
  ok = check('G11-14', 'getMyTasks returns a non-empty answer',
    !myTasks?.result?.isError && myTasksText.trim().length > 0,
    myTasksText.slice(0, 120)) && ok;

  const answer = await rpc('tools/call', {
    name: 'queryProject',
    arguments: { projectId: ctx.workspaceId, question: 'How many tasks are on this board?' },
  });
  const answerText = answer?.result?.content?.[0]?.text ?? '';
  ok = check('G11-15', 'queryProject returns a grounded answer',
    !answer?.result?.isError && answerText.trim().length > 0,
    answerText.slice(0, 120)) && ok;

  const forbidden = await rpc('tools/call', {
    name: 'queryProject',
    arguments: { projectId: '00000000-0000-0000-0000-000000000000', question: 'Anything?' },
  });
  const forbiddenText = forbidden?.result?.content?.[0]?.text ?? '';
  ok = check('G11-16', 'queryProject rejects a workspace the token cannot see',
    forbidden?.result?.isError === true && forbiddenText.startsWith('FORBIDDEN'),
    forbiddenText.slice(0, 120)) && ok;
} catch (error) {
  console.log(`  \x1b[31mFAIL\x1b[0m G11-09 MCP probe — ${error.message}`);
  ok = false;
} finally {
  try { controller.abort(); } catch { /* already aborted */ }
  try { await reader?.cancel(); } catch { /* already closed */ }
}
process.exit(ok ? 0 : 1);