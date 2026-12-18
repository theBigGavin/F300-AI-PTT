/*
 * Minimal native-style renderer for the ShengTan Voice Surface Catalog.
 * It consumes real A2UI v1.0 createSurface messages (messages.json -> messages.js)
 * and maps catalog component IDs to fixed app-shell widgets.
 */
(() => {
  const ICON = {
    mic: 'M12 14a3 3 0 0 0 3-3V6a3 3 0 0 0-6 0v5a3 3 0 0 0 3 3Zm5-3a5 5 0 0 1-10 0H5a7 7 0 0 0 6 6.92V21h2v-3.08A7 7 0 0 0 19 11h-2Z',
    keys: 'M20 5H4c-1.1 0-2 .9-2 2v10c0 1.1.9 2 2 2h16c1.1 0 2-.9 2-2V7c0-1.1-.9-2-2-2Zm-9 3h2v2h-2V8Zm0 3h2v2h-2v-2ZM8 8h2v2H8V8Zm0 3h2v2H8v-2Zm-1 2H5v-2h2v2Zm0-3H5V8h2v2Zm9 7H8v-2h8v2Zm0-4h-2v-2h2v2Zm0-3h-2V8h2v2Zm3 3h-2v-2h2v2Zm0-3h-2V8h2v2Z',
    tune: 'M3 17v2h6v-2H3ZM3 5v2h10V5H3Zm10 16v-2h8v-2h-8v-2h-2v6h2ZM7 9v2H3v2h4v2h2V9H7Zm14 4v-2H11v2h10Zm-6-4h2V7h4V5h-4V3h-2v6Z',
    wifi: 'M1 9l2 2c4.97-4.97 13.03-4.97 18 0l2-2C16.93 2.93 7.08 2.93 1 9zm8 8l3 3 3-3c-1.65-1.66-4.34-1.66-6 0zm-4-4l2 2c2.76-2.76 7.24-2.76 10 0l2-2C15.14 9.14 8.87 9.14 5 13z',
    signal: 'M2 22h4v-8H2v8Zm7 0h4V8H9v14Zm7 0h4V4h-4v18Z',
    battery: 'M15.67 4H14V2h-4v2H8.33C7.6 4 7 4.6 7 5.33v15.33C7 21.4 7.6 22 8.33 22h7.33c.74 0 1.34-.6 1.34-1.33V5.33C17 4.6 16.4 4 15.67 4z',
    play: 'M8 5v14l11-7z',
    edit: 'M3 17.25V21h3.75L17.81 9.94l-3.75-3.75L3 17.25zM20.71 7.04a1 1 0 0 0 0-1.41l-2.34-2.34a1 1 0 0 0-1.41 0l-1.83 1.83 3.75 3.75 1.83-1.83z',
    check: 'M9 16.17L4.83 12l-1.42 1.41L9 19 21 7l-1.41-1.41z',
    swap: 'M6.99 11L3 15l3.99 4v-3H14v-2H6.99v-3zM21 9l-3.99-4v3H10v2h7.01v3L21 9z',
    wave: 'M3 12h2l2-7 4 14 3-11 2 6 2-2h3',
  };
  const svg = (name, cls = '') => `<svg class="${cls}" viewBox="0 0 24 24"><path d="${ICON[name] || ICON.mic}"/></svg>`;
  const el = (tag, cls, html) => { const n = document.createElement(tag); if (cls) n.className = cls; if (html != null) n.innerHTML = html; return n; };
  const esc = s => String(s ?? '').replace(/[&<>]/g, c => ({'&':'&amp;','<':'&lt;','>':'&gt;'}[c]));

  const data = window.A2UI_DATA;
  const scene = data.scenes[window.A2UI_SCENE] || [];
  const components = {};
  let rootId = null;
  for (const msg of scene) {
    const surface = msg.createSurface;
    if (!surface) continue;
    for (const c of surface.components || []) components[c.id] = c;
    rootId = surface.components[0].id;
  }

  function renderNode(id) {
    const c = components[id];
    if (!c) return el('span', '', '');
    switch (c.component) {
      case 'Text': return el('span', '', esc(c.text));
      case 'Column': { const n = el('div', 'col'); (c.children || []).forEach(ch => n.appendChild(renderNode(ch))); return n; }
      case 'Row': { const n = el('div', 'row'); (c.children || []).forEach(ch => n.appendChild(renderNode(ch))); return n; }
      case 'Button': {
        const n = el('button', 'a2ui-btn ' + (c.variant || 'default'), renderNode(c.child).innerHTML + svg(c.action?.event?.name === 'insert_draft' ? (c.variant === 'primary' ? 'check' : 'swap') : 'play'));
        n.type = 'button'; n.dataset.action = JSON.stringify(c.action || {}); n.addEventListener('click', () => handleAction(c.action, c));
        return n;
      }
      case 'VoiceReply': return renderVoiceReply(c);
      case 'DraftProposal': return renderDraft(c);
      default: return el('div', '', esc(c.text || ''));
    }
  }

  function renderVoiceReply(c) {
    const card = el('section', 'surface-reply tone-' + (c.tone || 'calm'));
    card.dataset.surfaceComponent = 'VoiceReply';
    const head = el('div', 'replyhead');
    head.appendChild(el('div', 'replyorb', svg('mic')));
    const names = el('div', 'col');
    names.appendChild(el('div', 'replyname', `${esc(c.label || '声谈')}<span class="replymeta">${esc(c.meta || '本机 · 离线回复')}</span>`));
    head.appendChild(names);
    head.appendChild(el('div', 'replytime', '刚刚'));
    card.appendChild(head);
    card.appendChild(el('div', 'replytext', esc(c.text)));
    const bars = [9,17,25,14,31,21,12,27,36,19,10,23,30,16,8,20,28,14,9,18];
    const play = el('button', 'playback');
    play.type = 'button'; play.dataset.action = JSON.stringify(c.playAction || {});
    play.innerHTML = `<span class="playbtn">${svg('play')}</span><span class="wave">${bars.map(h => `<i style="height:${h}px"></i>`).join('')}</span><span class="playtime">${esc(c.duration || '0:00')}</span><span class="playlabel">${esc(c.playing ? '暂停' : (c.playLabel || '重播'))}</span>`;
    play.addEventListener('click', () => handleAction(c.playAction, c));
    card.appendChild(play);
    if (c.actions && c.actions.length) {
      const row = el('div', 'surface-actions');
      c.actions.forEach(ch => row.appendChild(renderNode(ch)));
      card.appendChild(row);
    }
    return card;
  }

  function renderDraft(c) {
    const card = el('section', 'surface-draft');
    card.dataset.surfaceComponent = 'DraftProposal';
    const head = el('div', 'drafthead');
    head.appendChild(el('div', 'drafticon', svg('edit')));
    const txt = el('div', 'col grow');
    txt.appendChild(el('div', 'draft-title-row', `<span class="drafttitle">${esc(c.title || '草稿建议')}</span><span class="draftbadge">待确认</span>`));
    if (c.note) txt.appendChild(el('div', 'draftnote', esc(c.note)));
    head.appendChild(txt);
    card.appendChild(head);
    card.appendChild(el('div', 'quote', `<span class="quote-mark">“</span>${esc(c.text)}`));
    const actions = el('div', 'a2ui-actions');
    (c.actions || []).forEach(ch => actions.appendChild(renderNode(ch)));
    card.appendChild(actions);
    card.appendChild(el('div', 'draftfoot', '语音不会自动发送 · 只有确认动作才会写入草稿'));
    return card;
  }

  function handleAction(action, component) {
    if (!action || !action.event) return;
    const {name, context} = action.event;
    console.info('[A2UI action]', name, context || {});
    let message = `A2UI action → ${name}`;
    if (name === 'insert_draft') {
      const draft = components[rootId];
      const input = document.querySelector('.placeholder');
      if (input && draft?.text) {
        input.innerHTML = `<span class="caret"></span>${esc(draft.text)}`;
        input.style.fontSize = '17px'; input.style.lineHeight = '1.42'; input.style.color = '#223D3D'; input.style.fontWeight = '550';
      }
      message = context?.mode === 'replace' ? '已替换选区（原型）' : '已写入草稿 · 仍需按 B 发送（原型）';
      document.querySelectorAll('.a2ui-btn').forEach(b => b.classList.remove('chosen'));
      event.currentTarget?.classList?.add('chosen');
    } else if (name === 'replay_reply') {
      message = '离线 TTS 重播（原型）';
    }
    let toast = document.querySelector('.a2ui-toast');
    if (!toast) { toast = el('div', 'a2ui-toast'); document.querySelector('.phone').appendChild(toast); }
    toast.textContent = message; toast.classList.add('show');
    clearTimeout(window.__toastTimer);
    window.__toastTimer = setTimeout(() => toast.classList.remove('show'), 1800);
  }

  function shell() {
    const phone = el('div', 'phone');
    const status = el('div', 'status', `<span class="row" style="gap:6px"><i class="dot" style="background:#20B49D"></i>声谈 · 本机</span><span class="right">${svg('wifi')}${svg('signal')}${svg('battery')}<span>84%</span></span>`);
    phone.appendChild(status);
    const top = el('header', 'top', `<div class="mark">${svg('wave')}</div><div class="col grow"><div class="brand">声谈</div><div class="tagline">离线语音 · 本机生成</div></div><div class="topbtn">${svg('keys')}</div><div class="topbtn">${svg('tune')}</div>`);
    phone.appendChild(top);
    const thread = el('main', 'thread grow');
    if (window.A2UI_SCENE === 'conversation') {
      thread.appendChild(el('div', 'userline', `<div class="userbubble">你好，你好，测试一下。</div>`));
      thread.appendChild(renderNode(rootId));
      thread.appendChild(el('div', 'quietline', `<i class="dot"></i>离线回复已保存在本机`));
    } else {
      thread.appendChild(el('div', 'userline', `<div class="userbubble">帮我写一句礼貌的迟到说明，放进草稿。</div>`));
      thread.appendChild(renderNode(rootId));
    }
    phone.appendChild(thread);
    const dock = el('section', 'dock');
    dock.innerHTML = `<div class="dockhead"><div class="docktitle"><i class="dot"></i><b>草稿</b> · 确认后发送</div><span>A 删除　B 发送</span></div><div class="inputrow"><div class="micorb">${svg('mic')}</div><div class="placeholder"><span class="caret"></span>按住左侧 PTT 说话</div></div><div class="keyrow"><span class="keycap ptt">PTT</span><span>按住说话</span><span class="sep"></span><span class="keycap">A</span><span>删除</span><span class="keycap">B</span><span>发送</span><span class="hint">松开先入草稿</span></div>`;
    phone.appendChild(dock);
    phone.appendChild(el('div', 'savedline', `<i class="dot"></i>语音只写入草稿，不会自动发送`));
    return phone;
  }
  document.getElementById('app').appendChild(shell());
})();
