const http = require('http');
const fs = require('fs');
const path = require('path');

function loadConfig() {
  try {
    return JSON.parse(fs.readFileSync(path.join(__dirname, 'config.local.json'), 'utf8'));
  } catch (_) {
    return {};
  }
}

const cfg = loadConfig();
const PORT = Number(process.env.PORT || cfg.port);
const TOKEN = process.env.CRASH_TOKEN || cfg.token;
const FILE = path.join(__dirname, 'crash-reports.jsonl');
const REQ_LOG = path.join(__dirname, 'server-requests.log');
const MAX_BODY = 256 * 1024;

if (!PORT || !TOKEN) {
  console.error('missing config: create crash-server/config.local.json with {"port":<n>,"token":"<secret>"}');
  process.exit(1);
}

function handler(req, res) {
  const ip = req.headers['x-forwarded-for'] || req.socket.remoteAddress;
  try {
    fs.appendFileSync(REQ_LOG, `${new Date().toISOString()} ${req.method} ${req.url} ${ip} ua=${req.headers['user-agent'] || '-'}\n`);
  } catch (_) {}

  if (req.method === 'GET' && req.url === '/health') {
    res.writeHead(200, { 'content-type': 'text/plain' });
    res.end('ok');
    return;
  }

  if (req.method === 'POST' && req.url === '/crash') {
    if (req.headers['x-uplay-token'] !== TOKEN) {
      res.writeHead(401, { 'content-type': 'text/plain' });
      res.end('unauthorized');
      return;
    }

    let size = 0;
    const chunks = [];
    req.on('data', (c) => {
      size += c.length;
      if (size > MAX_BODY) {
        req.destroy();
        return;
      }
      chunks.push(c);
    });
    req.on('end', () => {
      const body = Buffer.concat(chunks).toString('utf8');
      const record = {
        receivedAt: new Date().toISOString(),
        ip,
        bytes: body.length,
        body,
      };
      try {
        fs.appendFileSync(FILE, JSON.stringify(record) + '\n');
        fs.writeFileSync(path.join(__dirname, 'last-crash.txt'), body);
        console.log(`[crash] ${record.receivedAt} ${record.ip} ${record.bytes}b`);
        res.writeHead(200, { 'content-type': 'text/plain' });
        res.end('ok');
      } catch (e) {
        console.error('[crash] write failed', e.message);
        res.writeHead(500, { 'content-type': 'text/plain' });
        res.end('error');
      }
    });
    return;
  }

  res.writeHead(404, { 'content-type': 'text/plain' });
  res.end('not found');
}

const PORTS = Array.from(new Set([PORT, Number(process.env.EXTRA_PORT || cfg.extraPort || 80)]
  .map((p) => Number(p))
  .filter((p) => Number.isInteger(p) && p > 0 && p < 65536)));

for (const p of PORTS) {
  const s = http.createServer(handler);
  s.on('error', (e) => console.error(`[listen] ${p} failed: ${e.message}`));
  s.listen(p, '0.0.0.0', () => console.log(`uplay crash-report server listening on 0.0.0.0:${p}`));
}
console.log(`reports file: ${FILE}`);
