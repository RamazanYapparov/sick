'use strict';
(() => {
  const el = id => document.getElementById(id);
  const language = el('language');
  const languageKey = 'sick.phone.language';
  const text = (ru, en) => language.value === 'en' ? en : ru;
  const statusText = () => text(view.statusRu ?? view.status, view.status);
  const seconds = value => value == null ? '' : value + text(' с', ' s');

  // Only authored labels and feedback are bilingual. Names, options and drafts are never translation keys.
  function translatePage() {
    document.documentElement.lang = language.value;
    for (const node of document.querySelectorAll('[data-en]')) {
      node.dataset.ru ??= node.textContent;
      node.textContent = text(node.dataset.ru, node.dataset.en);
    }
    for (const node of document.querySelectorAll('[data-en-label]')) {
      node.dataset.ruLabel ??= node.getAttribute('aria-label');
      node.setAttribute('aria-label', text(node.dataset.ruLabel, node.dataset.enLabel));
    }
  }

  function feedback(id, ru = '', en = '') {
    const node = el(id);
    node.dataset.ru = ru;
    node.dataset.en = en;
    node.textContent = text(ru, en);
  }

  language.value = 'ru';
  try {
    if (localStorage.getItem(languageKey) === 'en') language.value = 'en';
  } catch (_) { /* Private browsing can disable storage. */ }
  translatePage();
  language.addEventListener('change', () => {
    try { localStorage.setItem(languageKey, language.value); } catch (_) { /* Keep the session preference. */ }
    translatePage();
    boardKey = null; // Refresh the accessible played-question labels too.
    if (playerId) render();
  });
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
    const step = view?.secretQuestion?.step ?? collection()?.step;
    const attemptId = view?.choice?.attemptId ?? view?.point?.attemptId;
    for (const command of pending.values()) {
      if (command.type !== type || command.turnId !== turnId) continue;
      if (command.step != null && command.step !== step) continue;
      if (command.attemptId != null && command.attemptId !== attemptId) continue;
      if (command.selectionTurn != null && command.selectionTurn !== view?.board?.selectionTurn) continue;
      return true;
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
    const status = view.paused && a.bidder ?
      text(`Пауза · Ставку делает ${a.bidder}`, `Paused · ${a.bidder} is bidding`) : statusText();
    if (el('auction-status').textContent !== status) el('auction-status').textContent = status;
    el('auction-clock').textContent = seconds(a.remaining);
    const settled = ['WINNER', 'ANSWER', 'RESULT'].includes(a.stage);
    el('auction-lead').hidden = a.bid == null && a.stage !== 'BIDDING';
    el('auction-lead-label').textContent = a.bid == null ? text('Ставок пока нет', 'No bids yet') :
      settled ? text('Победитель', 'Winner') : text('Лидирует', 'Leading');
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

  let secretStep = null, decidedSecretStep = null;
  const secretPrice = el('secret-price');
  function secretAllowed(type) {
    const s = view?.secretQuestion;
    return connected() && s?.step && !view.paused && view.actions[type] &&
      decidedSecretStep !== s.step && !hasPending(type);
  }
  function validSecretPrice() {
    const s = view?.secretQuestion, value = Number(secretPrice.value);
    return s && /^[0-9]+$/.test(secretPrice.value) && value >= s.minimum && value <= s.maximum &&
      (s.priceStep > 0 ? (value - s.minimum) % s.priceStep === 0 : value === s.minimum || value === s.maximum);
  }
  function renderSecret() {
    const s = connected() && view.secretQuestion;
    el('secret').hidden = !s;
    if (!s) {
      secretStep = decidedSecretStep = null;
      secretPrice.value = '';
      el('secret-recipients').replaceChildren();
      return;
    }
    el('secret-status').textContent = statusText();
    el('secret-clock').textContent = seconds(s.remaining);
    el('secret-theme').textContent = s.theme ?? '';
    el('secret-range').textContent = s.minimum == null ? '' :
      s.minimum === s.maximum ? String(s.minimum) : s.minimum + '–' + s.maximum + (s.priceStep > 0 ? text(' (шаг ', ' (step ') + s.priceStep + ')' : '');
    el('secret-result').textContent = s.price == null ? '' : text('Цена: ', 'Price: ') + s.price;
    el('secret-solo').hidden = !s.soloException;
    const recipients = el('secret-recipients');
    if (secretStep !== s.step) {
      secretStep = s.step;
      secretPrice.value = s.minimum == null ? '' : String(s.minimum);
      recipients.replaceChildren();
      for (const recipient of s.candidates) {
        const button = document.createElement('button');
        button.type = 'button';
        button.textContent = recipient.name;
        button.addEventListener('click', () => {
          if (secretAllowed('assignSecret') && view.secretQuestion.step === s.step)
            sendCommand('assignSecret', { step: s.step, recipientId: recipient.id });
        });
        recipients.append(button);
      }
    }
    for (const button of recipients.querySelectorAll('button')) button.disabled = !secretAllowed('assignSecret');
    el('secret-price-controls').hidden = !(s.step && s.stage === 'price');
    secretPrice.disabled = el('secret-minimum').disabled = el('secret-maximum').disabled = !secretAllowed('chooseSecretPrice');
    el('confirm-secret-price').disabled = secretPrice.disabled || !validSecretPrice();
  }
  secretPrice.addEventListener('input', renderSecret);
  for (const [id, bound] of [['secret-minimum', 'minimum'], ['secret-maximum', 'maximum']]) {
    el(id).addEventListener('click', () => {
      if (!secretAllowed('chooseSecretPrice')) return;
      const s = view.secretQuestion;
      const maximum = s.priceStep > 0 ? s.minimum + Math.floor((s.maximum - s.minimum) / s.priceStep) * s.priceStep : s.maximum;
      secretPrice.value = String(bound === 'maximum' ? maximum : s.minimum);
      renderSecret();
    });
  }
  el('confirm-secret-price').addEventListener('click', () => {
    if (secretAllowed('chooseSecretPrice') && validSecretPrice())
      sendCommand('chooseSecretPrice', { step: view.secretQuestion.step, amount: Number(secretPrice.value) });
  });

  function renderDirect() {
    const d = connected() && view.directQuestion;
    el('direct').hidden = !d || d.kind === 'Auction';
    if (!d) return;
    el('direct-kind').textContent = d.kind === 'NoRisk' ? text('Без риска', 'No risk') : text('Кот в мешке', 'Secret');
    el('direct-player').textContent = d.player ?? '';
    el('direct-award').textContent = text('Возможный выигрыш: ', 'Potential award: ') + d.award;
    el('direct-clock').textContent = seconds(d.remaining);
    el('direct-delta').textContent = d.delta == null ? '' : (d.delta > 0 ? '+' : '') + d.delta;
    el('direct-status').textContent = statusText();
  }

  function renderGroup() {
    const g = connected() && view.groupQuestion;
    el('group').hidden = !g;
    el('collection-clock').textContent = g && g.remaining > 0 ? seconds(g.remaining) : '';
    if (!g) return;
    el('group-kind').textContent = g.kind === 'StakeAll' ? text('Ставки для всех', 'Stakes for all') :
      g.kind === 'FirstCorrect' ? text('Для всех · Гонка', 'For all · Race') : text('Для всех', 'For all');
    el('group-theme').textContent = g.theme ?? '';
    el('group-price').textContent = g.price == null ? '' : text('Цена: ', 'Price: ') + g.price;
    el('group-status').textContent = statusText();
    el('group-race-help').hidden = g.kind !== 'FirstCorrect' || view.phase !== 'GroupAnswering';
  }

  function collection() { return view?.groupQuestion ?? view?.finalRound; }
  const stake = el('stake'), editor = el('final-text');
  let collectionKey = null, themeStep = null, completedStep = null;
  let edit = null, draftTimer = null, editStep = null;

  function resetCollection() {
    clearTimeout(draftTimer);
    draftTimer = edit = collectionKey = themeStep = completedStep = editStep = null;
    editor.value = stake.value = '';
    el('final-themes').replaceChildren();
    el('final').hidden = true;
  }

  function allowed(type) {
    const f = collection();
    return connected() && f && view.actions[type] && !view.paused &&
      completedStep !== f.step && !hasPending(type);
  }

  function renderCollection() {
    const f = collection();
    if (!f || view.choice || view.point || !connected()) {
      if (!el('final').hidden) resetCollection();
      return;
    }
    // Conflated snapshots may skip every phase between two questions in the same round.
    const key = view.groupQuestion ? 'group/' + f.questionId : 'final/' + f.roundIndex + '/' + f.questionNumber;
    if (collectionKey !== key) resetCollection();
    collectionKey = key;
    if (editStep !== f.step) {
      clearTimeout(draftTimer);
      draftTimer = null;
      // An in-flight edit from the retired step can no longer be accepted.
      if (edit && f.version != null && edit.version > f.version) edit.version = f.version;
      editStep = f.step;
    }
    el('final').hidden = false;
    el('final-status').textContent = statusText();
    el('answer-help').textContent = f.kind === 'FirstCorrect' ?
      text('В гонке участвуют только отправленные ответы. Черновики не учитываются. Пустой ответ отправить нельзя.',
        'Only an explicit Submit enters the race. Saved drafts do not enter. Blank answers cannot be submitted.') :
      text('Когда время истечёт или ведущий закроет приём ответов, последний сохранённый черновик отправится автоматически. Пустой черновик не считается ответом.',
        'When time runs out or the host closes answers, your last saved draft is submitted automatically. A blank draft counts as no answer.');
    const themes = el('final-themes');
    const themeAction = view.actions.selectFinalTheme ? 'selectFinalTheme' : 'removeTheme';
    if (themeStep !== f.step) {
      themeStep = f.step;
      themes.replaceChildren();
      for (const theme of f.themes ?? []) {
        const button = document.createElement('button');
        button.type = 'button';
        button.textContent = (theme.id + 1) + '. ' + theme.name;
        button.addEventListener('click', () => {
          if (allowed(themeAction) && f.step === collection().step)
            sendCommand(themeAction, { step: f.step, themeId: theme.id });
        });
        themes.append(button);
      }
    }
    for (const button of themes.querySelectorAll('button')) button.disabled = !allowed(themeAction);

    const betting = f.limit != null && !f.confirmed;
    el('betting').hidden = !betting;
    if (!betting) stake.value = '';
    else {
      el('stake-label').textContent = text('Ставка', 'Stake') + ' (1–' + f.limit + ')';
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
    editor.disabled = !allowed('submit');
    el('submit-answer').disabled = editor.disabled || (f.kind === 'FirstCorrect' && !editor.value.trim());
    const status = el('save-status');
    status.dataset.saved = String(!edit.dirty && f.version > 0);
    status.textContent = edit.conflict ? text('Не сохранено. Измените текст или отправьте его как есть.', 'Not saved. Edit again or submit this text.') :
      edit.dirty ? text('Изменения ещё не сохранены', 'Changes not yet saved') :
      f.version ? text('Сохранено у ведущего', 'Saved on host') : text('Нет сохранённого черновика', 'No draft saved');
    scheduleDraft();
  }

  function validStake() {
    return /^[0-9]+$/.test(stake.value) && Number(stake.value) >= 1 && Number(stake.value) <= collection().limit;
  }
  stake.addEventListener('input', renderCollection);
  el('all-in').addEventListener('click', () => {
    if (!allowed('confirmStake')) return;
    stake.value = String(collection().limit);
    renderCollection();
  });
  el('confirm-stake').addEventListener('click', () => {
    if (allowed('confirmStake') && validStake())
      sendCommand('confirmStake', { step: collection().step, amount: Number(stake.value) });
  });

  // At most four drafts per second and one outstanding draft. A submit bypasses the delay.
  function scheduleDraft() {
    if (draftTimer != null || !edit?.dirty || edit.conflict || !allowed('draft') || hasPending('submit')) return;
    if (edit.version !== collection().version) return; // Wait for the saved snapshot too.
    const key = collectionKey, step = collection().step;
    draftTimer = setTimeout(() => {
      if (key !== collectionKey || step !== collection()?.step) return;
      draftTimer = null;
      if (edit?.dirty && !edit.conflict && allowed('draft') && !hasPending('submit')) writeAnswer('draft');
    }, 250);
  }
  function writeAnswer(type) {
    clearTimeout(draftTimer);
    draftTimer = null;
    sendCommand(type, { step: collection().step, version: ++edit.version, text: editor.value });
  }
  editor.addEventListener('input', () => {
    if (!edit || editor.disabled) return;
    edit.dirty = true;
    edit.conflict = false;
    renderCollection();
  });
  el('submit-answer').addEventListener('click', () => {
    if (edit && allowed('submit') && !el('submit-answer').disabled) writeAnswer('submit');
  });

  function collectionResult(command, message) {
    if (!command.step || !collection() || command.collectionKey !== collectionKey || command.step !== collection().step) return;
    if (message.outcome === 'accepted') {
      if (command.type !== 'draft') completedStep = command.step;
    } else if (edit && command.version != null) {
      edit.version = collection().version;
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
    const key = view.directQuestion ? choice.questionId : (choice.attemptId ?? choice.questionId);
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
    status.textContent = choice.verdict ? statusText() : locked ? text('Ответ отправлен', 'Answer submitted') :
      sending ? text('Отправка…', 'Submitting…') : view.paused ? text('Пауза', 'Paused') : text('Выберите один ответ', 'Choose one answer');
    el('choice-help').textContent = choice.verdict ? '' :
      locked ? (collection() ? text('Ждём проверки', 'Waiting for review') : text('Проверяем ответ…', 'Checking your answer…')) :
      view.groupQuestion?.kind === 'FirstCorrect' ?
        text('В гонке участвуют только отправленные ответы. Черновики не учитываются. Ваш выбор скрыт.',
          'Only an explicit Submit enters the race. Saved drafts do not enter. Your choice stays private.') :
      collection() ? text('Учитываются только отправленные ответы. До проверки ваш выбор скрыт.', 'Only submitted answers count. Your choice stays private until review.') :
      text('До отправки можно изменить выбор. Очки начисляются автоматически.', 'You can change your choice until you submit. Scoring is automatic.');
    submitChoice.hidden = locked;
    submitChoice.disabled = disabled || choiceDraft.optionId == null;
  }

  submitChoice.addEventListener('click', () => {
    if (!connected() || submitChoice.disabled || !view.choice) return;
    const { questionId, attemptId } = view.choice;
    const turn = attemptId ? { attemptId } :
      { step: collection().step, version: collection().version + 1 };
    sendCommand('submit', { ...turn, questionId, optionId: choiceDraft.optionId });
  });

  const renderPoint = createPointEditor(draft => {
    if (!connected() || !view.point || view.point.imageRef !== draft.ref) return;
    const { questionId, attemptId } = view.point;
    const turn = attemptId ? { attemptId } :
      { step: collection().step, version: collection().version + 1 };
    sendCommand('submit', { ...turn, questionId, ...draft.spot }, draft);
  }, text);

  function render() {
    const online = connected();
    const connection = el('connection');
    const state = online ? 'connected' : !socket ? 'disconnected' : attempt ? 'reconnecting' : 'connecting';
    const label = online ? text('Подключено', 'Connected') : !socket ? text('Нет связи', 'Disconnected') :
      attempt ? text('Переподключение…', 'Reconnecting…') : text('Подключение…', 'Connecting…');
    if (connection.dataset.state !== state) connection.dataset.state = state;
    if (connection.textContent !== label) connection.textContent = label;
    if (view) {
      el('greeting').textContent = view.player.name;
      el('score').textContent = String(view.player.score);
      el('score').hidden = false;
    }
    renderAuction();
    renderSecret();
    renderDirect();
    renderGroup();
    const observing = view?.player.role === 'observer';
    const final = view?.finalRound;
    const info = el('final-info');
    const finalInfo = !online ? '' : observing ? statusText() : final?.totalQuestions > 1 ?
      text(`Финал · Вопрос ${final.questionNumber} из ${final.totalQuestions}`, `Final · Question ${final.questionNumber} of ${final.totalQuestions}`) : '';
    info.hidden = !finalInfo;
    if (info.textContent !== finalInfo) info.textContent = finalInfo;
    renderCollection();
    renderChoice();
    renderPoint(online && view.point, !!collection(), view?.paused, hasPending('submit'), view?.actions.submit);
    const choosing = view?.phase === 'ChoosingQuestion';
    const board = choosing ? view.board : null;
    el('board').hidden = !board;
    const chooser = online && choosing && !board ? view.chooser : '';
    el('choosing').hidden = !chooser;
    if (el('chooser').textContent !== chooser) el('chooser').textContent = chooser;
    // Keep Buzz in place from the reveal through any Late Buzz and reopened Buzz Window.
    el('question-controls').hidden = !!view?.auction || !!view?.directQuestion || !!view?.secretQuestion ||
      !!view?.groupQuestion || !!view?.choice || !!view?.point ||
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
          button.setAttribute('aria-label', theme.name + ', ' + question.price + (question.played ? text(', сыгран', ', played') : ''));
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
    const special = !!view?.auction || !!view?.directQuestion || !!view?.secretQuestion || !!view?.groupQuestion ||
      !!final || observing;
    el('buzz').disabled = !online || special || hasPending('buzz');
    el('skip').disabled = !online || special || hasPending('skip');
  }
  function disconnect() {
    // Retire this socket before close() so even a delayed close cannot affect its replacement.
    const old = socket;
    socket = null;
    clearTimeout(handshakeTimer);
    clearPending();
    resetCollection();
    secretStep = decidedSecretStep = null;
    identified = fresh = false;
    selectedTurn = null;
    if (old && old.readyState !== WebSocket.CLOSED) old.close();
  }
  function reconnect(ws, ru, en) {
    if (ws !== socket) return;
    const uncertain = pending.size > 0;
    disconnect();
    if (!ru && uncertain) feedback('result', 'Связь потеряна. Неизвестно, выполнена ли команда. Обновляем данные…',
      'Connection lost. Command outcome uncertain. Refreshing state…');
    else feedback('result', ru, en);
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
    el('join-section').prepend(language);
    el('join-section').hidden = false;
    el('join-btn').disabled = false;
    feedback('join-error', 'Вы больше не в игре. Войдите ещё раз.', "You're no longer in the game. Join again.");
  }

  function rejection(reason, command) {
    switch (reason) {
      case 'paused': return 'Игра приостановлена';
      case 'expired_request': return 'Срок действия запроса истёк';
      case 'malformed_message': return 'Некорректная команда';
      case 'player_gone': return 'Игрок больше не в игре';
      case 'player_error': return 'Ошибка игрока';
      case 'forbidden_selection': return 'Только выбирающий может выбрать вопрос';
      case 'stale_turn': return 'Время выбора вопроса закончилось';
      case 'question_unavailable': return 'Вопрос уже сыгран или недоступен в этом раунде';
      case 'wrong_phase_or_ineligible':
        switch (command.type) {
          case 'buzz': return 'Сейчас нельзя нажать кнопку';
          case 'skip': return 'Сейчас нельзя пропустить вопрос';
          case 'select': return 'Сейчас нельзя выбрать вопрос';
          case 'assignSecret': case 'chooseSecretPrice': return 'Это действие с «Котом в мешке» больше недоступно';
          case 'bid': case 'pass': return 'Это действие на аукционе недоступно';
          case 'submit': case 'draft': return 'Ответ больше не принимается';
          default: return 'Это действие больше недоступно';
        }
      default: return 'Команда отклонена';
    }
  }
  function connect() {
    if (!playerId) return;
    clearTimeout(reconnectTimer);
    disconnect();
    requestId = 0;
    const ws = new WebSocket((location.protocol === 'https:' ? 'wss://' : 'ws://') + location.host + '/ws');
    socket = ws;
    render();
    handshakeTimer = setTimeout(() => reconnect(ws, 'Время ожидания входа истекло. Переподключение…', 'Identification timed out. Reconnecting…'), 10000);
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
        if (!fresh || message.view.revision > feedbackRevision) feedback('result');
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
        } else if (command.type === 'assignSecret' || command.type === 'chooseSecretPrice') {
          if (command.step === view?.secretQuestion?.step && message.outcome === 'accepted') decidedSecretStep = command.step;
        } else collectionResult(command, message);
        // A result can arrive before the snapshot that removes this board.
        if (command.type === 'select' && message.outcome === 'accepted') {
          selectedTurn = command.selectionTurn;
        }
        // A delayed acknowledgement releases pending state but cannot replace
        // the status of a more recent snapshot.
        if (!view || message.revision >= view.revision) {
          feedbackRevision = message.revision;
          if (message.outcome === 'accepted') feedback('result');
          else if (message.outcome === 'late_buzz') feedback('result', 'Позднее нажатие учтено', 'Late Buzz recorded');
          else feedback('result', rejection(message.reason, command), message.message || 'Command rejected');
        }
      } else if (message.type === 'error') {
        return reconnect(ws, 'Ошибка протокола. Переподключение…', 'Protocol error. Reconnecting…');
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
      reconnect(ws, 'Нет подтверждения. Неизвестно, выполнена ли команда. Обновляем данные…',
        'No acknowledgement. Command outcome uncertain. Refreshing state…');
    }, 5000);
    pending.set(id, {
      type, timer, turnId: fields.turnId, selectionTurn: fields.selectionTurn, step: fields.step, version: fields.version, collectionKey,
      attemptId: fields.attemptId,
      point, choice: fields.optionId != null ? choiceDraft : null
    });
    feedback('result');
    try { ws.send(JSON.stringify({ type, requestId: id, ...fields })); }
    catch (_) { return reconnect(ws); }
    render();
  }
  el('buzz').addEventListener('click', () => sendCommand('buzz'));
  el('skip').addEventListener('click', () => sendCommand('skip'));
  el('join-form').addEventListener('submit', async event => {
    event.preventDefault();
    const name = el('name-input').value.trim();
    if (el('join-btn').disabled) return;
    if (!name) {
      feedback('join-error', 'Введите имя', 'Name is required');
      el('name-input').focus();
      return;
    }
    el('join-btn').disabled = true;
    feedback('join-error');
    // Start playback inside the JOIN gesture, before the network round trip.
    keepAwake = el('keep-awake').checked;
    requestScreen();
    try {
      const response = await fetch('/join', {
        method: 'POST', headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
        body: new URLSearchParams({ name }).toString()
      });
      if (!response.ok) {
        if (response.status === 403) feedback('join-error', 'Игра уже началась', 'Game already started');
        else feedback('join-error', 'Не удалось войти. Проверьте имя и попробуйте ещё раз.', 'Could not join. Check your name and try again.');
        return;
      }
      playerId = (await response.json()).playerId;
    } catch (_) {
      feedback('join-error', 'Связь потеряна', 'Connection lost');
      return;
    } finally {
      if (!playerId) {
        stopKeepingAwake();
        el('join-btn').disabled = false;
      }
    }
    el('join-section').hidden = true;
    el('game-header').append(language);
    el('game').hidden = false;
    el('greeting').textContent = name;
    el('score').hidden = true;
    feedback('result');
    connect();
  });
})();
