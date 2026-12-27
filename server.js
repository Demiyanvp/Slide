// Слайд — сервер пульта презентаций.
// Доска открывает /board, телефон сканирует QR-код и открывает /remote?t=...
// Зависимостей, кроме пакета qrcode, нет.

const http = require('http');
const fs = require('fs');
const path = require('path');
const os = require('os');
const crypto = require('crypto');
const QRCode = require('qrcode');

const PORT = Number(process.env.PORT) || 3000;
// Короткий секретный ключ: без него никто посторонний не управляет слайдами.
const TOKEN = process.env.SLIDE_TOKEN || crypto.randomBytes(3).toString('hex');
const PUBLIC_DIR = path.join(__dirname, 'public');
const SLIDES_FILE = path.join(__dirname, 'slides.json');

const TYPES = {
  '.html': 'text/html; charset=utf-8',
  '.js': 'text/javascript; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.webm': 'video/webm',
  '.png': 'image/png',
  '.jpg': 'image/jpeg',
  '.svg': 'image/svg+xml',
};

function loadSlides() {
  try {
    const arr = JSON.parse(fs.readFileSync(SLIDES_FILE, 'utf8'));
    if (Array.isArray(arr) && arr.length) return arr;
    console.warn('slides.json пустой — используется заглушка');
  } catch (e) {
    console.warn('Не удалось прочитать slides.json:', e.message);
  }
  return [{ title: 'Слайд 1', text: 'Добавьте слайды в файл slides.json' }];
}

const slides = loadSlides();
let index = 0;
const boards = new Set();
const remotes = new Set();

function lanIp() {
  const nets = os.networkInterfaces();
  for (const name of Object.keys(nets)) {
    for (const n of nets[name] || []) {
      if (n.family === 'IPv4' && !n.internal) return n.address;
    }
  }
  return 'localhost';
}

const BASE_URL = process.env.PUBLIC_URL || `http://${lanIp()}:${PORT}`;
const REMOTE_URL = `${BASE_URL}/remote?t=${TOKEN}`;

function snapshot() {
  return { index, total: slides.length, boards: boards.size, remotes: remotes.size };
}

function broadcast(event, data) {
  const msg = `event: ${event}\ndata: ${JSON.stringify(data)}\n\n`;
  for (const res of [...boards, ...remotes]) res.write(msg);
}

function sendJson(res, code, body) {
  res.writeHead(code, { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store' });
  res.end(JSON.stringify(body));
}

function isLoopback(req) {
  const a = req.socket.remoteAddress;
  return a === '127.0.0.1' || a === '::1' || a === '::ffff:127.0.0.1';
}

function readBody(req) {
  return new Promise((resolve, reject) => {
    let data = '';
    req.on('data', (chunk) => {
      data += chunk;
      if (data.length > 1e4) { reject(new Error('too big')); req.destroy(); }
    });
    req.on('end', () => {
      try { resolve(data ? JSON.parse(data) : {}); } catch (e) { reject(e); }
    });
    req.on('error', reject);
  });
}

function setIndex(i) {
  index = Math.max(0, Math.min(slides.length - 1, i));
  broadcast('state', snapshot());
}

function serveStatic(res, file) {
  const full = path.join(PUBLIC_DIR, path.normalize(file).replace(/^([/\\])+/, ''));
  if (!full.startsWith(PUBLIC_DIR + path.sep)) { res.writeHead(403); return res.end(); }
  fs.readFile(full, (err, buf) => {
    if (err) { res.writeHead(404); return res.end('Не найдено'); }
    res.writeHead(200, { 'Content-Type': TYPES[path.extname(full)] || 'application/octet-stream', 'Cache-Control': 'no-cache' });
    res.end(buf);
  });
}

const server = http.createServer(async (req, res) => {
  const url = new URL(req.url, 'http://x');
  const p = url.pathname;

  try {
    // Страницы
    if (req.method === 'GET' && (p === '/' || p === '/board')) return serveStatic(res, 'board.html');
    if (req.method === 'GET' && p === '/remote') return serveStatic(res, 'remote.html');

    // Событийный поток (SSE): доска и пульт получают состояние в реальном времени
    if (req.method === 'GET' && p === '/events') {
      const role = url.searchParams.get('role');
      if (role === 'remote' && url.searchParams.get('t') !== TOKEN) return sendJson(res, 403, { error: 'bad token' });
      if (role !== 'remote' && role !== 'board') return sendJson(res, 400, { error: 'bad role' });

      res.writeHead(200, { 'Content-Type': 'text/event-stream', 'Cache-Control': 'no-cache', Connection: 'keep-alive' });
      res.write('retry: 2000\n\n');
      const set = role === 'remote' ? remotes : boards;
      set.add(res);
      res.write(`event: state\ndata: ${JSON.stringify(snapshot())}\n\n`);
      broadcast('state', snapshot());
      req.on('close', () => {
        set.delete(res);
        broadcast('state', snapshot());
      });
      return;
    }

    // Список слайдов для доски
    if (req.method === 'GET' && p === '/api/slides') return sendJson(res, 200, slides);

    // Настройки: токен отдаём только самой доске (с локального адреса)
    if (req.method === 'GET' && p === '/api/config') {
      return sendJson(res, 200, {
        remoteUrl: REMOTE_URL,
        token: isLoopback(req) ? TOKEN : null,
      });
    }

    // QR-код со ссылкой на пульт
    if (req.method === 'GET' && p === '/api/qr') {
      const svg = await QRCode.toString(REMOTE_URL, { type: 'svg', margin: 1, errorCorrectionLevel: 'M' });
      res.writeHead(200, { 'Content-Type': 'image/svg+xml', 'Cache-Control': 'no-store' });
      return res.end(svg);
    }

    // Команды переключения слайдов
    if (req.method === 'POST' && p === '/api/nav') {
      if (req.headers['x-token'] !== TOKEN) return sendJson(res, 403, { error: 'bad token' });
      const body = await readBody(req);
      if (typeof body.index === 'number') setIndex(body.index);
      else if (body.dir === 1 || body.dir === -1) setIndex(index + body.dir);
      else return sendJson(res, 400, { error: 'need dir or index' });
      return sendJson(res, 200, snapshot());
    }

    // Статика (board.js, remote.js, keepalive.webm …)
    if (req.method === 'GET' && p.startsWith('/static/')) return serveStatic(res, p.slice('/static/'.length));

    res.writeHead(404);
    res.end('Не найдено');
  } catch (e) {
    sendJson(res, 400, { error: e.message });
  }
});

// Пинг, чтобы соединения SSE не рвались прокси-серверами
setInterval(() => {
  for (const res of [...boards, ...remotes]) res.write(': ping\n\n');
}, 15000).unref();

server.listen(PORT, '0.0.0.0', () => {
  console.log('\n  Слайд запущен\n');
  console.log(`  Доска:   http://localhost:${PORT}/board`);
  console.log(`  Пульт:   ${REMOTE_URL}`);
  console.log(`  Слайдов: ${slides.length}\n`);
});
