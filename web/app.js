/* Remote-Relay 浏览器主控端。
 * 通过 HTTP 中继与被控端通信：controller -> command -> agent -> result -> controller。
 */
(function () {
  'use strict';

  const $ = (id) => document.getElementById(id);

  const ui = {
    server: $('in-server'), id: $('in-id'), password: $('in-password'), remember: $('in-remember'),
    connectMsg: $('connect-msg'), btnConnect: $('btn-connect'), btnDisconnect: $('btn-disconnect'),
    connectPanel: $('connect-panel'), desktopPanel: $('desktop-panel'), status: $('status'),
    canvas: $('screen'), log: $('log'), scale: $('in-scale'),
    clip: $('in-clip'), file: $('in-file'),
    term: $('term'), cmd: $('in-cmd'), chat: $('chat'), chatInput: $('in-chat'),
  };

  const ctx = ui.canvas.getContext('2d');
  const state = {
    server: '', id: '', password: '',
    running: false, fetchTimer: null, fetchBusy: false,
    lastResultSeq: 0, lastCmdSeq: 0,
    image: null, frameW: 0, frameH: 0, shellCmd: '',
  };

  function log(msg) {
    ui.log.textContent = (new Date().toLocaleTimeString()) + ' ' + msg + '\n' + ui.log.textContent;
  }

  function post(params) {
    const body = new URLSearchParams(params);
    return fetch(state.server, {
      method: 'POST',
      headers: { 'Content-Type': 'application/x-www-form-urlencoded; charset=utf-8' },
      body,
    }).then((r) => r.json());
  }

  function setStatus(text, on) {
    ui.status.textContent = text;
    ui.status.classList.toggle('on', !!on);
  }

  // ---- 连接 / 断开 --------------------------------------------------------

  async function connect() {
    state.server = ui.server.value.trim().replace(/\/+$/, '');
    state.id = ui.id.value.trim();
    state.password = ui.password.value;
    if (!/^https?:\/\//.test(state.server)) {
      ui.connectMsg.textContent = '请填写中继服务器地址（http/https）';
      return;
    }
    if (!state.id || !state.password) {
      ui.connectMsg.textContent = '请填写控制 ID 与控制码';
      return;
    }
    try {
      localStorage.setItem('relay-server', state.server);
    } catch (_) {}

    ui.connectMsg.textContent = '连接中…';
    try {
      const res = await post({ action: 'status', id: state.id, password: state.password });
      if (!res.ok) { ui.connectMsg.textContent = '失败：' + (res.error || '未知错误'); return; }
      if (!res.online) { ui.connectMsg.textContent = '该设备当前不在线（被控端未运行）'; return; }
    } catch (e) {
      ui.connectMsg.textContent = '无法访问中继服务器：' + e.message;
      return;
    }

    state.running = true;
    state.lastResultSeq = 0;
    ui.connectPanel.hidden = true;
    ui.desktopPanel.hidden = false;
    ui.btnDisconnect.hidden = false;
    ui.btnConnect.hidden = true;
    setStatus('已连接 · ' + state.id, true);
    log('已连接，等待被控端画面…');

    // 请求被控端开始推送画面。
    sendCommand('stream_start', JSON.stringify({ quality: 0.7, fps: 10 }));
    state.fetchTimer = setInterval(fetchLoop, 250);
    fetchLoop();
  }

  function disconnect() {
    state.running = false;
    clearInterval(state.fetchTimer);
    state.fetchTimer = null;
    sendCommand('stream_stop', '{}');
    ui.connectPanel.hidden = false;
    ui.desktopPanel.hidden = true;
    ui.btnDisconnect.hidden = true;
    ui.btnConnect.hidden = false;
    setStatus('未连接', false);
    ui.connectMsg.textContent = '';
  }

  function sendCommand(type, payload) {
    if (!state.running) return;
    return post({ action: 'command', id: state.id, password: state.password, type, payload })
      .then((r) => { if (r && r.seq) state.lastCmdSeq = Math.max(state.lastCmdSeq, r.seq); return r; })
      .catch((e) => log('发送指令失败: ' + e.message));
  }

  async function fetchLoop() {
    if (!state.running || state.fetchBusy) return;
    state.fetchBusy = true;
    try {
      const res = await post({ action: 'fetch', id: state.id, password: state.password, after_seq: state.lastResultSeq });
      if (!res.ok) { log('拉取失败: ' + (res.error || '')); return; }
      for (const item of (res.items || [])) {
        state.lastResultSeq = Math.max(state.lastResultSeq, item.seq);
        handleResult(item);
      }
    } catch (e) {
      log('拉取异常: ' + e.message);
    } finally {
      state.fetchBusy = false;
    }
  }

  function handleResult(item) {
    let p = {};
    try { p = JSON.parse(item.payload); } catch (_) { p = {}; }
    switch (item.type) {
      case 'screen': {
        const img = new Image();
        img.onload = () => {
          state.frameW = img.width; state.frameH = img.height;
          ui.canvas.width = img.width; ui.canvas.height = img.height;
          ctx.drawImage(img, 0, 0);
        };
        img.src = 'data:image/jpeg;base64,' + p.data;
        break;
      }
      case 'clip':
        ui.clip.value = p.text || '';
        log('已读取被控端剪贴板');
        break;
      case 'file':
        download(p.name || 'file.bin', p.data || '');
        log('已接收文件: ' + (p.name || 'file.bin'));
        break;
      case 'ack':
        log('被控端: ' + (p.text || 'ok'));
        break;
      case 'error':
        log('被控端错误: ' + (p.text || ''));
        break;
      case 'shell_out':
        ui.term.textContent += '$ ' + (state.shellCmd || '') + '\n' + (p.text || '') + '\n';
        ui.term.scrollTop = ui.term.scrollHeight;
        break;
      case 'chat_ack':
        ui.chat.textContent += '[已送达]\n';
        ui.chat.scrollTop = ui.chat.scrollHeight;
        break;
      case 'sysinfo':
        ui.term.textContent += JSON.stringify(p, null, 2) + '\n';
        ui.term.scrollTop = ui.term.scrollHeight;
        break;
    }
  }

  function download(name, base64) {
    const bin = atob(base64);
    const bytes = new Uint8Array(bin.length);
    for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
    const blob = new Blob([bytes]);
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url; a.download = name; a.click();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
  }

  // ---- 输入事件 ----------------------------------------------------------

  function toFrameCoords(ev) {
    const r = ui.canvas.getBoundingClientRect();
    return {
      x: Math.round((ev.clientX - r.left) * state.frameW / r.width),
      y: Math.round((ev.clientY - r.top) * state.frameH / r.height),
    };
  }

  // 使用 Pointer 事件，鼠标与触屏共用一套逻辑（适配安卓 APK）。
  ui.canvas.addEventListener('pointerdown', (ev) => {
    ui.canvas.setPointerCapture && ui.canvas.setPointerCapture(ev.pointerId);
    const c = toFrameCoords(ev);
    sendCommand('mouse', JSON.stringify({ action: 'down', x: c.x, y: c.y, button: ev.button }));
  });
  ui.canvas.addEventListener('pointerup', (ev) => {
    const c = toFrameCoords(ev);
    sendCommand('mouse', JSON.stringify({ action: 'up', x: c.x, y: c.y, button: ev.button }));
  });
  ui.canvas.addEventListener('pointermove', (ev) => {
    const c = toFrameCoords(ev);
    sendCommand('mouse', JSON.stringify({ action: 'move', x: c.x, y: c.y }));
  });
  ui.canvas.addEventListener('wheel', (ev) => {
    ev.preventDefault();
    const c = toFrameCoords(ev);
    sendCommand('mouse', JSON.stringify({ action: 'scroll', x: c.x, y: c.y, delta: ev.deltaY }));
  }, { passive: false });
  ui.canvas.addEventListener('contextmenu', (ev) => ev.preventDefault());

  window.addEventListener('keydown', (ev) => {
    if (!state.running) return;
    if (document.activeElement && /INPUT|TEXTAREA/.test(document.activeElement.tagName)) return;
    sendCommand('key', JSON.stringify({ action: 'down', key: ev.key, code: ev.code, vk: ev.keyCode }));
    if (ev.key.length === 1 || ['Enter', 'Backspace', 'Tab', 'Delete'].includes(ev.key)) ev.preventDefault();
  });
  window.addEventListener('keyup', (ev) => {
    if (!state.running) return;
    if (document.activeElement && /INPUT|TEXTAREA/.test(document.activeElement.tagName)) return;
    sendCommand('key', JSON.stringify({ action: 'up', key: ev.key, code: ev.code, vk: ev.keyCode }));
  });

  // ---- 工具栏 ------------------------------------------------------------

  $('btn-refresh').onclick = () => sendCommand('screen_req', JSON.stringify({ quality: 0.7 }));
  $('btn-clip-get').onclick = () => sendCommand('clip_get', '{}');
  $('btn-clip-set').onclick = () => sendCommand('clip_set', JSON.stringify({ text: ui.clip.value }));
  $('btn-file-get').onclick = () => sendCommand('file_get', JSON.stringify({ path: ui.clip.value, name: ui.clip.value.split('/').pop() || 'file.bin' }));
  $('btn-file-send').onclick = () => ui.file.click();
  $('btn-sysinfo').onclick = () => sendCommand('sysinfo', '{}');
  $('btn-blank').onclick = () => sendCommand('blank', JSON.stringify({ on: true }));
  $('btn-unblank').onclick = () => sendCommand('blank', JSON.stringify({ on: false }));
  $('btn-wol').onclick = () => sendCommand('wol', JSON.stringify({ mac: ui.clip.value }));

  function runCmd() {
    const command = ui.cmd.value.trim();
    if (!command) return;
    state.shellCmd = command;
    sendCommand('shell', JSON.stringify({ command }));
    ui.cmd.value = '';
  }
  $('btn-cmd').onclick = runCmd;
  ui.cmd.addEventListener('keydown', (ev) => { if (ev.key === 'Enter') runCmd(); });

  function sendChat() {
    const text = ui.chatInput.value.trim();
    if (!text) return;
    ui.chat.textContent += '[我] ' + text + '\n';
    ui.chat.scrollTop = ui.chat.scrollHeight;
    sendCommand('chat', JSON.stringify({ text }));
    ui.chatInput.value = '';
  }
  $('btn-chat').onclick = sendChat;
  ui.chatInput.addEventListener('keydown', (ev) => { if (ev.key === 'Enter') sendChat(); });
  ui.file.onchange = () => {
    const f = ui.file.files[0];
    if (!f) return;
    const reader = new FileReader();
    reader.onload = () => {
      const base64 = String(reader.result).split(',')[1] || '';
      sendCommand('file_put', JSON.stringify({ path: ui.clip.value || f.name, data: base64 }));
      log('已发送文件（由被控端保存到 ' + (ui.clip.value || f.name) + '）');
    };
    reader.readAsDataURL(f);
  };

  ui.btnConnect.onclick = connect;
  ui.btnDisconnect.onclick = disconnect;
  ui.server.value = (() => { try { return localStorage.getItem('relay-server') || 'https://yc.angid.eu.org/index.php'; } catch (_) { return ''; } })();
})();
