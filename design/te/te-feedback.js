/* Tiny square-wave SFX engine for the TE concept. No samples, no network, no dependencies. */
(() => {
  let ctx = null;
  let muted = false;
  function audio() {
    if (!ctx) ctx = new (window.AudioContext || window.webkitAudioContext)();
    if (ctx.state === 'suspended') ctx.resume();
    return ctx;
  }
  function tone(freq, at, dur, type = 'square', gain = .028) {
    if (muted) return;
    const a = audio(), t = a.currentTime + at;
    const o = a.createOscillator(), g = a.createGain();
    o.type = type; o.frequency.setValueAtTime(freq, t);
    g.gain.setValueAtTime(0.0001, t);
    g.gain.exponentialRampToValueAtTime(gain, t + .006);
    g.gain.setValueAtTime(gain, t + Math.max(.008, dur - .012));
    g.gain.exponentialRampToValueAtTime(.0001, t + dur);
    o.connect(g); g.connect(a.destination);
    o.start(t); o.stop(t + dur + .01);
  }
  const sounds = {
    PTT_DOWN() { tone(920, 0, .022, 'square', .026); tone(240, .006, .045, 'triangle', .055); },
    PTT_UP() { tone(720, 0, .024, 'square', .026); tone(460, .032, .045, 'square', .024); },
    A() { tone(310, 0, .022, 'square', .024); tone(310, .05, .022, 'square', .024); },
    B() { tone(660, 0, .035, 'square', .028); tone(880, .045, .035, 'square', .028); tone(1320, .09, .07, 'square', .026); },
    PLAY() { tone(740, 0, .03, 'triangle', .04); tone(1108, .04, .055, 'triangle', .036); },
    SELECT() { tone(523, 0, .022, 'square', .022); },
    ERROR() { tone(155, 0, .12, 'sawtooth', .035); },
  };
  const held = new Set();
  function service(name, active, text) {
    const chip = document.getElementById('svc-' + name);
    if (!chip) return;
    chip.classList.toggle('active', !!active);
    const label = chip.querySelector('.stext');
    if (label && text) label.textContent = text;
  }
  function setTtsActive(text, fallbackMs) {
    service('tts', true, text);
    clearTimeout(window.__ttsStateTimer);
    if (fallbackMs) window.__ttsStateTimer = setTimeout(() => service('tts', false, 'IDLE'), fallbackMs);
  }
  function press(keyEl) {
    if (!keyEl || held.has(keyEl)) return;
    held.add(keyEl); keyEl.classList.add('pressed');
    const k = keyEl.dataset.key;
    if (k === 'PTT') { service('tts', false, 'IDLE'); service('asr', true, 'LISTEN'); sounds.PTT_DOWN(); }
    else if (k === 'A') sounds.A(); else if (k === 'B') sounds.B(); else sounds.SELECT();
  }
  function release(keyEl) {
    if (!keyEl || !held.has(keyEl)) return;
    held.delete(keyEl); keyEl.classList.remove('pressed');
    if (keyEl.dataset.key === 'PTT') {
      sounds.PTT_UP();
      service('asr', true, 'DECODE');
      clearTimeout(window.__asrStateTimer);
      window.__asrStateTimer = setTimeout(() => service('asr', false, 'IDLE'), 650);
    }
  }
  document.addEventListener('pointerdown', e => {
    const key = e.target.closest('[data-key]'); if (key) press(key);
    const snd = e.target.closest('[data-sound]');
    if (snd) {
      audio(); sounds[snd.dataset.sound]?.();
      if (snd.dataset.sound === 'PLAY') setTtsActive('SPEAK', 1800);
    }
  });
  document.addEventListener('pointerup', () => { [...held].forEach(release); });
  document.addEventListener('pointercancel', () => { [...held].forEach(release); });
  document.addEventListener('keydown', e => {
    if (e.repeat) return;
    const map = { ' ': 'PTT', 'a': 'A', 'b': 'B', 'p': 'PLAY' };
    const k = map[e.key.toLowerCase()]; if (!k) return;
    if (k === 'PLAY') { audio(); sounds.PLAY(); return; }
    e.preventDefault(); press(document.querySelector(`[data-key="${k}"]`));
  });
  document.addEventListener('keyup', e => {
    const map = { ' ': 'PTT', 'a': 'A', 'b': 'B' };
    const k = map[e.key.toLowerCase()]; if (k) release(document.querySelector(`[data-key="${k}"]`));
  });
  window.TE_FEEDBACK = { play: n => sounds[n]?.(), mute: v => { muted = !!v; } };
})();
