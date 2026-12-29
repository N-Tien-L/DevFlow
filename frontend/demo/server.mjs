import { createServer } from 'node:http';
import { readFile } from 'node:fs/promises';
import { extname } from 'node:path';
import { WebSocketServer } from 'ws';
import { createDemo, user, boardId, workspaceId } from './fixtures.mjs';

const port = Number(process.env.DEMO_PORT || 4179);
const host = '127.0.0.1:' + port;
const origin = 'http://' + host;
const api = createDemo();
const dist = new URL('../dist/', import.meta.url);
const types = { '.js': 'text/javascript', '.css': 'text/css', '.svg': 'image/svg+xml', '.woff2': 'font/woff2' };
const loadShell = async () =>
  (await readFile(new URL('index.html', dist), 'utf8'))
    .replace('<title>DevFlow', '<title>Demo · DevFlow')
    .replace(
      '</head>',
      `<script>
 const sessionKey='devflow.session.v1';
 if(/^\\/(boards|workspaces|my-tasks|notifications|account)(\\/|$)/.test(location.pathname)){
 sessionStorage.setItem(sessionKey,JSON.stringify({user:${JSON.stringify(user)},accessToken:'sample.'+btoa(JSON.stringify({exp:Date.now()/1000+86400}))+'.demo',refreshToken:'demo'}))
 }else sessionStorage.removeItem(sessionKey)
 </script></head>`,
    )
    .replace(
      '<body>',
      '<body><div style="background:#42261e;color:#fff;font:12px/24px system-ui;text-align:center">Demo · Dữ liệu mẫu tạm thời · <a style="color:inherit" href="/boards/b-1">Mở bảng</a></div>',
    );

const server = createServer(async (req, res) => {
  const reply = (status, body, type = 'application/json') => {
    res.writeHead(status, {
      'Content-Type': type,
      'Cache-Control': 'no-store',
      'Referrer-Policy': 'no-referrer',
      'X-Content-Type-Options': 'nosniff',
      'X-Frame-Options': 'DENY',
    });
    res.end(body);
  };
  if (req.headers.host !== host || (req.headers.origin && req.headers.origin !== origin)) return reply(403);
  try {
    const { pathname, searchParams } = new URL(req.url, origin);
    if (pathname.startsWith('/workspaces/w-1/')) {
      res.writeHead(302, { Location: pathname.replace('/workspaces/w-1/', '/workspaces/' + workspaceId + '/') });
      return res.end();
    }
    if (pathname === '/' || /^\/boards\/b-1(\/|$)/.test(pathname)) {
      const target =
        pathname === '/' ? '/boards/' + boardId : pathname.replace('/boards/b-1', '/boards/' + boardId);
      res.writeHead(302, { Location: target });
      return res.end();
    }
    if (pathname.startsWith('/api/')) {
      let body = '';
      if (req.method !== 'GET' && req.headers.origin !== origin) return reply(403);
      for await (const chunk of req) {
        body += chunk;
        if (body.length > 65536) return reply(413);
      }
      const value = pathname.startsWith('/api/v1/')
        ? api(req.method, pathname.slice(8), Object.fromEntries(searchParams), body ? JSON.parse(body) : {})
        : undefined;
      if (value === undefined)
        return reply(
          501,
          JSON.stringify({
            status: 501,
            title: 'Bản demo',
            detail: 'Thao tác này cần kết nối với máy chủ DevFlow.',
          }),
          'application/problem+json',
        );
      return reply(200, JSON.stringify(value));
    }
    if (req.method !== 'GET') return reply(405);
    if (/^\/(?:(?:assets|fonts)\/)?[a-zA-Z0-9_-]+\.(?:js|css|svg|woff2)$/.test(pathname)) {
      const content = await readFile(new URL(pathname.slice(1), dist));
      return reply(200, content, types[extname(pathname)]);
    }
    return reply(200, await loadShell(), 'text/html; charset=utf-8');
  } catch {
    return reply(400);
  }
});

// Local STOMP fixture. No message leaves the process.
const sockets = new WebSocketServer({
  server,
  path: '/ws',
  maxPayload: 16384,
  verifyClient: (info) => info.origin === origin && info.req.headers.host === host,
});
sockets.on('connection', (socket) => {
  let subscription;
  socket.on('error', () => socket.terminate());
  socket.on('message', (bytes) => {
    const [headers, body] = bytes.toString().replace(/\0$/, '').split('\n\n');
    if (headers.startsWith('CONNECT\n')) socket.send('CONNECTED\nversion:1.2\nheart-beat:0,0\n\n\0');
    if (headers.startsWith('SUBSCRIBE\n') && headers.includes('destination:/user/queue/chat'))
      subscription = headers.match(/^id:([\w-]+)$/m)?.[1];
    if (headers.startsWith('DISCONNECT')) return socket.close();
    if (!subscription || !headers.startsWith('SEND\n') || !/^destination:\/app\/chat$/m.test(headers)) return;
    try {
      const { conversationId, message } = JSON.parse(body);
      const progress = api('GET', 'boards/b-1/progress', {});
      const content =
        '**Dữ liệu mẫu** · ' +
        progress.doneTasks +
        '/' +
        progress.totalTasks +
        ' công việc đã hoàn thành, ' +
        progress.overdueTasks +
        ' việc quá hạn.';
      const frames = [{ type: 'CHUNK', content }];
      if (/chia|tạo|đề xuất/i.test(message))
        frames.push({
          type: 'TASK_PROPOSAL',
          content: '',
          metadata: {
            proposals: [
              {
                title: 'Kiểm thử giao dịch hoàn tiền',
                description: 'Xác nhận số dư trước và sau khi hoàn tiền.',
                checklist: ['Tạo giao dịch', 'Xác minh số dư'],
              },
            ],
          },
        });
      frames.push({ type: 'END', content: '' });
      frames.forEach((frame, seq) =>
        socket.send(
          'MESSAGE\nsubscription:' +
            subscription +
            '\ndestination:/user/queue/chat\nmessage-id:' +
            crypto.randomUUID() +
            '\n\n' +
            JSON.stringify({ conversationId, seq, ...frame }) +
            '\0',
        ),
      );
    } catch {
      socket.close(1007);
    }
  });
});
server.listen(port, '127.0.0.1', () => console.log('Demo: ' + origin + '/boards/b-1'));
