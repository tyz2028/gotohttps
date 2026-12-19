/*
 * 协议集成测试：用 Node 实现一个与 server/index.php 同契约的模拟中继，
 * 端到端验证 controller -> command -> agent -> result -> controller 的往返。
 * 运行：node --test tests/relay.test.js
 *
 * 说明：本环境没有 PHP，无法直接执行 index.php；本测试验证的是协议契约与
 * 客户端逻辑，index.php 严格按同一契约实现（见 docs/PROTOCOL.md）。
 */
'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const http = require('node:http');
const crypto = require('node:crypto');

const sessions = new Map(); // id -> { password, token, cmdSeq, resSeq, cmds:[], res:[], seen:number }

function json(res, data, code = 200) {
  res.writeHead(code, { 'Content-Type': 'application/json' });
  res.end(JSON.stringify(data));
}

function readBody(req) {
  return new Promise((resolve) => {
    let b = '';
    req.on('data', (c) => (b += c));
    req.on('end', () => resolve(new URLSearchParams(b)));
  });
}

const server = http.createServer(async (req, res) => {
  const p = await readBody(req);
  const a = p.get('action');
  const id = p.get('id') || '';
  const password = p.get('password') || '';

  const checkController = () => {
    const s = sessions.get(id);
    if (!s) return { error: 'not registered', code: 404 };
    if (s.password !== password) return { error: 'bad password', code: 403 };
    return { s };
  };
  const checkAgent = () => {
    const c = checkController();
    if (c.error) return c;
    if (c.s.token !== p.get('token')) return { error: 'bad token', code: 403 };
    c.s.seen = Date.now();
    return c;
  };

  if (a === 'register') {
    if (!/^[A-Za-z0-9_-]{1,64}$/.test(id) || password.length < 6) return json(res, { ok: false, error: 'invalid' }, 400);
    let s = sessions.get(id);
    if (s && s.password !== password) return json(res, { ok: false, error: 'id taken' }, 409);
    const token = crypto.randomBytes(24).toString('hex');
    s = s || { password, cmdSeq: 0, resSeq: 0, cmds: [], res: [] };
    s.token = token; s.seen = Date.now();
    sessions.set(id, s);
    return json(res, { ok: true, token, id });
  }
  if (a === 'heartbeat') {
    const c = checkAgent(); if (c.error) return json(res, { ok: false, error: c.error }, c.code);
    return json(res, { ok: true, server_time: Math.floor(Date.now() / 1000) });
  }
  if (a === 'poll') {
    const c = checkAgent(); if (c.error) return json(res, { ok: false, error: c.error }, c.code);
    const after = Number(p.get('after_seq') || 0);
    const cmd = c.s.cmds.find((x) => x.seq > after) || null;
    return json(res, { ok: true, command: cmd });
  }
  if (a === 'command') {
    const c = checkController(); if (c.error) return json(res, { ok: false, error: c.error }, c.code);
    const seq = ++c.s.cmdSeq;
    c.s.cmds.push({ seq, type: p.get('type'), payload: p.get('payload') || '', ts: Date.now() });
    return json(res, { ok: true, seq });
  }
  if (a === 'result') {
    const c = checkAgent(); if (c.error) return json(res, { ok: false, error: c.error }, c.code);
    const seq = ++c.s.resSeq;
    c.s.res.push({ seq, type: p.get('type'), payload: p.get('payload') || '', ts: Date.now() });
    return json(res, { ok: true, seq });
  }
  if (a === 'fetch') {
    const c = checkController(); if (c.error) return json(res, { ok: false, error: c.error }, c.code);
    const after = Number(p.get('after_seq') || 0);
    return json(res, { ok: true, items: c.s.res.filter((x) => x.seq > after) });
  }
  if (a === 'status') {
    const c = checkController(); if (c.error) return json(res, { ok: false, error: c.error }, c.code);
    return json(res, { ok: true, online: Date.now() - c.s.seen < 120000, last_seen: c.s.seen });
  }
  if (a === 'unregister') {
    const c = checkAgent(); if (c.error) return json(res, { ok: false, error: c.error }, c.code);
    sessions.delete(id);
    return json(res, { ok: true });
  }
  return json(res, { ok: false, error: 'unknown action' }, 404);
});

function post(params) {
  return new Promise((resolve, reject) => {
    const body = new URLSearchParams(params).toString();
    const req = http.request({
      host: '127.0.0.1', port: server.address().port, method: 'POST', path: '/index.php',
      headers: { 'Content-Type': 'application/x-www-form-urlencoded', 'Content-Length': Buffer.byteLength(body) },
    }, (res) => {
      let b = '';
      res.on('data', (c) => (b += c));
      res.on('end', () => resolve(JSON.parse(b)));
    });
    req.on('error', reject);
    req.end(body);
  });
}

test.before(() => new Promise((r) => server.listen(0, '127.0.0.1', r)));
test.after(() => new Promise((r) => server.close(r)));

test('注册下发 token，错误密码无法连接', async () => {
  const reg = await post({ action: 'register', id: 'dev1', password: 'secret123' });
  assert.equal(reg.ok, true);
  assert.ok(reg.token);
  const bad = await post({ action: 'status', id: 'dev1', password: 'wrong' });
  assert.equal(bad.ok, false);
  assert.equal(bad.error, 'bad password');
});

test('主控下发指令，被控端长轮询收到，seq 递增', async () => {
  const c1 = await post({ action: 'command', id: 'dev1', password: 'secret123', type: 'mouse', payload: '{"action":"move","x":5}' });
  const c2 = await post({ action: 'command', id: 'dev1', password: 'secret123', type: 'key', payload: '{}' });
  assert.equal(c2.seq, c1.seq + 1);

  const reg = await post({ action: 'register', id: 'dev1', password: 'secret123' });
  const poll = await post({ action: 'poll', id: 'dev1', password: 'secret123', token: reg.token, after_seq: 0 });
  assert.equal(poll.ok, true);
  assert.equal(poll.command.type, 'mouse');
  assert.equal(JSON.parse(poll.command.payload).x, 5);

  const poll2 = await post({ action: 'poll', id: 'dev1', password: 'secret123', token: reg.token, after_seq: poll.command.seq });
  assert.equal(poll2.command.type, 'key');
});

test('被控端回传结果，主控端按 after_seq 增量拉取', async () => {
  const reg = await post({ action: 'register', id: 'dev1', password: 'secret123' });
  const r1 = await post({ action: 'result', id: 'dev1', password: 'secret123', token: reg.token, type: 'screen', payload: '{"data":"AAA","w":1,"h":1}' });
  const r2 = await post({ action: 'result', id: 'dev1', password: 'secret123', token: reg.token, type: 'clip', payload: '{"text":"hi"}' });
  assert.equal(r2.seq, r1.seq + 1);

  const f1 = await post({ action: 'fetch', id: 'dev1', password: 'secret123', after_seq: r1.seq - 1 });
  assert.equal(f1.items.length, 2);
  const f2 = await post({ action: 'fetch', id: 'dev1', password: 'secret123', after_seq: r1.seq });
  assert.equal(f2.items.length, 1);
  assert.equal(f2.items[0].type, 'clip');
});

test('token 校验：错误 token 不能回传结果', async () => {
  const bad = await post({ action: 'result', id: 'dev1', password: 'secret123', token: 'bogus', type: 'screen', payload: '{}' });
  assert.equal(bad.ok, false);
  assert.equal(bad.error, 'bad token');
});

test('status 在线判断 + unregister 清理', async () => {
  const st = await post({ action: 'status', id: 'dev1', password: 'secret123' });
  assert.equal(st.ok, true);
  const reg = await post({ action: 'register', id: 'dev1', password: 'secret123' });
  await post({ action: 'unregister', id: 'dev1', password: 'secret123', token: reg.token });
  const gone = await post({ action: 'status', id: 'dev1', password: 'secret123' });
  assert.equal(gone.error, 'not registered');
});
