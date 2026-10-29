// Захват сетевых запросов страницы через CDP Network, пока выполняется триггер.
// Использование: node tools/net_capture.js "<js-выражение>" [--wait 3000] [--target substr] [--all]
// Печатает JSON: [{method, url, body, status}] по запросам к /api/ (или всем с --all).

const http = require('http');
const fs = require('fs');

function listTargets() {
  return new Promise((resolve, reject) => {
    http.get('http://127.0.0.1:9222/json', (res) => {
      let body = '';
      res.on('data', (c) => (body += c));
      res.on('end', () => {
        try { resolve(JSON.parse(body)); } catch (e) { reject(new Error('плохой JSON от /json')); }
      });
    }).on('error', reject);
  });
}

(async () => {
  const argv = process.argv.slice(2);
  let wait = 3000;
  let target = null;
  let all = false;
  const expr = [];
  for (let i = 0; i < argv.length; i++) {
    if (argv[i] === '--wait') wait = Number(argv[++i]);
    else if (argv[i] === '--target') target = argv[++i];
    else if (argv[i] === '--all') all = true;
    else expr.push(argv[i]);
  }
  let expression = expr.join(' ');
  if (expression.startsWith('@')) expression = fs.readFileSync(expression.slice(1), 'utf8');

  const targets = await listTargets();
  const pages = targets.filter((t) => t.type === 'page' || t.webSocketDebuggerUrl);
  const pick = (target && pages.find((p) => (p.url || '').includes(target))) || pages[0];
  if (!pick) { console.error('нет целей'); process.exit(3); }

  const ws = new WebSocket(pick.webSocketDebuggerUrl);
  const reqs = new Map();
  const order = [];
  let id = 0;
  const send = (method, params) => ws.send(JSON.stringify({ id: ++id, method, params }));
  let triggerId = null;

  const done = new Promise((resolve, reject) => {
    ws.onopen = () => {
      send('Network.enable', {});
      setTimeout(() => { triggerId = ++id; ws.send(JSON.stringify({ id: triggerId, method: 'Runtime.evaluate', params: { expression, returnByValue: true, awaitPromise: true } })); }, 300);
    };
    ws.onerror = (e) => reject(new Error('ws error: ' + (e.message || e.type)));
    let timer = null;
    ws.onmessage = (ev) => {
      const msg = JSON.parse(ev.data);
      if (msg.method === 'Network.requestWillBeSent') {
        const r = msg.params.request;
        const rec = { rid: msg.params.requestId, method: r.method, url: r.url, body: r.postData || null, status: null };
        reqs.set(rec.rid, rec);
        order.push(rec.rid);
        return;
      }
      if (msg.method === 'Network.responseReceived') {
        const rec = reqs.get(msg.params.requestId);
        if (rec) rec.status = msg.params.response.status;
        return;
      }
      if (msg.id === triggerId) {
        const trigger = msg.result && msg.result.result ? msg.result.result.value : null;
        const err = msg.result && msg.result.exceptionDetails ? JSON.stringify(msg.result.exceptionDetails.text) : null;
        if (!timer) timer = setTimeout(() => resolve({ trigger, err }), wait);
      }
    };
  });

  const res = await done;
  await new Promise((r) => setTimeout(r, 50));
  try { ws.close(); } catch (_) {}
  const out = order.map((k) => reqs.get(k)).filter((r) => all || r.url.indexOf('/api/') >= 0);
  console.log(JSON.stringify({ trigger: res.trigger, err: res.err, count: out.length, reqs: out }, null, 2));
})().catch((e) => { console.error(String(e.message || e)); process.exit(1); });
