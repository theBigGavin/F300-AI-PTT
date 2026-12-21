// DSH client entry for dsh-shengtan-a2ui-bridge.
// A compact "声谈配对" entry lives in the conversation composer dock. Clicking it opens a real
// centered modal rendered in the app-root `shell.overlay` slot (not inside the composer, which
// may be transformed/clipped). The modal fetches a fresh QR invite from the same-origin DSH route
// `/shengtan/pairing/invite` registered by the Host half; no cross-origin call is made.
window.__ModuleLoader__.load({
  id: 'dsh-shengtan-a2ui-bridge',
  factory(require) {
    const React = require('react');
    const h = React.createElement;
    const { useState, useEffect, useCallback, useRef } = React;

    const PAIRING_URL = '/shengtan/pairing/invite';
    const C = {
      text: 'var(--dsw-alias-label-primary, CanvasText)',
      muted: 'var(--dsw-alias-label-secondary, GrayText)',
      surface: 'var(--dsw-alias-bg-layer-2, Canvas)',
      inset: 'var(--dsw-alias-bg-layer-1, ButtonFace)',
      border: 'var(--dsw-alias-border-secondary, rgba(128,128,128,.38))',
      // Fixed brand orange: the host's --dsw-alias-brand-primary is not guaranteed to be a
      // high-contrast fill (it rendered the primary button white-on-white in dark DSH).
      accent: '#D95F1F',
      accentHover: '#C24F14',
    };

    // Tiny module-level store shared by the composer-dock entry and the shell.overlay modal.
    const pairingStore = { open: false };
    const pairingListeners = new Set();
    function setPairingOpen(value) {
      if (pairingStore.open === value) return;
      pairingStore.open = value;
      for (const listener of [...pairingListeners]) {
        try { listener(); } catch (_) { /* a listener must not break the entry */ }
      }
    }
    function usePairingOpen() {
      const [open, setOpen] = useState(pairingStore.open);
      useEffect(() => {
        const listener = () => setOpen(pairingStore.open);
        pairingListeners.add(listener);
        listener();
        return () => { pairingListeners.delete(listener); };
      }, []);
      return open;
    }

    function prettyFingerprint(value) {
      const compact = String(value || '').toUpperCase().replace(/[^A-Z0-9]/g, '');
      if (compact.length < 16) return String(value || '').toUpperCase();
      const groups = [];
      for (let i = 0; i < 16; i += 4) groups.push(compact.slice(i, i + 4));
      return groups.join(' ');
    }

    function formatRemaining(seconds) {
      const s = Math.max(0, seconds);
      if (s >= 86400) return `${Math.floor(s / 86400)} 天 ${Math.floor((s % 86400) / 3600)} 小时`;
      if (s >= 3600) return `${Math.floor(s / 3600)} 小时 ${Math.floor((s % 3600) / 60)} 分`;
      const mm = String(Math.floor(s / 60)).padStart(2, '0');
      const ss = String(s % 60).padStart(2, '0');
      return `${mm}:${ss}`;
    }

    const styles = {
      entryButton: {
        display: 'inline-flex', alignItems: 'center', gap: '6px', minHeight: '30px',
        padding: '5px 10px', borderRadius: '8px', border: `1px solid ${C.border}`,
        background: 'transparent', color: C.text, cursor: 'pointer', font: 'inherit', fontSize: '12px',
        lineHeight: 1.2, whiteSpace: 'nowrap',
      },
      backdrop: {
        position: 'fixed', inset: 0, zIndex: 2147483000, background: 'rgba(0,0,0,.62)',
        display: 'flex', alignItems: 'center', justifyContent: 'center', padding: '20px',
        boxSizing: 'border-box',
      },
      card: {
        width: 'min(94vw, 430px)', maxHeight: 'calc(100vh - 40px)', overflow: 'auto', boxSizing: 'border-box',
        background: C.surface, color: C.text, border: `1px solid ${C.border}`, borderRadius: '16px',
        padding: '18px 20px 20px', boxShadow: '0 24px 80px rgba(0,0,0,.55)', fontFamily: 'inherit',
        outline: 'none',
      },
      header: { display: 'flex', alignItems: 'flex-start', justifyContent: 'space-between', gap: '12px' },
      title: { margin: 0, fontSize: '18px', lineHeight: 1.3, fontWeight: 700 },
      sub: { margin: '4px 0 0', fontSize: '12px', lineHeight: 1.5, color: C.muted },
      close: {
        border: `1px solid ${C.border}`, background: 'transparent', color: C.text, borderRadius: '8px',
        minWidth: '52px', minHeight: '32px', padding: '4px 10px', cursor: 'pointer', font: 'inherit', fontSize: '12px',
      },
      agentRow: { display: 'flex', alignItems: 'center', gap: '8px', flexWrap: 'wrap', margin: '14px 0 10px' },
      agentName: { fontSize: '15px', fontWeight: 700 },
      chip: {
        fontSize: '11px', padding: '2px 7px', borderRadius: '6px', background: C.inset,
        border: `1px solid ${C.border}`, color: C.muted, fontFamily: 'ui-monospace, monospace',
      },
      qrWrap: {
        display: 'flex', justifyContent: 'center', background: '#ffffff', borderRadius: '12px',
        padding: '10px', margin: '6px 0 12px', border: `1px solid ${C.border}`,
      },
      qr: { display: 'block', width: '100%', maxWidth: '304px', height: 'auto', imageRendering: 'pixelated' },
      fpRow: {
        display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: '8px',
        background: C.inset, border: `1px solid ${C.border}`, borderRadius: '8px',
        padding: '8px 10px', marginBottom: '10px', flexWrap: 'wrap',
      },
      fpLabel: { fontSize: '10px', letterSpacing: '.05em', color: C.muted, fontFamily: 'ui-monospace, monospace' },
      fpValue: { fontSize: '12px', fontWeight: 700, fontFamily: 'ui-monospace, monospace', letterSpacing: '.03em' },
      steps: { margin: '0 0 10px', paddingLeft: '18px', fontSize: '13px', lineHeight: 1.7 },
      note: { margin: '0 0 12px', fontSize: '11px', lineHeight: 1.55, color: C.muted },
      actions: { display: 'flex', gap: '8px', flexWrap: 'wrap', justifyContent: 'flex-end' },
      primary: {
        border: `1px solid ${C.accent}`, background: C.accent, color: '#ffffff', borderRadius: '8px',
        minHeight: '38px', padding: '7px 16px', cursor: 'pointer', font: 'inherit', fontSize: '13px', fontWeight: 700,
      },
      secondary: {
        border: `1px solid ${C.border}`, background: 'transparent', color: C.text, borderRadius: '8px',
        minHeight: '38px', padding: '7px 16px', cursor: 'pointer', font: 'inherit', fontSize: '13px',
      },
      error: { margin: '10px 0', padding: '10px 12px', borderRadius: '8px', border: '1px solid rgba(220,80,80,.55)', fontSize: '13px', lineHeight: 1.55 },
    };

    function QrIcon() {
      return h('svg', { width: 13, height: 13, viewBox: '0 0 16 16', 'aria-hidden': true, fill: 'currentColor' },
        h('path', { d: 'M1 1h6v6H1V1zm2 2v2h2V3H3zm6-2h6v6H9V1zm2 2v2h2V3h-2zM1 9h6v6H1V9zm2 2v2h2v-2H3zm7-2h2v2h-2V9zm2 2h2v2h-2v-2zm-2 2h2v2h-2v-2z' }));
    }

    function PairingEntry() {
      return h('button', {
        type: 'button', style: styles.entryButton, onClick: () => setPairingOpen(true),
        title: '在 DSH 内显示声谈配对二维码', 'aria-haspopup': 'dialog',
        'data-testid': 'shengtan-pairing-entry',
      }, h(QrIcon), '声谈配对');
    }

    function PairingOverlay() {
      const open = usePairingOpen();
      const [data, setData] = useState(null);
      const [error, setError] = useState('');
      const [loading, setLoading] = useState(false);
      const [now, setNow] = useState(() => Math.floor(Date.now() / 1000));
      const requestRef = useRef(0);
      const abortRef = useRef(null);
      const cardRef = useRef(null);
      const previousFocusRef = useRef(null);
      const closeRef = useRef(null);

      const load = useCallback(async () => {
        if (abortRef.current) {
          try { abortRef.current.abort(); } catch (_) { /* already aborted */ }
        }
        const controller = typeof AbortController === 'function' ? new AbortController() : null;
        abortRef.current = controller;
        const requestId = ++requestRef.current;
        setLoading(true);
        setError('');
        try {
          const response = await fetch(PAIRING_URL, {
            method: 'GET', cache: 'no-store', credentials: 'same-origin',
            ...(controller ? { signal: controller.signal } : {}),
          });
          let body = null;
          try { body = await response.json(); } catch (_) { body = null; }
          if (requestId !== requestRef.current) return;
          if (!response.ok || !body || !body.qrDataUrl) {
            const message = body && body.error && body.error.message ? body.error.message : `配对路由返回 HTTP ${response.status}`;
            setData(null);
            setError(message);
          } else {
            setData(body);
            setNow(Math.floor(Date.now() / 1000));
          }
        } catch (err) {
          if (requestId !== requestRef.current) return;
          if (err && err.name === 'AbortError') return;
          setData(null);
          setError('无法读取配对邀请。请确认 dsh-shengtan-a2ui-bridge 插件已启用，并检查插件配置中的 pairingConfigPath / authToken。');
        } finally {
          if (requestId === requestRef.current) setLoading(false);
        }
      }, []);

      const close = useCallback(() => {
        abortRef.current?.abort?.();
        requestRef.current += 1;
        setPairingOpen(false);
      }, []);

      useEffect(() => {
        if (open) {
          previousFocusRef.current = document.activeElement;
          setData(null);
          setError('');
          load();
        } else {
          abortRef.current?.abort?.();
          requestRef.current += 1;
          setLoading(false);
          const previous = previousFocusRef.current;
          previousFocusRef.current = null;
          if (previous && typeof previous.focus === 'function') {
            try { previous.focus(); } catch (_) { /* element may be gone */ }
          }
        }
        return () => {
          if (abortRef.current) { try { abortRef.current.abort(); } catch (_) { /* ignore */ } }
        };
      }, [open, load]);

      useEffect(() => {
        if (!open) return undefined;
        const previousOverflow = document.body.style.overflow;
        document.body.style.overflow = 'hidden';
        const onKey = (event) => {
          if (event.key === 'Escape') {
            event.preventDefault();
            event.stopPropagation();
            close();
            return;
          }
          if (event.key === 'Tab' && cardRef.current) {
            const focusables = [...cardRef.current.querySelectorAll('button:not([disabled]), [href], [tabindex]:not([tabindex="-1"])')];
            if (focusables.length === 0) return;
            const first = focusables[0];
            const last = focusables[focusables.length - 1];
            if (event.shiftKey && document.activeElement === first) { event.preventDefault(); last.focus(); }
            else if (!event.shiftKey && document.activeElement === last) { event.preventDefault(); first.focus(); }
          }
        };
        document.addEventListener('keydown', onKey, true);
        const focusTimer = setTimeout(() => {
          if (cardRef.current) cardRef.current.focus();
        }, 0);
        return () => {
          document.body.style.overflow = previousOverflow;
          document.removeEventListener('keydown', onKey, true);
          clearTimeout(focusTimer);
        };
      }, [open, close]);

      useEffect(() => {
        if (!open || !data || !data.expiresAt) return undefined;
        const timer = setInterval(() => setNow(Math.floor(Date.now() / 1000)), 1000);
        return () => clearInterval(timer);
      }, [open, data]);

      if (!open) return null;

      const remaining = data && data.expiresAt ? data.expiresAt - now : 0;
      const expired = data && data.expiresAt ? remaining <= 0 : false;

      return h('div', {
        style: styles.backdrop, role: 'presentation', 'data-testid': 'shengtan-pairing-backdrop',
        onMouseDown: (event) => { if (event.target === event.currentTarget) close(); },
      }, h('div', {
        ref: cardRef, tabIndex: -1, role: 'dialog', 'aria-modal': 'true',
        'aria-labelledby': 'shengtan-pairing-title', 'aria-describedby': 'shengtan-pairing-desc',
        style: styles.card, 'data-testid': 'shengtan-pairing-modal',
      },
      h('div', { style: styles.header },
        h('div', null,
          h('h2', { id: 'shengtan-pairing-title', style: styles.title }, '声谈配对'),
          h('p', { id: 'shengtan-pairing-desc', style: styles.sub }, '在 DSH 本机生成二维码 · 声谈扫码并确认后即可使用当前 DSH 模型'),
        ),
        h('button', { ref: closeRef, type: 'button', style: styles.close, onClick: close, 'aria-label': '关闭配对弹窗' }, '关闭'),
      ),
      loading && !data ? h('p', { style: { ...styles.sub, marginTop: '18px' }, role: 'status' }, '正在生成配对二维码…') : null,
      error ? h('div', { style: styles.error, role: 'alert' },
        h('div', { style: { fontWeight: 700, marginBottom: '4px' } }, '暂时无法显示二维码'),
        h('div', null, error),
      ) : null,
      data ? h(React.Fragment, null,
        h('div', { style: styles.agentRow },
          h('span', { style: styles.agentName }, data.name || data.agentId),
          h('span', { style: styles.chip, 'data-testid': 'shengtan-pairing-agent' }, data.agentId),
          h('span', { style: styles.chip }, `127.0.0.1:${data.bindPort}`),
          h('span', { style: { ...styles.chip, color: expired ? '#d9534f' : C.text } }, expired ? '已过期' : `${formatRemaining(remaining)} 后过期`),
        ),
        h('div', { style: styles.qrWrap },
          h('img', { style: styles.qr, src: data.qrDataUrl, width: 304, height: 304, alt: `声谈配对二维码：${data.agentId}`, 'data-testid': 'shengtan-pairing-qr' }),
        ),
        h('div', { style: styles.fpRow },
          h('span', { style: styles.fpLabel }, 'SAFETY FINGERPRINT'),
          h('span', { style: styles.fpValue, 'data-testid': 'shengtan-pairing-fingerprint' }, prettyFingerprint(data.fingerprint)),
        ),
        h('ol', { style: styles.steps },
          h('li', null, '在声谈主界面点按顶部当前 Agent，进入 Agents 页。'),
          h('li', null, '点「绑定新 Agent」，把后置摄像头对准上方二维码。'),
          h('li', null, '核对屏幕指纹与上方一致，再点「确认绑定」。'),
        ),
        h('p', { style: styles.note }, '二维码含本机配对凭据，仅用于本机声谈；请勿截图外传。二维码过期后点「刷新二维码」重新生成（frpc 与 DSH 桥需保持运行）。'),
      ) : null,
      h('div', { style: { ...styles.actions, marginTop: data || error ? '12px' : '18px' } },
        h('button', { type: 'button', style: styles.secondary, onClick: load, disabled: loading }, loading ? '生成中…' : '刷新二维码'),
        h('button', { type: 'button', style: styles.primary, onClick: close }, '完成'),
      ),
      ));
    }

    return {
      inject: ['slots'],
      apply(ctx) {
        ctx.slots.inject('conversation.composer.dock', () => ctx.slots.register({
          name: 'conversation.composer.dock', id: 'shengtan-pairing', order: 25,
        }, PairingEntry));
        ctx.slots.inject('shell.overlay', () => ctx.slots.register({
          name: 'shell.overlay', id: 'shengtan-pairing-overlay', order: 90, registrant: 'dsh-shengtan-a2ui-bridge',
        }, PairingOverlay));
      },
    };
  },
});
