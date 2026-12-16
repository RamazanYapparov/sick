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
  let keepAwake = false, screenSession = null, screenRetry = null;
  const video = el('screen-stream');

  function releaseScreen() {
    clearTimeout(screenRetry);
    const session = screenSession;
    screenSession = null;
    if (session?.lock && !session.lock.released) session.lock.release().catch(() => {});
    if (session?.stream) {
      clearInterval(session.frames);
      video.pause();
      video.srcObject = null;
      video.hidden = true;
      for (const track of session.stream.getTracks()) track.stop();
    }
  }

  function stopKeepingAwake() {
    keepAwake = false;
    releaseScreen();
  }

  function retryScreen(session, delay = 2000) {
    if (screenSession !== session) return;
    releaseScreen();
    screenRetry = setTimeout(requestScreen, delay);
  }

  async function requestScreen() {
    if (!keepAwake || screenSession || document.visibilityState !== 'visible') return;
    clearTimeout(screenRetry);
    const session = {};
    screenSession = session;
    const retry = () => retryScreen(session);
    try {
      if (navigator.wakeLock?.request) {
        const lock = await navigator.wakeLock.request('screen');
        // The tab may have been hidden or the game replaced during the request.
        if (screenSession !== session) return await lock.release();
        session.lock = lock;
        lock.addEventListener('release', retry);
        if (lock.released) retry();
        return;
      }

      // LAN HTTP lacks Screen Wake Lock. Chromium keeps a playing MediaStream
      // awake on a visible page. Generate just one solid frame per second locally.
      const canvas = document.createElement('canvas');
      if (!canvas.captureStream) return;
      canvas.width = canvas.height = 8;
      const context = canvas.getContext('2d');
      context.fillStyle = '#17243b';
      const paint = () => context.fillRect(0, 0, canvas.width, canvas.height);
      session.stream = canvas.captureStream();
      session.stream.getVideoTracks()[0].addEventListener('ended', retry);
      video.muted = true;
      video.hidden = false;
      video.srcObject = session.stream;
      paint();
      session.frames = setInterval(paint, 1000);
      await video.play();
    } catch (_) {
      // A browser may require another user gesture. Never block joining or Buzz.
      if (navigator.wakeLock?.request) retryScreen(session, 15000);
      else if (screenSession === session) releaseScreen();
    }
  }

  video.addEventListener('pause', () => {
    if (video.paused && screenSession?.stream) retryScreen(screenSession);
  });
  document.addEventListener('click', requestScreen);
  window.addEventListener('pagehide', releaseScreen);
  window.addEventListener('pageshow', requestScreen);
  document.addEventListener('visibilitychange', () => {
    if (document.visibilityState !== 'visible') return releaseScreen();
    requestScreen();
    if (playerId && (!socket || socket.readyState === WebSocket.CLOSED)) connect();
  });

  function connected() {
    return socket && socket.readyState === WebSocket.OPEN && identified && fresh;
  }
  function hasPending(type, turnId) {
    for (const command of pending.values()) {
      if (command.type === type && command.turnId === turnId) return true;
    }
    return false;
  }
  function canSelect() {
    return connected() && view.board && view.actions.select &&
      view.board.selectionTurn !== selectedTurn && !hasPending('select');
  }
  function clearPending() {
    for (const command of pending.values()) clearTimeout(command.timer);
    pending.clear();
  }

  const amount = el('bid-amount'), bid = el('bid'), pass = el('pass');
  const minus = el('bid-minus'), plus = el('bid-plus'), allIn = el('bid-all-in');
  let bidTurn = null, decidedTurn = null;

  function renderAuction() {
    const a = connected() && !view.choice && !view.point && view.auction;
    el('auction').hidden = !a;
    const turn = a && a.turnId;
    el('bid-controls').hidden = !turn;
    if (!turn) {
      bidTurn = decidedTurn = null;
      amount.value = '';
      amount.disabled = bid.disabled = pass.disabled = minus.disabled = plus.disabled = allIn.disabled = true;
    }
    if (!a) return;
    const status = view.paused && a.bidder ? 'Paused · ' + a.bidder + ' is bidding' : view.status;
    if (el('auction-status').textContent !== status) el('auction-status').textContent = status;
    el('auction-clock').textContent = a.remaining == null ? '' : a.remaining + ' s';
    const settled = ['WINNER', 'ANSWER', 'RESULT'].includes(a.stage);
    el('auction-lead').hidden = a.bid == null && a.stage !== 'BIDDING';
    el('auction-lead-label').textContent = a.bid == null ? 'No bids yet' : settled ? 'Winner' : 'Leading';
    el('auction-leader').textContent = a.leader ?? '';
    el('auction-bid').textContent = String(a.bid ?? '');
    el('auction-all-in').hidden = !a.allIn;
    if (!turn) return;

    // Ticks, score edits and pause leave the input (including partial edits) alone.
    if (bidTurn !== turn) {
      bidTurn = turn;
      amount.value = String(a.minimum);
    }
    const locked = view.paused || turn === decidedTurn || hasPending('bid', turn) || hasPending('pass', turn);
    const onlyAllIn = a.minimum === a.maximum;
    const value = Number(amount.value);
    const valid = /^[0-9]+$/.test(amount.value) && value >= a.minimum && value <= a.maximum &&
      (value === a.maximum || value % a.step === 0);
    amount.disabled = locked || !view.actions.bid;
    amount.readOnly = onlyAllIn;
    allIn.disabled = amount.disabled || onlyAllIn;
    minus.disabled = amount.disabled || !valid || value <= a.minimum;
    plus.disabled = amount.disabled || !valid || value + a.step > a.maximum;
    bid.disabled = amount.disabled || !valid;
    pass.disabled = locked || !view.actions.pass;
  }

  amount.addEventListener('input', renderAuction);
  function setBid(value) {
    amount.value = String(value);
    renderAuction();
  }
  minus.addEventListener('click', () => {
    // From an off-step All in, return to the highest ordinary bid.
    const step = view.auction.step;
    setBid(Math.floor((Number(amount.value) - 1) / step) * step);
  });
  plus.addEventListener('click', () => setBid(Number(amount.value) + view.auction.step));
  allIn.addEventListener('click', () => setBid(view.auction.maximum));
  bid.addEventListener('click', () => sendCommand('bid', { turnId: bidTurn, amount: Number(amount.value) }));
  pass.addEventListener('click', () => sendCommand('pass', { turnId: bidTurn }));

  const stake = el('stake'), editor = el('final-text');
  let finalIndex = null, themeStep = null, completedStep = null;
  let edit = null, draftTimer = null;

  function resetFinal() {
    clearTimeout(draftTimer);
    draftTimer = edit = finalIndex = themeStep = completedStep = null;
    editor.value = stake.value = '';
    el('final-themes').replaceChildren();
    el('final').hidden = true;
  }

  function allowed(type) {
    const f = view?.finalRound;
    return connected() && f && view.actions[type] && !view.paused &&
      completedStep !== f.step && !hasPending(type);
  }

  function renderFinal() {
    const f = view?.finalRound;
    if (!f || view.choice || view.point || !connected()) {
      if (!el('final').hidden) resetFinal();
      return;
    }
    // A slow connection can miss all intermediate snapshots between consecutive finals.
    if (finalIndex !== f.roundIndex) resetFinal();
    finalIndex = f.roundIndex;
    el('final').hidden = false;
    el('final-status').textContent = view.status;
    const themes = el('final-themes');
    if (themeStep !== f.step) {
      themeStep = f.step;
      themes.replaceChildren();
      for (const theme of f.themes) {
        const button = document.createElement('button');
        button.type = 'button';
        button.textContent = (theme.id + 1) + '. ' + theme.name;
        button.addEventListener('click', () => {
          if (allowed('removeTheme') && f.step === view.finalRound.step)
            sendCommand('removeTheme', { step: f.step, themeId: theme.id });
        });
        themes.append(button);
      }
    }
    for (const button of themes.querySelectorAll('button')) button.disabled = !allowed('removeTheme');

    const betting = f.limit != null && !f.confirmed;
    el('betting').hidden = !betting;
    if (!betting) stake.value = '';
    else {
      el('stake-label').textContent = 'Stake (1–' + f.limit + ')';
      stake.disabled = el('all-in').disabled = !allowed('confirmStake');
      el('confirm-stake').disabled = stake.disabled || !validStake();
    }

    // Keep the same textarea and selection through ticks, other players' edits and acknowledgements.
    el('answering').hidden = f.draft == null;
    if (f.draft == null) {
      clearTimeout(draftTimer);
      draftTimer = edit = null;
      editor.value = '';
      return;
    }
    if (!edit) {
      editor.value = f.draft;
      edit = { version: f.version, dirty: false, conflict: false };
    } else if (f.version > edit.version) {
      // Another tab saved first. Don't silently resubmit a stale local edit.
      if (edit.dirty && editor.value !== f.draft) edit.conflict = true;
      else if (editor.value !== f.draft) editor.value = f.draft;
      edit.version = f.version;
    }
    if (f.version === edit.version && editor.value === f.draft) edit.dirty = edit.conflict = false;
    editor.disabled = el('submit-answer').disabled = !allowed('submit');
    const status = el('save-status');
    status.dataset.saved = String(!edit.dirty && f.version > 0);
    status.textContent = edit.conflict ? 'Not saved. Edit again or submit this text.' :
      edit.dirty ? 'Changes not yet saved' : f.version ? 'Saved on host' : 'No draft saved';
    scheduleDraft();
  }

  function validStake() {
    return /^[0-9]+$/.test(stake.value) && Number(stake.value) >= 1 && Number(stake.value) <= view.finalRound.limit;
  }
  stake.addEventListener('input', renderFinal);
  el('all-in').addEventListener('click', () => {
    if (!allowed('confirmStake')) return;
    stake.value = String(view.finalRound.limit);
    renderFinal();
  });
  el('confirm-stake').addEventListener('click', () => {
    if (allowed('confirmStake') && validStake())
      sendCommand('confirmStake', { step: view.finalRound.step, amount: Number(stake.value) });
  });

  // At most four drafts per second and one outstanding draft. A submit bypasses the delay.
  function scheduleDraft() {
    if (draftTimer != null || !edit?.dirty || edit.conflict || !allowed('draft') || hasPending('submit')) return;
    if (edit.version !== view.finalRound.version) return; // Wait for the saved snapshot too.
    draftTimer = setTimeout(() => {
      draftTimer = null;
      if (edit?.dirty && !edit.conflict && allowed('draft') && !hasPending('submit')) writeAnswer('draft');
    }, 250);
  }
  function writeAnswer(type) {
    clearTimeout(draftTimer);
    draftTimer = null;
    sendCommand(type, { step: view.finalRound.step, version: ++edit.version, text: editor.value });
  }
  editor.addEventListener('input', () => {
    if (!edit || editor.disabled) return;
    edit.dirty = true;
    edit.conflict = false;
    renderFinal();
  });
  el('submit-answer').addEventListener('click', () => {
    if (edit && allowed('submit')) writeAnswer('submit');
  });

  function finalResult(command, message) {
    if (!command.step || !view?.finalRound || command.finalIndex !== finalIndex) return;
    if (message.outcome === 'accepted') {
      if (command.type !== 'draft') completedStep = command.step;
    } else if (edit && command.version != null) {
      edit.version = view.finalRound.version;
      edit.conflict = edit.dirty = true;
    }
  }

  // The final step rotates on pause. Keep the radios for the same question and round.
  let choiceDraft = null;
  const options = el('choice-options'), submitChoice = el('submit-choice');

  function renderChoice() {
    const choice = connected() && view.choice;
    el('choice').hidden = !choice;
    if (!choice) {
      choiceDraft = null;
      options.replaceChildren();
      submitChoice.disabled = true;
      return;
    }
    const key = choice.attemptId ?? (view.finalRound.roundIndex + '/' + choice.questionId);
    if (choiceDraft?.key !== key) {
      choiceDraft = { key, optionId: null, submitted: false };
      options.replaceChildren();
      for (const option of choice.options) {
        const row = document.createElement('label');
        const radio = document.createElement('input');
        radio.type = 'radio';
        radio.name = 'answer-option';
        radio.value = String(option.id);
        radio.addEventListener('change', () => {
          if (radio.checked && !radio.disabled && choiceDraft?.key === key) {
            choiceDraft.optionId = option.id;
            renderChoice();
          }
        });
        const label = document.createElement('strong');
        label.textContent = option.label;
        const text = document.createElement('span');
        text.textContent = option.text;
        row.append(radio, label, text);
        options.append(row);
      }
      options.scrollTop = 0;
    }
    const locked = choice.locked || choiceDraft.submitted;
    const sending = hasPending('submit');
    const disabled = locked || sending || view.paused || !view.actions.submit;
    // Another tab might have submitted a different option.
    if (locked) options.replaceChildren();
    for (const radio of options.querySelectorAll('input')) radio.disabled = disabled;
    const status = el('choice-status');
    status.dataset.verdict = choice.verdict || '';
    status.textContent = choice.verdict ? view.status : locked ? 'Answer submitted' :
      sending ? 'Submitting…' : view.paused ? 'Paused' : 'Choose one answer';
    el('choice-help').textContent = choice.verdict ? '' :
      locked ? (view.finalRound ? 'Waiting for review' : 'Checking your answer…') :
      view.finalRound ? 'Only submitted answers count. Your choice stays private until review.' :
      'You can change your choice until you submit. Scoring is automatic.';
    submitChoice.hidden = locked;
    submitChoice.disabled = disabled || choiceDraft.optionId == null;
  }

  submitChoice.addEventListener('click', () => {
    if (!connected() || submitChoice.disabled || !view.choice) return;
    const { questionId, attemptId } = view.choice;
    const turn = attemptId ? { attemptId } :
      { step: view.finalRound.step, version: view.finalRound.version + 1 };
    sendCommand('submit', { ...turn, questionId, optionId: choiceDraft.optionId });
  });

  const renderPoint = createPointEditor(draft => {
    if (!connected() || !view.point || view.point.imageRef !== draft.ref) return;
    const { questionId, attemptId } = view.point;
    const turn = attemptId ? { attemptId } :
      { step: view.finalRound.step, version: view.finalRound.version + 1 };
    sendCommand('submit', { ...turn, questionId, ...draft.spot }, draft);
  });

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
    renderAuction();
    renderFinal();
    renderChoice();
    renderPoint(online && view.point, !!view?.finalRound, view?.paused, hasPending('submit'), view?.actions.submit);
    const choosing = view?.phase === 'ChoosingQuestion';
    const board = choosing ? view.board : null;
    el('board').hidden = !board;
    const chooser = online && choosing && !board ? view.chooser : '';
    el('choosing').hidden = !chooser;
    if (el('chooser').textContent !== chooser) el('chooser').textContent = chooser;
    // Keep Buzz in place from the reveal through any Late Buzz and reopened Buzz Window.
    el('question-controls').hidden = !!view?.auction || !!view?.choice || !!view?.point ||
      !['RevealingQuestion', 'ShowingQuestion', 'PlayerAnswering', 'ShowingRejectedOption'].includes(view?.phase);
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
    el('buzz').disabled = !online || !!view.auction || hasPending('buzz');
    el('skip').disabled = !online || !!view.auction || hasPending('skip');
  }
  function disconnect() {
    // Retire this socket before close() so even a delayed close cannot affect its replacement.
    const old = socket;
    socket = null;
    clearTimeout(handshakeTimer);
    clearPending();
    resetFinal();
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
    renderPoint(null);
    boardKey = null;
    el('board').replaceChildren();
    stopKeepingAwake();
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
        if (view.phase === 'GameOver') stopKeepingAwake();
        fresh = true;
        attempt = 0;
        clearTimeout(handshakeTimer);
      } else if (message.type === 'result') {
        const command = pending.get(message.requestId);
        if (!command) return;
        clearTimeout(command.timer);
        pending.delete(message.requestId);
        if (command.turnId) {
          if (command.turnId === bidTurn && message.outcome === 'accepted') decidedTurn = bidTurn;
        } else if (command.point) {
          if (message.outcome === 'accepted') command.point.submitted = true;
        } else if (command.choice) {
          if (command.choice === choiceDraft && message.outcome === 'accepted') choiceDraft.submitted = true;
        } else finalResult(command, message);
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
  function sendCommand(type, fields = {}, point = null) {
    if (!connected() || hasPending(type, fields.turnId)) return;
    if (type === 'select' && (!canSelect() || fields.selectionTurn !== view.board.selectionTurn)) return;
    const ws = socket;
    const id = ++requestId;
    const timer = setTimeout(() => {
      if (!pending.has(id)) return;
      reconnect(ws, 'No acknowledgement. Command outcome uncertain. Refreshing state…');
    }, 5000);
    pending.set(id, {
      type, timer, turnId: fields.turnId, selectionTurn: fields.selectionTurn, step: fields.step, version: fields.version, finalIndex,
      point, choice: fields.optionId != null ? choiceDraft : null
    });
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
    // Start playback inside the JOIN gesture, before the network round trip.
    keepAwake = el('keep-awake').checked;
    requestScreen();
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
    } catch (error) {
      stopKeepingAwake();
      el('join-error').textContent = error.message || 'Connection lost';
      el('join-btn').disabled = false;
    }
  });
})();
