// Агент для ноутбука. Запуск: npm i ws robotjs && node agent.js
// Для телефона нужен adb (Android platform-tools) и включённая "Отладка по Wi-Fi" на телефоне.
// Токен печатается при старте — введите его в приложении. Задать свой: TOKEN=... node agent.js
const { WebSocketServer } = require('ws');
const robot = require('robotjs');
const { execFile } = require('child_process');

const TOKEN = process.env.TOKEN || require('crypto').randomBytes(4).toString('hex');
console.log('Агент слушает порт 8765. Токен:', TOKEN);

let target = null;       // адрес телефона для adb
let size = [1080, 1920]; // размер экрана телефона

const adb = (args) => new Promise((res) => {
  const a = target && args[0] !== 'connect' ? ['-s', target, ...args] : args;
  execFile('adb', a, { encoding: 'buffer', maxBuffer: 3e7 }, (e, out) => res(e ? null : out));
});

new WebSocketServer({ port: 8765 }).on('connection', (ws) => {
  let ok = false;
  ws.on('message', async (m, isBinary) => {
    if (isBinary) return;
    let c;
    try { c = JSON.parse(m.toString()); } catch { return; }

    if (c.cmd === 'auth') {
      ok = c.token === TOKEN;
      ws.send(JSON.stringify({ ok }));
      if (!ok) ws.close();
      return;
    }
    if (!ok) return;

    switch (c.cmd) {
      case 'move': {
        const p = robot.getMousePos();
        robot.moveMouse(p.x + (c.dx | 0), p.y + (c.dy | 0));
        break;
      }
      case 'click': robot.mouseClick(c.btn === 'right' ? 'right' : 'left'); break;
      case 'scroll': robot.scrollMouse(0, c.dy | 0); break;
      case 'type': robot.typeString(String(c.text).slice(0, 500)); break;

      case 'adb_connect': {
        target = String(c.addr);
        const o = await adb(['connect', target]);
        const w = await adb(['shell', 'wm', 'size']);
        const m = w && /(\d+)x(\d+)/.exec(w.toString());
        if (m) size = [+m[1], +m[2]];
        ws.send(JSON.stringify({ adb: true, ok: !!o && !!m }));
        break;
      }
      case 'tap':
        await adb(['shell', 'input', 'tap', String(Math.round(c.x * size[0])), String(Math.round(c.y * size[1]))]);
        break;
      case 'key':
        await adb(['shell', 'input', 'keyevent', String(parseInt(c.code, 10))]);
        break;
      case 'screen': {
        const png = await adb(['exec-out', 'screencap', '-p']);
        if (png) ws.send(png);
        break;
      }
    }
  });
});
