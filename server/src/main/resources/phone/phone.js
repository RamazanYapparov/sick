'use strict';
(() => {
  const el = id => document.getElementById(id);
  const connectionLabels = {
    connected: 'Connected', connecting: 'Connecting…', reconnecting: 'Reconnecting…', disconnected: 'Disconnected'
  };
  let playerId = null, socket = null;
  let identified = false, fresh = false, view = null, boardKey = null;
  let selectedTurn = null;
  let feedbackRevision = -1;
  let requestId = 0, attempt = 0, reconnectTimer = null, handshakeTimer = null;
  const pending = new Map();
  let wakeLock = null, wakeLockRequesting = false;

  async function requestWakeLock() {
    if (!playerId || document.visibilityState !== 'visible' || wakeLockRequesting || !navigator.wakeLock) return;
    if (wakeLock && !wakeLock.released) return;
    wakeLockRequesting = true;
    try {
      wakeLock = await navigator.wakeLock.request('screen');
      if (!playerId) await wakeLock.release();
      else wakeLock.addEventListener('release', () => {
        if (playerId) setTimeout(requestWakeLock, 2000);
      });
    } catch (_) {
      if (playerId) setTimeout(requestWakeLock, 2000);
    } finally { wakeLockRequesting = false; }
  }
  document.addEventListener('visibilitychange', () => {
    if (document.visibilityState === 'visible' && playerId) {
      requestWakeLock();
      if (!socket || socket.readyState === WebSocket.CLOSED) connect();
    }
  });

  function connected() {
    return socket && socket.readyState === WebSocket.OPEN && identified && fresh;
  }
  function hasPending(type) {
    return Array.from(pending.values()).some(command => command.type === type);
  }
  function canSelect() {
    return connected() && view.board && view.actions.select &&
      view.board.selectionTurn !== selectedTurn && !hasPending('select');
  }
  function clearPending() {
    for (const command of pending.values()) clearTimeout(command.timer);
    pending.clear();
  }
  function render() {
    const online = connected();
    const connection = el('connection');
    const state = online ? 'connected' : !socket ? 'disconnected' : attempt ? 'reconnecting' : 'connecting';
    if (connection.dataset.state !== state) {
      connection.dataset.state = state;
      connection.textContent = connectionLabels[state];
    }
    if (view) {
      el('greeting').textContent = view.player.name;
      el('score').textContent = String(view.player.score);
      el('score').hidden = false;
    }
    const choosing = view?.phase === 'ChoosingQuestion';
    const board = choosing ? view.board : null;
    el('board').hidden = !board;
    const chooser = online && choosing && !board ? view.chooser : '';
    el('choosing').hidden = !chooser;
    if (el('chooser').textContent !== chooser) el('chooser').textContent = chooser;
    // Keep Buzz in place from the reveal through any Late Buzz and reopened Buzz Window.
    el('question-controls').hidden = !['RevealingQuestion', 'ShowingQuestion', 'PlayerAnswering'].includes(view?.phase);
    const key = JSON.stringify(board);
    // Keep price nodes and focus when only scores/status/revision change.
    if (key !== boardKey) {
      boardKey = key;
      el('board').replaceChildren();
      if (board) for (const theme of board.themes) {
        const row = document.createElement('section');
        row.className = 'theme';
        const heading = document.createElement('h2');
        heading.textContent = theme.name;
        const prices = document.createElement('div');
        prices.className = 'prices';
        for (const question of theme.questions) {
          const button = document.createElement('button');
          button.type = 'button';
          button.textContent = String(question.price);
          button.dataset.played = String(question.played);
          button.setAttribute('aria-label', theme.name + ', ' + question.price + (question.played ? ', played' : ''));
          button.addEventListener('click', () => sendCommand('select', {
            questionId: question.id, selectionTurn: board.selectionTurn
          }));
          prices.append(button);
        }
        row.append(heading, prices);
        el('board').append(row);
      }
    }
    const selectable = canSelect();
    for (const button of el('board').querySelectorAll('button')) {
      button.disabled = !selectable || button.dataset.played === 'true';
    }
    // Snapshot eligibility is advisory. A fresh Buzz Window must accept a Buzz
    // even before its enabling snapshot arrives at this phone.
    el('buzz').disabled = !online || hasPending('buzz');
    el('skip').disabled = !online || hasPending('skip');
  }
  function disconnect() {
    // Retire this socket before close() so even a delayed close cannot affect its replacement.
    const old = socket;
    socket = null;
    clearTimeout(handshakeTimer);
    clearPending();
    identified = fresh = false;
    selectedTurn = null;
    if (old && old.readyState !== WebSocket.CLOSED) old.close();
  }
  function reconnect(ws, message) {
    if (ws !== socket) return;
    const uncertain = pending.size > 0;
    disconnect();
    el('result').textContent = message || (uncertain ?
      'Connection lost. Command outcome uncertain. Refreshing state…' : '');
    render();
    const delay = Math.min(10000, 500 * Math.pow(2, Math.min(attempt++, 5))) * (0.8 + Math.random() * 0.2);
    reconnectTimer = setTimeout(connect, delay);
  }
  function backToJoin() {
    playerId = null;
    clearTimeout(reconnectTimer);
    disconnect();
    view = null;
    boardKey = null;
    el('board').replaceChildren();
    if (wakeLock && !wakeLock.released) wakeLock.release();
    el('game').hidden = true;
    el('join-section').hidden = false;
    el('join-btn').disabled = false;
    el('join-error').textContent = "You're no longer in the game. Join again.";
  }
  function connect() {
    if (!playerId) return;
    clearTimeout(reconnectTimer);
    disconnect();
    requestId = 0;
    const ws = new WebSocket((location.protocol === 'https:' ? 'wss://' : 'ws://') + location.host + '/ws');
    socket = ws;
    render();
    handshakeTimer = setTimeout(() => reconnect(ws, 'Identification timed out. Reconnecting…'), 10000);
    ws.onopen = () => {
      if (socket === ws) ws.send(JSON.stringify({ type: 'identify', version: 1, playerId }));
    };
    ws.onmessage = event => {
      if (socket !== ws) return;
      let message;
      try { message = JSON.parse(event.data); } catch (_) { return reconnect(ws); }
      if (message.type === 'sessionEnded') { backToJoin(); return; }
      if (message.type === 'ready') {
        if (message.version !== 1) return reconnect(ws);
        identified = true;
      } else if (message.type === 'state' && identified) {
        if (fresh && view && message.view.revision <= view.revision) return;
        if (!fresh || message.view.revision > feedbackRevision) el('result').textContent = '';
        view = message.view;
        fresh = true;
        attempt = 0;
        clearTimeout(handshakeTimer);
      } else if (message.type === 'result') {
        const command = pending.get(message.requestId);
        if (!command) return;
        clearTimeout(command.timer);
        pending.delete(message.requestId);
        // A result can arrive before the snapshot that removes this board.
        if (command.type === 'select' && message.outcome === 'accepted') {
          selectedTurn = command.selectionTurn;
        }
        // A delayed acknowledgement releases pending state but cannot replace
        // the status of a more recent snapshot.
        if (!view || message.revision >= view.revision) {
          feedbackRevision = message.revision;
          el('result').textContent = message.outcome === 'accepted' ? '' :
            message.outcome === 'late_buzz' ? 'Late Buzz recorded' : (message.message || 'Command rejected');
        }
      } else if (message.type === 'error') {
        return reconnect(ws, 'Protocol error. Reconnecting…');
      }
      render();
    };
    ws.onerror = ws.onclose = () => reconnect(ws);
  }
  function sendCommand(type, fields = {}) {
    if (!connected() || hasPending(type)) return;
    if (type === 'select' && (!canSelect() || fields.selectionTurn !== view.board.selectionTurn)) return;
    const ws = socket;
    const id = ++requestId;
    const timer = setTimeout(() => {
      if (!pending.has(id)) return;
      reconnect(ws, 'No acknowledgement. Command outcome uncertain. Refreshing state…');
    }, 5000);
    pending.set(id, { type, timer, selectionTurn: fields.selectionTurn });
    el('result').textContent = '';
    try { ws.send(JSON.stringify({ type, requestId: id, ...fields })); }
    catch (_) { return reconnect(ws); }
    render();
  }
  el('buzz').addEventListener('click', () => sendCommand('buzz'));
  el('skip').addEventListener('click', () => sendCommand('skip'));
  el('join-form').addEventListener('submit', async event => {
    event.preventDefault();
    const name = el('name-input').value.trim();
    if (!name || el('join-btn').disabled) return;
    el('join-btn').disabled = true;
    el('join-error').textContent = '';
    try {
      const response = await fetch('/join', {
        method: 'POST', headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
        body: new URLSearchParams({ name }).toString()
      });
      if (!response.ok) throw new Error(await response.text());
      playerId = (await response.json()).playerId;
      el('join-section').hidden = true;
      el('game').hidden = false;
      el('greeting').textContent = name;
      el('score').hidden = true;
      el('result').textContent = '';
      connect();
      requestWakeLock();
    } catch (error) {
      el('join-error').textContent = error.message || 'Connection lost';
      el('join-btn').disabled = false;
    }
  });
})();
