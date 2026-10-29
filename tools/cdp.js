// Мини-CDP клиент для отладки WebView на устройстве/эмуляторе.
// Требует: adb forward tcp:9222 localabstract:webview_devtools_remote_<pid>
// Использование: node tools/cdp.js "<js-выражение>" [--target substring] [--json]
// Печатает результат Runtime.evaluate (returnByValue).

const http = require('http');

function listTargets() {
  return new Promise((resolve, reject) => {
    http.get('http://127.0.0.1:9222/json', (res) => {
      let body = '';
      res.on('data', (c) => (body += c));
      res.on('end', () => {
        try {
          resolve(JSON.parse(body));
        } catch (e) {
          reject(new Error('плохой JSON от /json: ' + body.slice(0, 200)));
        }
      });
    }).on('error', reject);
  });
}

function evaluate(wsUrl, expression) {
  return new Promise((resolve, reject) => {
    const ws = new WebSocket(wsUrl);
    const timer = setTimeout(() => {
      try { ws.close(); } catch (_) {}
      reject(new Error('таймаут CDP'));
    }, 15000);
    ws.onopen = () => {
      ws.send(JSON.stringify({
        id: 1,
        method: 'Runtime.evaluate',
        params: { expression, returnByValue: true, awaitPromise: true },
      }));
    };
    ws.onmessage = (ev) => {
      const msg = JSON.parse(ev.data);
      if (msg.id !== 1) return;
      clearTimeout(timer);
      ws.close();
      if (msg.error) return reject(new Error(JSON.stringify(msg.error)));
      const r = msg.result || {};
      if (r.exceptionDetails) {
        return reject(new Error('JS: ' + JSON.stringify(r.exceptionDetails.text || r.exceptionDetails)));
      }
      resolve(r.result ? r.result.value : undefined);
    };
    ws.onerror = (e) => {
      clearTimeout(timer);
      reject(new Error('ws error: ' + (e.message || e.type)));
    };
  });
}

(async () => {
  const args = process.argv.slice(2);
  let target = null;
  let asJson = false;
  const exprParts = [];
  for (let i = 0; i < args.length; i++) {
    if (args[i] === '--target') target = args[++i];
    else if (args[i] === '--json') asJson = true;
    else exprParts.push(args[i]);
  }
  let expression = exprParts.join(' ');
  // "@путь" — взять выражение из файла (удобно для длинного JS и кавычек).
  if (expression.startsWith('@')) {
    expression = require('fs').readFileSync(expression.slice(1), 'utf8');
  }
  if (!expression) {
    console.error('нужно JS-выражение');
    process.exit(2);
  }
  const targets = await listTargets();
  const pages = targets.filter((t) => t.type === 'page' || t.webSocketDebuggerUrl);
  const pick = (target && pages.find((p) => (p.url || '').includes(target))) || pages[0];
  if (!pick) {
    console.error('нет целей: ' + JSON.stringify(targets).slice(0, 300));
    process.exit(3);
  }
  const value = await evaluate(pick.webSocketDebuggerUrl, expression);
  console.log(asJson ? JSON.stringify(value, null, 2) : String(value));
})().catch((e) => {
  console.error(String(e.message || e));
  process.exit(1);
});
