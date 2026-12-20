'use strict';

// Only the marker is stored in image coordinates. The viewport can change at any time.
function createPointEditor(submit, text) {
  const el = id => document.getElementById(id);
  const stage = el('point-stage'), layer = el('point-layer'), marker = el('point-marker');
  const send = el('submit-point'), retry = el('point-retry'), zoom = el('point-zoom');
  const pointers = new Map();
  let draft = null, image = null, enabled = false, tap = null;
  let scale = 1, dx = 0, dy = 0;
  const clamp = (x, max) => Math.max(-max, Math.min(max, x));

  function layout() {
    if (!draft?.loaded) return;
    const { width, height } = stage.getBoundingClientRect();
    const fit = Math.min(width / image.naturalWidth, height / image.naturalHeight);
    const w = image.naturalWidth * fit * scale, h = image.naturalHeight * fit * scale;
    dx = clamp(dx, Math.max(0, (w - width) / 2));
    dy = clamp(dy, Math.max(0, (h - height) / 2));
    Object.assign(layer.style, {
      left: (width - w) / 2 + dx + 'px', top: (height - h) / 2 + dy + 'px',
      width: w + 'px', height: h + 'px'
    });
    marker.hidden = !draft.spot;
    if (draft.spot) {
      marker.style.left = draft.spot.x * 100 + '%';
      marker.style.top = draft.spot.y * 100 + '%';
    }
  }

  function resetView() {
    pointers.clear();
    tap = null;
    scale = 1;
    dx = dy = 0;
    layout();
  }
  if (window.ResizeObserver) new window.ResizeObserver(resetView).observe(stage);
  else window.addEventListener('resize', resetView);

  // Keep the image point under the old pinch centre at the new centre.
  function transform(factor, from, to) {
    const next = Math.max(1, Math.min(8, scale * factor));
    dx = to.x - (from.x - dx) * next / scale;
    dy = to.y - (from.y - dy) * next / scale;
    scale = next;
    layout();
  }
  const centre = { x: 0, y: 0 };
  el('point-plus').addEventListener('click', () => transform(1.6, centre, centre));
  el('point-minus').addEventListener('click', () => transform(1 / 1.6, centre, centre));
  el('point-fit').addEventListener('click', resetView);

  function gesture() {
    const [a, b = a] = pointers.values();
    const bounds = stage.getBoundingClientRect();
    return {
      x: (a.x + b.x - bounds.width) / 2, y: (a.y + b.y - bounds.height) / 2,
      distance: Math.max(1, Math.hypot(a.x - b.x, a.y - b.y))
    };
  }
  function position(event) {
    const bounds = stage.getBoundingClientRect();
    return { x: event.clientX - bounds.left, y: event.clientY - bounds.top };
  }
  stage.addEventListener('pointerdown', event => {
    if (!enabled || event.button !== 0 || pointers.size >= 2) return;
    stage.setPointerCapture(event.pointerId);
    const p = position(event);
    pointers.set(event.pointerId, p);
    tap = pointers.size === 1 ? p : null;
  });
  stage.addEventListener('pointermove', event => {
    if (!pointers.has(event.pointerId)) return;
    const p = position(event);
    if (tap && Math.hypot(p.x - tap.x, p.y - tap.y) < 6) return;
    tap = null;
    const before = gesture();
    pointers.set(event.pointerId, p);
    const after = gesture();
    transform(after.distance / before.distance, before, after);
  });
  stage.addEventListener('pointerup', event => {
    if (!pointers.delete(event.pointerId) || !tap || !enabled) return;
    tap = null;
    // The browser rounds fractional CSS sizes. Use the actual fitted, zoomed and panned image.
    const bounds = layer.getBoundingClientRect();
    const x = (event.clientX - bounds.left) / bounds.width;
    const y = (event.clientY - bounds.top) / bounds.height;
    if (x >= 0 && x <= 1 && y >= 0 && y <= 1) {
      draft.spot = { x, y };
      send.disabled = false;
      layout();
    }
  });
  function cancel(event) {
    if (pointers.delete(event.pointerId)) tap = null;
  }
  stage.addEventListener('pointercancel', cancel);
  stage.addEventListener('lostpointercapture', cancel);

  function load() {
    const img = image = document.createElement('img');
    img.draggable = false;
    img.addEventListener('load', () => {
      if (img !== image) return;
      draft.loaded = true;
      update();
      resetView();
    });
    img.addEventListener('error', () => {
      if (img !== image) return;
      draft.failed = true;
      update();
    });
    draft.failed = false;
    layer.replaceChildren(img, marker);
    img.src = '/point-image/' + encodeURIComponent(draft.ref);
  }
  retry.addEventListener('click', () => { load(); update(); });
  send.addEventListener('click', () => {
    if (enabled && draft.spot) submit(draft);
  });

  function clear() {
    draft = image = null;
    enabled = false;
    resetView();
    marker.hidden = true;
    marker.style.left = marker.style.top = '';
    layer.replaceChildren(marker);
    send.disabled = true;
  }

  function update() {
    const { loaded, failed, paused, pending, canSubmit, final } = draft;
    enabled = loaded && canSubmit && !pending && !paused;
    if (!enabled) { pointers.clear(); tap = null; }
    stage.hidden = zoom.hidden = !loaded;
    send.hidden = !loaded;
    send.disabled = !enabled || !draft.spot;
    retry.hidden = !failed;
    retry.disabled = paused;
    for (const button of zoom.querySelectorAll('button')) button.disabled = !enabled;
    image.alt = text('Изображение к вопросу', 'Question image');
    el('point-status').textContent = pending ? text('Отправка…', 'Submitting…') : paused ? text('Пауза', 'Paused') :
      failed ? text('Изображение недоступно', 'Image unavailable') :
      loaded ? text('Отметьте точку', 'Mark a spot') : text('Загрузка изображения…', 'Loading image…');
    el('point-help').textContent = failed ? (final ?
      text('Время идёт. Повторите загрузку и успейте отправить ответ.', 'The timer keeps running. Retry and submit before time runs out.') :
      text('Попробуйте ещё раз или опишите место вслух.', 'Try again or describe the spot aloud.')) :
      loaded ? text('Коснитесь изображения, чтобы поставить или переместить точку. Меняйте масштаб двумя пальцами, перетаскивайте изображение одним. Учитываются только отправленные точки.',
        'Tap to place or move. Pinch to zoom and drag to pan. Only submitted points count.') : '';
  }

  return function render(point, final, paused, pending, canSubmit) {
    el('point').hidden = !point;
    if (!point) {
      if (draft) clear();
      return;
    }
    if (point.locked || (draft?.ref === point.imageRef && draft.submitted)) {
      // A result can precede the lock snapshot. Retain only its identity until then.
      clear();
      draft = { ref: point.imageRef, submitted: true };
      stage.hidden = zoom.hidden = send.hidden = retry.hidden = true;
      el('point-status').textContent = text('Ответ отправлен', 'Answer submitted');
      el('point-help').textContent = final ? text('Ждём проверки', 'Waiting for review') : text('Ждём ведущего', 'Waiting for the host');
      return;
    }
    if (draft?.ref !== point.imageRef) {
      clear();
      draft = { ref: point.imageRef, loaded: false, spot: null };
      load();
    }
    Object.assign(draft, { final, paused, pending, canSubmit });
    update();
  };
}
