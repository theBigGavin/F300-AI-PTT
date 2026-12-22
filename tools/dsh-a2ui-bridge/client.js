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
    const SETUP_URL = '/shengtan/pairing/setup';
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
      form: { display: 'grid', gap: '10px', marginTop: '14px' },
      field: { display: 'grid', gap: '4px' },
      fieldLabel: { fontSize: '12px', fontWeight: 600, lineHeight: 1.4 },
      fieldHint: { fontSize: '11px', lineHeight: 1.45, color: C.muted },
      input: {
        width: '100%', boxSizing: 'border-box', minHeight: '40px', padding: '8px 10px',
        borderRadius: '8px', border: `1px solid ${C.border}`, background: C.inset, color: C.text,
        font: 'inherit', fontSize: '14px',
      },
      row2: { display: 'grid', gridTemplateColumns: '1fr 1fr', gap: '10px' },
      tokenRow: { display: 'flex', gap: '8px', alignItems: 'center' },
      tokenToggle: {
        flex: '0 0 auto', minHeight: '40px', padding: '0 12px', borderRadius: '8px',
        border: `1px solid ${C.border}`, background: 'transparent', color: C.text,
        cursor: 'pointer', font: 'inherit', fontSize: '12px', fontWeight: 600,
      },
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
      const [setupOpen, setSetupOpen] = useState(false);
      const [setupBusy, setSetupBusy] = useState(false);
      const [setupError, setSetupError] = useState('');
      const [showToken, setShowToken] = useState(false);
      const [rotateToken, setRotateToken] = useState(false);
      const [setup, setSetup] = useState({
        agentId: 'DSH-LOCAL', name: 'DSH 桌面 Agent', serverName: '',
        frpsAddr: '', frpsPort: '7000', frpsToken: '', bindPort: '18102',
        workspacePath: '',
      });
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
            // A fresh install without a pairing file goes straight to the setup form; other
            // errors (bad file, frps down) keep the error box and offer "重新配置".
            setSetupOpen(Boolean(body && body.error && body.error.code === 'pairing_not_configured'));
          } else {
            setData(body);
            setSetupOpen(false);
            setSetupError('');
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

      const updateSetup = useCallback((key) => (event) => {
        const value = event && event.target ? event.target.value : '';
        setSetup((previous) => ({ ...previous, [key]: value }));
      }, []);

      const submitSetup = useCallback(async (event) => {
        if (event && typeof event.preventDefault === 'function') event.preventDefault();
        if (setupBusy) return;
        setSetupBusy(true);
        setSetupError('');
        try {
          const response = await fetch(SETUP_URL, {
            method: 'POST', cache: 'no-store', credentials: 'same-origin',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({
              agentId: setup.agentId.trim(), name: setup.name.trim(), serverName: setup.serverName.trim(),
              frpsAddr: setup.frpsAddr.trim(), frpsPort: Number(setup.frpsPort), frpsToken: setup.frpsToken,
              bindPort: Number(setup.bindPort), rotateApiToken: rotateToken, workspacePath: setup.workspacePath.trim(),
            }),
          });
          let body = null;
          try { body = await response.json(); } catch (_) { body = null; }
          if (!response.ok || !body || body.status !== 'ok') {
            const message = body && body.error && body.error.message ? body.error.message : `保存配对设置失败（HTTP ${response.status}）`;
            setSetupError(message);
            return;
          }
          setSetupOpen(false);
          setShowToken(false);
          setRotateToken(false);
          setSetup((previous) => ({ ...previous, frpsToken: '' }));
          await load();
        } catch (err) {
          setSetupError('无法保存配对设置。请确认 dsh-shengtan-a2ui-bridge 插件已启用，并检查 frps 地址/端口与网络。');
        } finally {
          setSetupBusy(false);
        }
      }, [setup, setupBusy, rotateToken, load]);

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
          setSetupError('');
          setSetupOpen(false);
          setShowToken(false);
          setRotateToken(false);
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
            const focusables = [...cardRef.current.querySelectorAll('input:not([disabled]), select:not([disabled]), textarea:not([disabled]), button:not([disabled]), [href], [tabindex]:not([tabindex="-1"])')];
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
      const showSetup = setupOpen;
      const startReconfigure = () => {
        if (data) {
          setSetup({
            agentId: data.agentId || '', name: data.name || '', serverName: data.serverName || '',
            frpsAddr: data.frpsAddr || '', frpsPort: String(data.frpsPort != null ? data.frpsPort : 7000),
            frpsToken: '', bindPort: String(data.bindPort != null ? data.bindPort : 18102),
            workspacePath: data.workspacePath || '',
          });
        }
        setRotateToken(false);
        setSetupError('');
        setSetupOpen(true);
      };
      const field = (id, label, key, options = {}) => h('label', { style: styles.field, htmlFor: `shengtan-setup-${id}` },
        h('span', { style: styles.fieldLabel }, label),
        h('input', {
          id: `shengtan-setup-${id}`, type: options.type || 'text', inputMode: options.inputMode,
          value: setup[key], onChange: updateSetup(key), placeholder: options.placeholder || '',
          autoComplete: options.autoComplete || 'off', spellCheck: false, required: Boolean(options.required),
          style: styles.input, 'data-testid': `shengtan-setup-${id}`, 'aria-describedby': options.hint ? `shengtan-setup-${id}-hint` : undefined,
        }),
        options.hint ? h('span', { id: `shengtan-setup-${id}-hint`, style: styles.fieldHint }, options.hint) : null,
      );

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
      loading && !data && !showSetup ? h('p', { style: { ...styles.sub, marginTop: '18px' }, role: 'status' }, '正在生成配对二维码…') : null,
      error && !showSetup ? h('div', { style: styles.error, role: 'alert', 'data-testid': 'shengtan-pairing-error' },
        h('div', { style: { fontWeight: 700, marginBottom: '4px' } }, '暂时无法显示二维码'),
        h('div', null, error),
      ) : null,
      showSetup ? h('form', { style: styles.form, onSubmit: submitSetup, noValidate: true, 'data-testid': 'shengtan-pairing-setup-form' },
        h('p', { style: { ...styles.sub, margin: '0' } }, data ? '修改本机配对信息：保存后会轮换 secretKey 并刷新二维码；已配对手机通常需重新扫码。' : '首次使用：填写本机 Agent 与 frps 连接信息，保存后自动生成配对二维码。'),
        field('name', 'Agent 名称 *', 'name', { required: true, placeholder: '例如：DSH 桌面 Agent' }),
        field('agent-id', 'Agent ID *', 'agentId', { required: true, placeholder: '例如：DSH-LOCAL', hint: '显示在声谈 Agents 页，仅字母、数字、点、短横线、下划线，最长 64 字符。' }),
        field('server-name', 'frpc 代理名（可选）', 'serverName', { placeholder: '默认同 Agent ID 小写', hint: '必须与 Agent 侧 frpc 配置中的代理名一致。' }),
        h('div', { style: styles.row2 },
          field('frps-addr', 'frps 地址 *', 'frpsAddr', { required: true, placeholder: '域名或 IP' }),
          field('frps-port', 'frps 端口 *', 'frpsPort', { required: true, inputMode: 'numeric', placeholder: '7000' }),
        ),
        h('div', { style: styles.field },
          h('label', { htmlFor: 'shengtan-setup-frps-token', style: styles.fieldLabel }, 'frps 登录 token *'),
          h('div', { style: styles.tokenRow },
            h('input', {
              id: 'shengtan-setup-frps-token', type: showToken ? 'text' : 'password', value: setup.frpsToken,
              onChange: updateSetup('frpsToken'), placeholder: '与 frps 配置一致',
              autoComplete: showToken ? 'off' : 'new-password', spellCheck: false, required: true,
              style: { ...styles.input, flex: '1 1 auto' }, 'data-testid': 'shengtan-setup-frps-token',
            }),
            h('button', {
              type: 'button', style: styles.tokenToggle, 'data-testid': 'shengtan-setup-toggle-token',
              'aria-label': showToken ? '隐藏 frps token' : '显示 frps token', 'aria-pressed': showToken ? 'true' : 'false',
              onClick: (event) => { event.preventDefault(); setShowToken((value) => !value); },
            }, showToken ? '隐藏' : '显示'),
          ),
          h('span', { style: styles.fieldHint }, '仅保存在本机配对文件（0600）；默认隐藏输入内容。'),
        ),
        field('bind-port', '本机回连端口 *', 'bindPort', { required: true, inputMode: 'numeric', placeholder: '18102', hint: '声谈经隧道回连本机的端口，默认 18102。' }),
        field('workspace-path', '声谈工作区目录（可选）', 'workspacePath', { placeholder: '留空 = ~/Documents/声谈', hint: '声谈的 DSH 会话在此目录创建并归入同名工作区；支持绝对路径或 ~/ 开头，留空使用默认 ~/Documents/声谈。' }),
        h('label', { style: { display: 'flex', gap: '8px', alignItems: 'flex-start', fontSize: '12px', lineHeight: 1.5, cursor: 'pointer' }, htmlFor: 'shengtan-setup-rotate' },
          h('input', {
            id: 'shengtan-setup-rotate', type: 'checkbox', checked: rotateToken,
            onChange: (event) => setRotateToken(Boolean(event.target.checked)),
            'data-testid': 'shengtan-setup-rotate', 'aria-describedby': 'shengtan-setup-rotate-hint',
            style: { flex: '0 0 auto', width: '18px', height: '18px', marginTop: '1px', accentColor: C.accent },
          }),
          h('span', null,
            h('span', { style: styles.fieldLabel }, '轮换 API token（撤销已配对设备）'),
            h('span', { id: 'shengtan-setup-rotate-hint', style: styles.fieldHint }, '勾选后生成新 token：旧手机立即无法访问本桥，需重新扫码；不勾选则保留现有 token。'),
          ),
        ),
        setupError ? h('div', { style: styles.error, role: 'alert', 'data-testid': 'shengtan-pairing-setup-error' },
          h('div', { style: { fontWeight: 700, marginBottom: '4px' } }, '无法保存配对设置'),
          h('div', null, setupError),
        ) : null,
        h('p', { style: styles.note }, '保存时 Host 会连接 frps 读取 TLS 证书指纹（约数秒），并写入本机配对文件（0600）。Agent 侧 frpc 仍需自行保持运行，代理名与上方一致并指向本机 DSH 桥；重新保存会轮换 secretKey；apiToken 默认保留，勾选「轮换 API token」会立即撤销旧 token。'),
        h('div', { style: { ...styles.actions, marginTop: '4px' } },
          h('button', { type: 'button', style: styles.secondary, onClick: () => { if (data) { setSetupOpen(false); setSetupError(''); } else { close(); } }, disabled: setupBusy }, data ? '返回二维码' : '取消'),
          h('button', { type: 'submit', style: styles.primary, disabled: setupBusy, 'data-testid': 'shengtan-pairing-setup-submit' }, setupBusy ? '保存并生成二维码…' : '保存并生成二维码'),
        ),
      ) : null,
      data && !showSetup ? h(React.Fragment, null,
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
      !showSetup ? h('div', { style: { ...styles.actions, marginTop: data || error ? '12px' : '18px' } },
        error && !data ? h('button', { type: 'button', style: styles.secondary, onClick: startReconfigure, 'data-testid': 'shengtan-pairing-reconfigure' }, '重新配置') : null,
        data ? h('button', { type: 'button', style: styles.secondary, onClick: startReconfigure, 'data-testid': 'shengtan-pairing-reconfigure' }, '重新配置 / 轮换') : null,
        h('button', { type: 'button', style: styles.secondary, onClick: load, disabled: loading }, loading ? '生成中…' : '刷新二维码'),
        h('button', { type: 'button', style: styles.primary, onClick: close }, '完成'),
      ) : null,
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
