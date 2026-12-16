const { test } = require('node:test');
const assert = require('node:assert/strict');
const { readFileSync } = require('node:fs');
const { resolve } = require('node:path');
const vm = require('node:vm');
const script = readFileSync(resolve(__dirname, '../../main/resources/phone/point.js'), 'utf8') + '\n' + readFileSync(resolve(__dirname, '../../main/resources/phone/phone.js'), 'utf8');

// Small DOM/socket harness runs the shipped client without a frontend toolchain.
async function phone({ wakeLock, keepAwake = true, setup } = {}) {
  const elements = new Map(), sockets = [], timers = new Map();
  let now = 0, timerId = 0;
  class Element {
    constructor(tag = 'div') { this.tag = tag; this.children = []; this.events = {}; this.dataset = {}; this.style = {}; this.disabled = false; this.hidden = false; this.value = ''; this.textContent = ''; }
    addEventListener(type, fn) { this.events[type] = fn; }
    setAttribute(name, value) { this[name] = value; }
    append(...children) { this.children.push(...children); }
    replaceChildren(...children) { this.children = children; }
    querySelectorAll(tag) { return this.children.flatMap(child => [...(child.tag === tag ? [child] : []), ...child.querySelectorAll(tag)]); }
    click() { if (!this.disabled) return this.events.click?.(); }
    focus() { document.activeElement = this; }
    set innerHTML(_) { throw new Error('Untrusted text must not be interpreted as HTML'); }
  }
  const document = {
    visibilityState: 'visible', events: {}, activeElement: null,
    getElementById(id) { if (!elements.has(id)) elements.set(id, new Element()); return elements.get(id); },
    createElement(tag) { return new Element(tag); },
    addEventListener(type, fn) { this.events[type] = fn; }
  };
  class WebSocket {
    static OPEN = 1; static CLOSING = 2; static CLOSED = 3;
    constructor(url) { this.url = url; this.readyState = 0; this.sent = []; sockets.push(this); }
    send(json) { assert.equal(this.readyState, 1); this.sent.push(JSON.parse(json)); }
    open() { this.readyState = 1; this.onopen(); }
    receive(message) { this.onmessage({ data: JSON.stringify(message) }); }
    close() {
      if (this.readyState >= WebSocket.CLOSING) return;
      this.readyState = WebSocket.CLOSING;
      if (!this.stallClose) this.finishClose();
    }
    finishClose() { this.readyState = WebSocket.CLOSED; this.onclose?.(); }
  }
  const context = {
    document, window: new Element(), navigator: { wakeLock }, WebSocket, location: { protocol: 'http:', host: 'localhost:8080' }, URLSearchParams,
    fetch: async () => ({ ok: true, json: async () => ({ playerId: 'alice-id' }) }),
    setTimeout(fn, delay) { const id = ++timerId; timers.set(id, { at: now + delay, fn }); return id; },
    setInterval(fn, delay) { const id = ++timerId; timers.set(id, { at: now + delay, fn, delay }); return id; },
    clearTimeout(id) { timers.delete(id); },
    clearInterval(id) { timers.delete(id); }
  };
  const el = id => document.getElementById(id);
  el('keep-awake').checked = keepAwake;
  setup?.(context, el);
  vm.runInNewContext(script, context);
  el('name-input').value = 'Alice';
  await el('join-form').events.submit({ preventDefault() {} });
  const ready = (ws = sockets.at(-1), view = snapshot()) => { ws.open(); ws.receive({ type: 'ready', version: 1 }); ws.receive({ type: 'state', view }); return ws; };
  function advance(ms) {
    const until = now + ms;
    for (;;) {
      const next = [...timers.entries()].filter(([, timer]) => timer.at <= until).sort((a, b) => a[1].at - b[1].at)[0];
      if (!next) break;
      const [id, timer] = next;
      now = timer.at;
      if (timer.delay) timer.at += timer.delay;
      else timers.delete(id);
      timer.fn();
    }
    now = until;
  }
  return { el, ready, sockets, advance, document, window: context.window, buttons: () => el('board').querySelectorAll('button') };
}

function installStream(context, el) {
  const video = el('screen-stream');
  video.frames = 0;
  video.play = async () => { video.paused = false; };
  video.pause = () => { video.paused = true; video.events.pause(); };
  const create = context.document.createElement;
  context.document.createElement = tag => {
    if (tag !== 'canvas') return create(tag);
    const track = create('track');
    track.stop = () => { track.stopped = true; };
    return {
      getContext: () => ({ fillRect() { video.frames++; } }),
      captureStream: () => ({ getTracks: () => [track], getVideoTracks: () => [track] })
    };
  };
}

test('LAN HTTP starts a silent stream on JOIN, suspends while hidden and stops on GameOver', async () => {
  let playingAtJoin;
  const p = await phone({ setup(context, el) {
    installStream(context, el);
    const join = context.fetch;
    context.fetch = () => { playingAtJoin = el('screen-stream').paused === false; return join(); };
  } });
  const ws = p.ready(), video = p.el('screen-stream');
  assert.equal(playingAtJoin, true);
  assert.equal(video.muted, true);
  const track = video.srcObject.getTracks()[0];
  p.advance(2000);
  assert.equal(video.frames, 3);
  p.document.visibilityState = 'hidden';
  p.document.events.visibilitychange();
  assert.ok(track.stopped);
  p.advance(3000);
  assert.equal(video.frames, 3);
  p.document.visibilityState = 'visible';
  p.document.events.visibilitychange();
  const resumed = video.srcObject;
  assert.ok(resumed);
  p.document.events.click();
  assert.equal(video.srcObject, resumed);
  ws.receive({ type: 'state', view: snapshot({ revision: 6, phase: 'GameOver', board: null }) });
  assert.ok(resumed.getTracks()[0].stopped);
  p.document.events.click();
  p.advance(3000);
  assert.equal(video.srcObject, null);
});

test('a blocked stream retries on a gesture, recovers from pause and never outlives removal', async () => {
  const p = await phone({ setup(context, el) {
    installStream(context, el);
    const video = el('screen-stream'), play = video.play;
    video.play = async () => { video.play = play; throw new Error('gesture required'); };
  } });
  const ws = p.ready(), video = p.el('screen-stream');
  assert.equal(video.srcObject, null);
  p.document.events.click();
  assert.equal(video.paused, false);
  video.pause();
  assert.equal(video.srcObject, null);
  p.advance(2000);
  assert.equal(video.paused, false);
  video.srcObject.getTracks()[0].events.ended();
  ws.receive({ type: 'sessionEnded', reason: 'player_gone' });
  p.advance(3000);
  assert.equal(video.srcObject, null);
});

test('failed join and opting out leave no video or wake lock', async () => {
  const failed = await phone({ setup(context, el) {
    installStream(context, el);
    context.fetch = async () => { throw new Error('offline'); };
  } });
  failed.document.events.click();
  assert.equal(failed.el('screen-stream').srcObject, null);
  const off = await phone({ keepAwake: false, setup: installStream });
  off.ready();
  off.document.events.click();
  assert.equal(off.el('screen-stream').frames, 0);
});

test('native screen lock is preferred, reacquired on release and stale requests are released', async () => {
  const requests = [];
  const p = await phone({ setup: installStream, wakeLock: { request(type) {
    return new Promise(resolve => requests.push({ type, resolve }));
  } } });
  const ws = p.ready();
  function grant(index) {
    const lock = {
      addEventListener(type, fn) { this.onRelease = fn; },
      async release() { this.released = true; this.onRelease?.(); }
    };
    requests[index].resolve(lock);
    return lock;
  }
  assert.equal(requests[0].type, 'screen');
  p.document.events.click();
  assert.equal(requests.length, 1);
  const first = grant(0);
  await new Promise(setImmediate);
  await first.release();
  p.advance(2000);
  assert.equal(requests.length, 2);
  p.window.events.pagehide();
  p.window.events.pageshow();
  const current = grant(2), stale = grant(1);
  await new Promise(setImmediate);
  assert.equal(stale.released, true);
  assert.equal(current.released, undefined);
  ws.receive({ type: 'sessionEnded', reason: 'session_replaced' });
  p.advance(2000);
  assert.equal(current.released, true);
  assert.equal(requests.length, 3);
  assert.equal(p.el('screen-stream').frames, 0);
});
function snapshot(overrides = {}) {
  return {
    revision: 5, phase: 'ChoosingQuestion', round: 'Round 1', chooser: 'Alice',
    player: { id: 'alice-id', name: 'Alice', score: 0, role: 'chooser' },
    status: 'Choose a question', actions: { buzz: false, skip: false, select: true },
    board: { selectionTurn: 1, themes: [{ name: '<img src=x onerror=alert(1)> long theme', questions: [
      { id: 'q1', price: 100, played: false }, { id: 'q2', price: 200, played: true }
    ] }] }, ...overrides
  };
}

test('fresh identification is required; board text is safe and focus survives unrelated snapshots', async () => {
  const p = await phone();
  assert.equal(p.el('buzz').disabled, true);
  const ws = p.ready();
  assert.deepEqual(ws.sent[0], { type: 'identify', version: 1, playerId: 'alice-id' });
  const first = p.buttons()[0]; first.focus();
  assert.equal(p.buttons()[1].disabled, true);
  assert.equal(p.el('board').children[0].children[0].textContent, snapshot().board.themes[0].name);
  ws.receive({ type: 'state', view: snapshot({ revision: 6, player: { name: '<script>bad</script>', score: 10 } }) });
  assert.equal(p.buttons()[0], first);
  assert.equal(p.document.activeElement, first);
  assert.equal(p.el('greeting').textContent, '<script>bad</script>');
  assert.equal(p.el('score').textContent, '10');
});

test('only the Chooser sees prices, other players see who is choosing, and buttons stay on screen throughout the question', async () => {
  const p = await phone(), ws = p.ready();
  const chooser = '<b>Bob</b>';
  let revision = 5;
  function phase(phase) {
    ws.receive({ type: 'state', view: snapshot({ revision: ++revision, phase, board: null, chooser,
      player: { name: 'Alice', score: -200, role: 'player' }, actions: { select: false, buzz: false, skip: false } }) });
  }
  assert.equal(p.el('board').hidden, false);
  assert.equal(p.el('choosing').hidden, true);
  assert.equal(p.el('question-controls').hidden, true);
  phase('ChoosingQuestion');
  assert.equal(p.el('board').hidden, true);
  assert.equal(p.el('question-controls').hidden, true);
  assert.equal(p.el('choosing').hidden, false);
  assert.equal(p.el('chooser').textContent, chooser);
  assert.equal(p.el('score').textContent, '-200');
  for (const stage of ['RevealingQuestion', 'ShowingQuestion', 'PlayerAnswering', 'ShowingQuestion']) {
    phase(stage);
    assert.equal(p.el('question-controls').hidden, false);
    assert.equal(p.el('board').hidden, true);
    assert.equal(p.el('choosing').hidden, true);
  }
  for (const stage of ['ShowingAnswer', 'RoundEnd', 'ChoosingPlayer', 'GameOver', 'Lobby']) {
    phase(stage);
    assert.equal(p.el('question-controls').hidden, true);
    assert.equal(p.el('board').hidden, true);
    assert.equal(p.el('choosing').hidden, true);
  }
});

test('connection status requires fresh state and a disconnected phone hides the old Chooser', async () => {
  const p = await phone(), indicator = p.el('connection');
  assert.equal(indicator.dataset.state, 'connecting');
  assert.equal(p.el('question-controls').hidden, true);
  const ws = p.ready(undefined, snapshot({ board: null, chooser: 'Bob' }));
  assert.equal(indicator.dataset.state, 'connected');
  assert.equal(p.el('score').textContent, '0');
  ws.close();
  assert.equal(indicator.dataset.state, 'disconnected');
  assert.equal(p.el('choosing').hidden, true);
  p.advance(500);
  const next = p.sockets.at(-1);
  next.open();
  next.receive({ type: 'ready', version: 1 });
  assert.equal(indicator.dataset.state, 'reconnecting');
  assert.equal(indicator.textContent, 'Reconnecting…');
  next.receive({ type: 'state', view: snapshot({ board: null, chooser: 'Carol' }) });
  assert.equal(indicator.dataset.state, 'connected');
  assert.equal(p.el('chooser').textContent, 'Carol');
  assert.equal(p.el('choosing').hidden, false);
});

test('rapid selection sends once; snapshots do not discard pending commands; rejection releases controls', async () => {
  const p = await phone(), ws = p.ready();
  p.buttons()[0].click(); p.buttons()[0].click();
  assert.equal(ws.sent.length, 2);
  assert.deepEqual(ws.sent[1], { type: 'select', requestId: 1, questionId: 'q1', selectionTurn: 1 });
  ws.receive({ type: 'state', view: snapshot({ revision: 6 }) });
  assert.equal(p.buttons()[0].disabled, true);
  ws.receive({ type: 'result', requestId: 1, revision: 6, outcome: 'rejected', message: 'Stale turn' });
  assert.equal(p.buttons()[0].disabled, false);
  assert.equal(p.el('result').textContent, 'Stale turn');
});

test('accepted selection keeps the entire turn disabled until the board changes', async () => {
  const p = await phone(), ws = p.ready();
  p.buttons()[0].click();
  ws.receive({ type: 'result', requestId: 1, revision: 7, outcome: 'accepted' });
  assert.equal(p.buttons()[0].disabled, true);
  ws.receive({ type: 'state', view: snapshot({ revision: 6 }) });
  p.buttons()[0].click();
  assert.equal(ws.sent.length, 2);
  assert.equal(p.el('result').textContent, '');
  ws.receive({ type: 'state', view: snapshot({ revision: 7, board: null, phase: 'RevealingQuestion' }) });
  assert.equal(p.el('question-controls').hidden, false);
  ws.receive({ type: 'state', view: snapshot({ revision: 12, board: { ...snapshot().board, selectionTurn: 2 } }) });
  p.buttons()[0].click();
  assert.equal(ws.sent[2].selectionTurn, 2);
});

test('out of order snapshots and results cannot overwrite current UI or leave pending controls disabled', async () => {
  const p = await phone(), ws = p.ready();
  p.buttons()[0].click();
  ws.receive({ type: 'state', view: snapshot({ revision: 10, board: null, phase: 'ShowingQuestion', status: 'Buzz to answer' }) });
  ws.receive({ type: 'result', requestId: 1, revision: 6, outcome: 'accepted' });
  ws.receive({ type: 'state', view: snapshot({ revision: 8 }) });
  assert.equal(p.el('board').hidden, true);
  assert.equal(p.el('question-controls').hidden, false);
  assert.equal(p.el('choosing').hidden, true);
  assert.equal(p.el('result').textContent, '');
  ws.receive({ type: 'state', view: snapshot({ revision: 11, board: { ...snapshot().board, selectionTurn: 2 } }) });
  assert.equal(p.buttons()[0].disabled, false);
});

test('disconnect discards commands and reconnect sends only identification until a fresh snapshot', async () => {
  const p = await phone(), first = p.ready();
  p.buttons()[0].click(); first.close();
  assert.equal(p.el('join-section').hidden, true);
  assert.equal(p.buttons()[0].disabled, true);
  p.el('buzz').click();
  p.advance(1000);
  const second = p.sockets.at(-1); second.open();
  assert.deepEqual(second.sent, [{ type: 'identify', version: 1, playerId: 'alice-id' }]);
  second.receive({ type: 'ready', version: 1 });
  assert.equal(p.buttons()[0].disabled, true);
  second.receive({ type: 'state', view: snapshot({ revision: 6 }) });
  assert.equal(p.buttons()[0].disabled, false);
  assert.equal(p.el('result').textContent, '');
  first.receive({ type: 'sessionEnded', reason: 'player_gone' });
  assert.equal(p.el('join-section').hidden, true);
});

test('acknowledgement timeout resynchronizes and never replays a Buzz', async () => {
  const p = await phone(), ws = p.ready(undefined, snapshot({ board: null, phase: 'ShowingQuestion' }));
  p.el('buzz').click();
  assert.equal(ws.sent[1].type, 'buzz');
  p.advance(5000);
  assert.equal(ws.readyState, 3);
  p.advance(1000);
  const next = p.sockets.at(-1);
  p.ready(next, snapshot({ board: null, phase: 'PlayerAnswering' }));
  assert.equal(next.sent.length, 1);
  assert.equal(p.el('buzz').disabled, false);
});

test('a stalled close cannot delay recovery after a command timeout or affect the new socket', async () => {
  const p = await phone(), first = p.ready(undefined, snapshot({ board: null, phase: 'ShowingQuestion' }));
  first.stallClose = true;
  p.el('buzz').click();
  p.advance(5000);
  assert.equal(first.readyState, 2);
  assert.equal(p.el('connection').textContent, 'Disconnected');
  assert.match(p.el('result').textContent, /outcome uncertain/);
  assert.equal(p.el('skip').disabled, true);
  p.advance(500);
  assert.equal(p.sockets.length, 2);
  const next = p.ready(undefined, snapshot({ board: null, revision: 6, phase: 'ShowingQuestion' }));
  assert.deepEqual(next.sent.map(command => command.type), ['identify']);
  p.el('buzz').click();
  first.receive({ type: 'result', requestId: 1, revision: 7, outcome: 'accepted' });
  first.finishClose();
  p.advance(1000);
  assert.equal(p.sockets.length, 2);
  assert.equal(p.el('connection').textContent, 'Connected');
  assert.equal(p.el('buzz').disabled, true);
  next.receive({ type: 'result', requestId: 1, revision: 7, outcome: 'accepted' });
  assert.equal(p.el('buzz').disabled, false);
});

test('identification timeout reconnects without waiting for close or trusting late messages', async () => {
  const p = await phone(), first = p.sockets[0];
  first.stallClose = true;
  first.open();
  p.advance(10000);
  assert.equal(first.readyState, 2);
  first.receive({ type: 'sessionEnded', reason: 'player_gone' });
  p.advance(500);
  assert.equal(p.sockets.length, 2);
  assert.equal(p.el('join-section').hidden, true);
  p.ready();
  assert.equal(p.buttons()[0].disabled, false);
});

test('Buzz remains immediate for Late Buzzes and reopening before the enabling snapshot', async () => {
  const p = await phone(), ws = p.ready(undefined, snapshot({ board: null, phase: 'PlayerAnswering', paused: true }));
  assert.equal(p.el('buzz').disabled, false);
  p.el('buzz').click();
  ws.receive({ type: 'result', requestId: 1, revision: 5, outcome: 'late_buzz' });
  assert.equal(p.el('result').textContent, 'Late Buzz recorded');
  assert.equal(p.el('buzz').disabled, false);
  ws.receive({ type: 'state', view: snapshot({ revision: 6, board: null, phase: 'ShowingQuestion' }) });
  assert.equal(p.el('result').textContent, '');
  p.el('buzz').click();
  assert.equal(ws.sent[2].requestId, 2);
});

test('confirmed removal returns to joining and cancels reconnection', async () => {
  const p = await phone(), ws = p.ready();
  ws.receive({ type: 'sessionEnded', reason: 'session_replaced' });
  assert.equal(p.el('join-section').hidden, false);
  assert.equal(p.el('game').hidden, true);
  assert.match(p.el('join-error').textContent, /Join again/);
  p.advance(30000);
  assert.equal(p.sockets.length, 1);
});

function auctionView(revision, fields = {}, overrides = {}) {
  const auction = { stage: 'BIDDING', turnId: 'opening', bidder: 'Alice', remaining: 30,
    minimum: 100, maximum: 550, step: 100, canPass: false, ...fields };
  return snapshot({ revision, phase: 'Auction', board: null, auction, status: 'Your turn to bid',
    actions: { bid: !!auction.turnId, pass: auction.canPass }, ...overrides });
}

test('auction edits stay local across ticks and pause; only Bid sends the chosen amount', async () => {
  const p = await phone(), ws = p.ready(undefined, auctionView(5));
  const input = p.el('bid-amount'), bid = p.el('bid'), pass = p.el('pass');
  assert.ok(p.el('question-controls').hidden && !pass.hidden && pass.disabled);
  pass.click();
  assert.equal(ws.sent.length, 1);
  assert.equal(input.value, '100');
  assert.ok(p.el('bid-minus').disabled);
  p.el('bid-plus').click();
  assert.equal(input.value, '200');
  for (const value of ['99', '150', '200.0', '1e2', '600']) {
    input.value = value;
    input.events.input();
    assert.ok(bid.disabled);
  }
  input.value = '300';
  input.events.input();
  ws.receive({ type: 'state', view: auctionView(6, { remaining: 29 }) });
  ws.receive({ type: 'state', view: auctionView(7, { remaining: 29 }, { paused: true, actions: {} }) });
  assert.ok(input.disabled && bid.disabled && p.el('bid-plus').disabled && p.el('bid-all-in').disabled);
  bid.click();
  ws.receive({ type: 'state', view: auctionView(8, { remaining: 29 }) });
  assert.equal(input.value, '300');
  p.el('bid-all-in').click();
  assert.equal(input.value, '550');
  p.el('bid-minus').click();
  assert.equal(input.value, '500');
  input.value = '550';
  input.events.input();
  assert.equal(ws.sent.length, 1);
  bid.click();
  assert.deepEqual(ws.sent[1], { type: 'bid', requestId: 1, turnId: 'opening', amount: 550 });
  ws.receive({ type: 'result', requestId: 1, outcome: 'accepted', revision: 10 });
  ws.receive({ type: 'state', view: auctionView(9) });
  bid.click();
  assert.equal(ws.sent.length, 2);
});

test('All in only needs confirmation, Pass and Bid lock each other for exactly one turn', async () => {
  const turn = { turnId: 'second', minimum: 550, canPass: true, leader: 'Bob', bid: 500, allIn: true };
  const p = await phone(), ws = p.ready(undefined, auctionView(5, turn));
  const input = p.el('bid-amount'), bid = p.el('bid'), pass = p.el('pass');
  assert.equal(input.value, '550');
  assert.ok(input.readOnly && p.el('bid-minus').disabled && p.el('bid-plus').disabled);
  assert.equal(ws.sent.length, 1);
  bid.click();
  pass.click();
  assert.equal(ws.sent.length, 2);
  ws.receive({ type: 'result', requestId: 1, outcome: 'rejected', revision: 5 });
  pass.click();
  bid.click();
  assert.deepEqual(ws.sent[2], { type: 'pass', requestId: 2, turnId: 'second' });
  assert.equal(ws.sent.length, 3);
  ws.receive({ type: 'result', requestId: 2, outcome: 'accepted', revision: 6 });
  assert.ok(bid.disabled && pass.disabled);
});

test('auction reconnect discards drafts and delayed results cannot lock a new circuit', async () => {
  const p = await phone(), first = p.ready(undefined, auctionView(5));
  p.el('bid-plus').click();
  first.close();
  assert.ok(p.el('auction').hidden && p.el('bid').disabled);
  p.advance(500);
  const ws = p.ready(undefined, auctionView(6));
  assert.equal(ws.sent.length, 1);
  assert.equal(p.el('bid-amount').value, '100');
  p.el('bid').click();
  ws.receive({ type: 'state', view: auctionView(11, { turnId: 'again', minimum: 300, canPass: true }) });
  ws.receive({ type: 'result', requestId: 1, outcome: 'accepted', revision: 7 });
  assert.equal(p.el('bid-amount').value, '300');
  p.el('bid').click();
  assert.deepEqual(ws.sent[2], { type: 'bid', requestId: 2, turnId: 'again', amount: 300 });
  ws.close();
  p.advance(500);
  const restored = p.ready(undefined, auctionView(12, { turnId: null, bidder: 'Bob' }, { status: 'Bob is bidding' }));
  assert.equal(restored.sent.length, 1);
  assert.ok(p.el('bid-controls').hidden);
});

test('a passed player sees public auction state through the direct answer without any game controls', async () => {
  const p = await phone(), ws = p.ready(undefined, auctionView(5, { canPass: true, turnId: 'turn' }));
  p.el('pass').click();
  const publicState = { turnId: null, bidder: '<Bob>', leader: 'Carol', bid: 300, remaining: 19 };
  ws.receive({ type: 'state', view: auctionView(6, publicState, { status: '<Bob> is bidding' }) });
  assert.equal(p.el('auction-status').textContent, '<Bob> is bidding');
  assert.equal(p.el('auction-clock').textContent, '19 s');
  assert.equal(p.el('auction-lead-label').textContent, 'Leading');
  assert.equal(p.el('auction-leader').textContent, 'Carol');
  assert.equal(p.el('auction-bid').textContent, '300');
  assert.ok(p.el('auction-all-in').hidden);
  assert.ok(p.el('bid-controls').hidden && p.el('bid').disabled && p.el('pass').disabled);
  const winner = { ...publicState, bidder: null, leader: '<Bob>', bid: 400, allIn: true, stage: 'WINNER', remaining: 3 };
  ws.receive({ type: 'state', view: auctionView(7, winner, { status: 'Auction won' }) });
  assert.equal(p.el('auction-lead-label').textContent, 'Winner');
  assert.equal(p.el('auction-leader').textContent, '<Bob>');
  assert.equal(p.el('auction-bid').textContent, '400');
  assert.equal(p.el('auction-all-in').hidden, false);
  ws.receive({ type: 'state', view: auctionView(8, { ...winner, stage: 'ANSWER', remaining: 25 },
    { phase: 'PlayerAnswering', status: '<Bob> is answering' }) });
  assert.equal(p.el('auction-status').textContent, '<Bob> is answering');
  assert.ok(p.el('question-controls').hidden && p.el('choice').hidden && p.el('point').hidden);
  p.el('buzz').click();
  p.el('skip').click();
  assert.equal(ws.sent.length, 2);
  ws.receive({ type: 'state', view: snapshot({ revision: 9, phase: 'ShowingQuestion', board: null }) });
  assert.ok(p.el('auction').hidden);
  assert.equal(p.el('question-controls').hidden, false);
  assert.equal(p.el('buzz').disabled, false);
});

function finalView(revision, fields = {}, phase = 'FinalAnswering') {
  return snapshot({ revision, phase, board: null, chooser: null, status: phase,
    actions: { draft: true, submit: true, confirmStake: true, removeTheme: true },
    finalRound: { step: 'step', themes: [], draft: '', version: 0, ...fields } });
}

test('final theme IDs survive duplicate names and All in needs confirmation', async () => {
  const p = await phone();
  const themes = [0, 2].map(id => ({ id, name: '<img>' }));
  const ws = p.ready(undefined, finalView(5, { themes, draft: null }, 'FinalThemeElimination'));
  const button = p.el('final-themes').children[1];
  assert.equal(button.textContent, '3. <img>');
  button.click();
  button.click();
  assert.deepEqual(ws.sent[1], { type: 'removeTheme', step: 'step', requestId: 1, themeId: 2 });
  ws.receive({ type: 'state', view: finalView(6, { limit: 12, step: 'bet', draft: null }, 'FinalBetting') });
  button.click();
  p.el('stake').value = '12.5';
  p.el('stake').events.input();
  assert.ok(p.el('confirm-stake').disabled);
  p.el('all-in').click();
  assert.equal(p.el('stake').value, '12');
  assert.equal(ws.sent.length, 2);
  p.el('confirm-stake').click();
  assert.deepEqual(ws.sent[2], { type: 'confirmStake', step: 'bet', requestId: 2, amount: 12 });
});

test('typing survives ticks and a pending draft cannot replace the submitted text', async () => {
  const p = await phone();
  const ws = p.ready(undefined, finalView(5));
  const input = p.el('final-text');
  input.focus();
  for (let i = 0; i < 10; i++) { input.value += 'x'; input.events.input(); }
  input.selectionStart = 3;
  ws.receive({ type: 'state', view: finalView(6) });
  assert.equal(input.selectionStart, 3);
  assert.equal(p.document.activeElement, input);
  p.advance(250);
  assert.equal(ws.sent.length, 2);
  assert.deepEqual(ws.sent[1], { type: 'draft', requestId: 1, text: 'xxxxxxxxxx', step: 'step', version: 1 });
  input.value = 'current';
  input.events.input();
  p.el('submit-answer').click();
  assert.deepEqual(ws.sent[2], { type: 'submit', requestId: 2, text: 'current', step: 'step', version: 2 });
  ws.receive({ type: 'state', view: finalView(7, { draft: 'xxxxxxxxxx', version: 1 }) });
  assert.equal(input.value, 'current');
  ws.receive({ type: 'result', requestId: 2, outcome: 'accepted', revision: 8 });
  assert.ok(input.disabled);
  ws.receive({ type: 'state', view: finalView(8, { draft: null, locked: true }) });
  assert.ok(p.el('answering').hidden);
  assert.equal(input.value, '');
  p.advance(500);
  assert.equal(ws.sent.length, 3);
});

test('only the host draft returns on reconnect and clearing it is saved once', async () => {
  const p = await phone();
  const ws = p.ready(undefined, finalView(5));
  const input = p.el('final-text');
  input.value = 'unsent';
  input.events.input();
  ws.close();
  p.advance(500);
  const next = p.ready(undefined, finalView(7, { draft: 'saved', version: 4 }));
  p.advance(500);
  assert.equal(next.sent.length, 1);
  assert.equal(input.value, 'saved');
  input.value = '';
  input.events.input();
  p.advance(250);
  assert.equal(next.sent[1].version, 5);
  assert.equal(next.sent[1].text, '');
  next.receive({ type: 'result', requestId: 1, outcome: 'accepted', revision: 8 });
  p.advance(500);
  next.receive({ type: 'state', view: finalView(8, { version: 5 }) });
  assert.equal(p.el('save-status').dataset.saved, 'true');
  assert.equal(next.sent.length, 2);
});

test('a pause keeps local edits but a conflated jump to another final discards them', async () => {
  const p = await phone();
  const ws = p.ready(undefined, finalView(5, { roundIndex: 1 }));
  const input = p.el('final-text');
  input.value = 'only in round one';
  input.events.input();
  ws.receive({ type: 'state', view: { ...finalView(6, { roundIndex: 1, step: 'pause' }), paused: true } });
  assert.ok(input.disabled);
  p.advance(300);
  assert.equal(ws.sent.length, 1);
  ws.receive({ type: 'state', view: finalView(7, { roundIndex: 1, step: 'resume' }) });
  assert.equal(input.value, 'only in round one');
  ws.receive({ type: 'state', view: finalView(15, { roundIndex: 2, step: 'new' }) });
  assert.equal(input.value, '');
  p.advance(300);
  assert.equal(ws.sent.length, 1);
});

test('a conflicting edit from another tab is never overwritten by the draft timer', async () => {
  const p = await phone();
  const ws = p.ready(undefined, finalView(5));
  const input = p.el('final-text');
  input.value = 'local text';
  input.events.input();
  ws.receive({ type: 'state', view: finalView(6, { draft: 'other tab', version: 1 }) });
  p.advance(500);
  assert.equal(ws.sent.length, 1);
  assert.equal(input.value, 'local text');
  assert.match(p.el('save-status').textContent, /Not saved/);
  p.el('submit-answer').click();
  assert.equal(ws.sent[1].version, 2);
  assert.equal(ws.sent[1].text, 'local text');
});

const optionList = [
  { id: 0, label: '<img>'.repeat(50), text: 'Жёлтый 猫' },
  { id: 1, label: 'Б', text: 'Жёлтый 猫' }
];
function choiceView(revision, fields = {}) {
  return snapshot({ revision, phase: 'PlayerAnswering', board: null, actions: { submit: true },
    choice: { questionId: 'q', attemptId: 'a', locked: false, options: optionList, ...fields } });
}
function checkRadio(input) {
  assert.equal(input.type, 'radio');
  assert.equal(input.disabled, false);
  input.checked = true;
  input.events.change();
}

test('auction winner gets a direct choice without Buzz or another bid', async () => {
  const p = await phone(), ws = p.ready(undefined, auctionView(5, { turnId: null, stage: 'WINNER' }));
  assert.ok(p.el('choice').hidden && p.el('bid-controls').hidden);
  ws.receive({ type: 'state', view: { ...choiceView(6), auction: { stage: 'ANSWER', leader: 'Alice', bid: 400 } } });
  assert.ok(p.el('auction').hidden && p.el('question-controls').hidden);
  checkRadio(p.el('choice-options').querySelectorAll('input')[1]);
  p.el('submit-choice').click();
  assert.deepEqual(ws.sent[1], { type: 'submit', requestId: 1, questionId: 'q', attemptId: 'a', optionId: 1 });
});

test('choice stays local through ticks and pause, pending and accepted submits cannot repeat', async () => {
  const p = await phone(), ws = p.ready(undefined, choiceView(5));
  const list = p.el('choice-options'), submit = p.el('submit-choice');
  assert.ok(p.el('question-controls').hidden);
  assert.ok(submit.disabled);
  const [first, second] = list.querySelectorAll('input');
  assert.equal(list.children[0].children[1].textContent, optionList[0].label);
  assert.equal(list.children[0].children[2].textContent, 'Жёлтый 猫');
  checkRadio(first);
  checkRadio(second);
  second.focus();
  ws.receive({ type: 'state', view: choiceView(6) });
  assert.equal(list.querySelectorAll('input')[1], p.document.activeElement);
  ws.receive({ type: 'state', view: { ...choiceView(7), paused: true } });
  assert.ok(second.disabled && submit.disabled);
  submit.click();
  assert.equal(ws.sent.length, 1);
  ws.receive({ type: 'state', view: choiceView(8) });
  assert.ok(second.checked);
  submit.click();
  assert.match(p.el('choice-status').textContent, /Submitting/);
  assert.ok(second.disabled && submit.disabled);
  ws.receive({ type: 'result', requestId: 1, outcome: 'rejected', revision: 8 });
  assert.equal(submit.disabled, false);
  submit.click();
  assert.deepEqual(ws.sent[2], { type: 'submit', requestId: 2, questionId: 'q', attemptId: 'a', optionId: 1 });
  ws.receive({ type: 'result', requestId: 2, outcome: 'accepted', revision: 9 });
  submit.click();
  assert.equal(ws.sent.length, 3);
  assert.match(p.el('choice-status').textContent, /submitted/);
  assert.equal(list.children.length, 0);
  ws.receive({ type: 'state', view: choiceView(12, { attemptId: 'new' }) });
  assert.ok(submit.disabled);
  assert.notEqual(list.querySelectorAll('input')[1], second);
});

test('a lost option result reconnects to the lock without resending or showing a local choice', async () => {
  const p = await phone(), ws = p.ready(undefined, choiceView(5));
  checkRadio(p.el('choice-options').querySelectorAll('input')[0]);
  p.el('submit-choice').click();
  assert.equal(ws.sent[1].optionId, 0);
  p.advance(5000);
  assert.ok(p.el('submit-choice').disabled);
  p.advance(500);
  const next = p.ready(undefined, { ...choiceView(6, { locked: true, options: [], verdict: 'correct' }),
    phase: 'ShowingAnswer', status: 'Correct' });
  assert.equal(next.sent.length, 1);
  assert.equal(p.el('choice-options').children.length, 0);
  assert.equal(p.el('choice-status').textContent, 'Correct');
  assert.equal(p.el('choice-status').dataset.verdict, 'correct');
  assert.equal(p.el('choice-help').textContent, '');
});

test('a wrong verdict arriving before the submit result clears on the next attempt', async () => {
  const p = await phone(), ws = p.ready(undefined, choiceView(5));
  checkRadio(p.el('choice-options').querySelectorAll('input')[1]);
  p.el('submit-choice').click();
  ws.receive({ type: 'state', view: { ...choiceView(6, { locked: true, options: [], verdict: 'wrong' }),
    phase: 'ShowingRejectedOption', status: 'Wrong' } });
  ws.receive({ type: 'result', requestId: 1, outcome: 'accepted', revision: 6 });
  assert.equal(p.el('choice-status').textContent, 'Wrong');
  assert.equal(p.el('choice-status').dataset.verdict, 'wrong');
  assert.ok(p.el('submit-choice').hidden);
  ws.receive({ type: 'state', view: choiceView(12, { attemptId: 'fresh' }) });
  assert.equal(p.el('choice-status').dataset.verdict, '');
  assert.equal(p.el('choice-status').textContent, 'Choose one answer');
});

test('final choice survives a step change on pause and never sends a text draft', async () => {
  function view(revision, step) {
    return { ...finalView(revision, { step, draft: null, roundIndex: 1 }),
      choice: choiceView(revision, { attemptId: null }).choice };
  }
  const p = await phone(), ws = p.ready(undefined, view(5, 'start'));
  assert.ok(p.el('final').hidden);
  checkRadio(p.el('choice-options').querySelectorAll('input')[0]);
  ws.receive({ type: 'state', view: { ...view(6, 'paused'), paused: true } });
  p.advance(1000);
  ws.receive({ type: 'state', view: view(7, 'resumed') });
  p.el('submit-choice').click();
  assert.deepEqual(ws.sent[1], { type: 'submit', requestId: 1, questionId: 'q', step: 'resumed', version: 1, optionId: 0 });
  ws.receive({ type: 'state', view: finalView(9, { draft: null, locked: true }, 'FinalReview') });
  ws.receive({ type: 'result', requestId: 1, outcome: 'accepted', revision: 8 });
  assert.ok(p.el('choice').hidden);
  assert.equal(p.el('choice-options').children.length, 0);
});

function pointView(revision, fields = {}) {
  return snapshot({ revision, phase: 'PlayerAnswering', board: null, actions: { submit: true },
    point: { questionId: 'q', attemptId: 'attempt', imageRef: 'original', locked: false, ...fields } });
}

async function pointPhone(view = pointView(5)) {
  const p = await phone();
  const stage = p.el('point-stage');
  const bounds = { top: 25, left: 15, width: 300, height: 300 };
  stage.getBoundingClientRect = () => bounds;
  const layer = p.el('point-layer');
  layer.getBoundingClientRect = () => ({
    left: bounds.left + parseFloat(layer.style.left), top: bounds.top + parseFloat(layer.style.top),
    width: parseFloat(layer.style.width), height: parseFloat(layer.style.height)
  });
  stage.setPointerCapture = () => {};
  const ws = p.ready(undefined, view);
  const img = () => p.el('point-layer').querySelectorAll('img')[0];
  function load(width, height) {
    Object.assign(img(), { naturalWidth: width, naturalHeight: height });
    img().events.load();
  }
  function pointer(action, id, x, y) {
    stage.events['pointer' + action]({ pointerId: id, button: 0, clientX: x + bounds.left, clientY: y + bounds.top });
  }
  function tap(x, y) {
    pointer('down', 1, x, y);
    pointer('up', 1, x, y);
  }
  return { ...p, ws, img, load, pointer, tap, bounds, marker: p.el('point-marker'), submit: p.el('submit-point') };
}

test('tap ignores fitted margins, moves the marker, survives rotation and submits only normalized coordinates', async () => {
  const p = await pointPhone();
  assert.ok(p.el('question-controls').hidden && p.submit.disabled);
  assert.equal(p.img().src, '/point-image/original');
  p.load(600, 300);
  p.tap(100, 74);
  assert.ok(p.submit.disabled);
  p.tap(0, 75);
  assert.equal(p.marker.style.left, '0%');
  assert.equal(p.marker.style.top, '0%');
  p.tap(300, 225);
  assert.equal(p.marker.style.left, '100%');
  assert.equal(p.marker.style.top, '100%');
  p.tap(75, 150);
  Object.assign(p.bounds, { width: 600, height: 200 });
  p.window.events.resize();
  assert.equal(p.marker.style.left, '25%');
  assert.equal(p.marker.style.top, '50%');
  assert.equal(p.el('point-layer').style.left, '100px');
  p.tap(99, 100);
  p.submit.click();
  p.submit.click();
  assert.equal(p.ws.sent.length, 2);
  assert.match(p.el('point-status').textContent, /Submitting/);
  assert.deepEqual(p.ws.sent[1], { type: 'submit', requestId: 1, questionId: 'q', attemptId: 'attempt', x: 0.25, y: 0.5 });
  p.ws.receive({ type: 'result', requestId: 1, outcome: 'accepted', revision: 6 });
  p.ws.receive({ type: 'state', view: pointView(6, { imageRef: null, locked: true }) });
  assert.match(p.el('point-status').textContent, /submitted/);
  assert.ok(!p.img() && p.marker.hidden);
  p.ws.receive({ type: 'state', view: pointView(7, { attemptId: 'b', imageRef: 'next' }) });
  p.load(150, 300);
  p.tap(74, 100);
  assert.ok(p.submit.disabled && p.marker.hidden);
  assert.equal(p.img().src, '/point-image/next');
});

test('pinch and pan do not place a marker and the next tap undoes both transforms', async () => {
  const p = await pointPhone();
  p.load(1000, 1000);
  p.pointer('down', 1, 100, 150);
  p.pointer('down', 2, 200, 150);
  p.pointer('move', 1, 50, 150);
  p.pointer('move', 2, 250, 150);
  p.pointer('up', 2, 250, 150);
  p.pointer('up', 1, 50, 150);
  assert.equal(p.el('point-layer').style.width, '600px');
  p.pointer('down', 1, 100, 150);
  p.pointer('move', 1, 175, 75);
  p.pointer('up', 1, 175, 75);
  assert.ok(p.submit.disabled);
  p.tap(75, 225);
  p.submit.click();
  assert.equal(p.ws.sent[1].x, 0.25);
  assert.equal(p.ws.sent[1].y, 0.75);
});

test('final image retry and pause keep the same question, only Submit sends a point with the latest step', async () => {
  const view = (revision, step) => ({ ...finalView(revision, { step, draft: null }),
    point: pointView(revision, { attemptId: null }).point });
  const p = await pointPhone(view(5, 'start'));
  const first = p.img();
  first.events.error();
  assert.ok(!p.el('point-retry').hidden && p.el('final').hidden);
  p.el('point-retry').click();
  assert.notEqual(first, p.img());
  p.load(100, 200);
  first.events.error();
  p.tap(150, 225);
  p.ws.receive({ type: 'state', view: view(6, 'start') });
  p.ws.receive({ type: 'state', view: { ...view(7, 'pause'), paused: true } });
  p.tap(75, 0);
  p.submit.click();
  p.advance(1000);
  assert.equal(p.ws.sent.length, 1);
  p.ws.receive({ type: 'state', view: view(8, 'resume') });
  p.submit.click();
  assert.deepEqual(p.ws.sent[1], { type: 'submit', requestId: 1, questionId: 'q', step: 'resume', version: 1, x: 0.5, y: 0.75 });
  p.ws.receive({ type: 'state', view: finalView(9, { draft: null, locked: true }, 'FinalReview') });
  p.ws.receive({ type: 'result', requestId: 1, outcome: 'accepted', revision: 9 });
  assert.ok(p.el('point').hidden && !p.img());
});

test('lost point acknowledgement reconnects to a clean lock without a replay', async () => {
  const p = await pointPhone();
  p.load(300, 300);
  p.tap(250, 150);
  p.submit.click();
  p.advance(5500);
  const ws = p.ready(undefined, pointView(6, { imageRef: null, locked: true }));
  assert.equal(ws.sent.length, 1);
  assert.ok(p.submit.disabled && !p.img());
  assert.match(p.el('point-status').textContent, /submitted/);
});

test('a rejected point can be moved and a fresh connection restores no unsubmitted marker', async () => {
  const p = await pointPhone();
  p.load(100, 100);
  p.tap(75, 150);
  p.submit.click();
  p.ws.receive({ type: 'result', requestId: 1, outcome: 'rejected', revision: 5 });
  assert.equal(p.submit.disabled, false);
  p.tap(150, 150);
  assert.equal(p.marker.style.left, '50%');
  p.ws.close();
  p.advance(500);
  const ws = p.ready(undefined, pointView(6, { imageRef: 'replacement' }));
  p.load(100, 100);
  assert.ok(p.marker.hidden && p.submit.disabled);
  assert.equal(ws.sent.length, 1);
});
