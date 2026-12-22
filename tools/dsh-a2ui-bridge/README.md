# dsh-shengtan-a2ui-bridge

DeepSeek Harness bundle (Host + Web Client) for the Shengtan (声谈) voice client. The Host half exposes a local OpenAI-compatible endpoint and answers each chat request with the final text of a real DSH Host Agent session, encoded as an `a2ui/1` `VoiceReply` envelope. The Client half adds a **声谈配对** entry under the conversation composer and opens a centered modal in `shell.overlay` with a freshly generated pairing QR code, fingerprint and expiry countdown.

See [docs/DETAIL.md](docs/DETAIL.md) for endpoints, configuration, the reply contract and limitations. The installed bundle's detail page shows the same document.

## Pairing from DSH

Pairing credentials live in `pairingConfigPath` (default `~/.dsh/shengtan/pairing.json`; JSON with `agentId`, `name`, `serverName`, `secretKey`, `bindPort`, `frpsAddr`, `frpsPort`, `frpsToken`, `fingerprint`, optional `apiBasePath`/`ttlSeconds`/`apiToken`). The pairing file's `apiToken` is the active Bearer/QR credential; `config.authToken` is the fallback when the file has none. The first setup save seeds the file with `authToken` (existing phones keep working); submitting with `rotateApiToken:true` (client checkbox 「轮换 API token（撤销已配对设备）」, available from 重新配置 / 轮换) generates a new 64-hex token and revokes the old one immediately. Host route `POST /shengtan/pairing/setup` (same-origin DSH session, auth required) validates the form fields, probes the frps TLS leaf certificate SHA-256 when no fingerprint is supplied, and writes the file atomically (0600 best effort); re-saving keeps the token and rotates `secretKey`. The DSH client (v1.2.0) shows a setup form inside the pairing modal when no pairing file exists (`pairing_not_configured`) or when the user chooses 重新配置: Agent name/ID, optional frpc proxy name, frps host/port, frps token (password field with a 显示/隐藏 visibility toggle, `autocomplete=new-password` while hidden), local bind port. Submitting POSTs the same-origin setup route, shows the route's validation/frps errors inline, and on success reloads the invite QR automatically. The Host half registers the same-origin, authenticated route `GET /shengtan/pairing/invite` on the DSH WebServer; the Client fetches it with the normal DSH browser session and renders the QR in the modal. No cross-origin call to `127.0.0.1:11435` is made from the page.

## Optional managed Agent frpc

`frpcBinaryPath` defaults to empty: run Agent-side frpc yourself (current deployment). Set it to an absolute frpc executable path and the Host will render a `*.frpc.toml` next to the pairing file from the pairing credentials (stcp proxy named `serverName` → `127.0.0.1:<bridge port>`), spawn `frpc -c <file>`, restart it 3 s after an unexpected exit, resync after pairing saves, and terminate it when the plugin stops. The generated file contains secrets (0600 on POSIX; Windows relies on user-profile ACLs). This requires DSH to stay running and is not a Windows service; the public frps certificate is still only opportunistically encrypted unless frpc TLS verification is configured separately.

## Workspace and sessions

Voice sessions no longer fall back to the desktop profile directory. Each request resolves an explicit workspace: pairing-file `workspacePath` (editable in the DSH 声谈配对 setup form) → plugin `config.workspacePath` → default `~/Documents/声谈`; the directory is created on demand, registered through `ctx.workspaceRegistry.create(path, title)` (default title 声谈), the session is created with `meta.cwd=workspace.path`, and `workspace.attachSession(sessionId)` puts it under that workspace in the DSH GUI. `/health` reports `workspace: { title, path }`. An unavailable directory returns 503 `workspace_unavailable` instead of silently falling back. Current limitation: every voice request is still a fresh DSH session, so the workspace gains one session per turn; per-conversation session reuse/resume and F300-side workspace/session browsing are designed in `docs/workspace-session-design.md` and are the next priority.

## Sticky sessions and workspace selection (Round 60)

Optional headers on `POST /v1/chat/completions`: `X-F300-Session-Id` resumes an existing persisted DSH session (`ctx.agents.resume`) and submits only the new user message; the response carries the actual session id in `X-DSH-Session-Id`. If resume fails (missing session / unsupported runtime), the bridge creates a fresh session in the configured/selected workspace with the normal context prompt and returns `X-F300-Session-Reset: 1`. `X-F300-Workspace-Id` selects a registered DSH workspace for a new session (`meta.cwd` + attach); resumed sessions keep their original workspace. Selection APIs (Bearer required, same token as chat): `GET /shengtan/workspaces` → `{status, default, workspaces:[{id,title,path,sessionCount,isDefault}]}`; `POST /shengtan/workspaces` `{path,title?}` creates/reuses a workspace for a directory; `GET /shengtan/sessions?workspaceId=…` lists up to 50 attached sessions with id/title/createdAt/updatedAt/cwd (titles from DSH's title fold; no message bodies yet). The F300 app stores the returned session id per Agent, clears it on 新建对话, and (Round 63) ships the native 工作区与会话 screen (`TeWorkspaceActivity`) plus `GET /shengtan/sessions/{id}/messages` — a Bearer-protected, read-only transcript for sessions attached to a workspace: newest 40 user/assistant text messages (each ≤4,000 chars), system/tool/reasoning/attempt events excluded, `truncated` flag, title from `readTitle` with short-id fallback, 404 for unknown/unattached sessions. Live activation of any Round 57+ feature requires reloading the DSH plugin.

## Conversation context

`conversationContext` defaults to `last_user` (only the final user message is sent). Set it to `bounded` (as the F300 desktop profile does) to prepend up to the last 6 user/assistant history turns as text context; prior `a2ui/1` assistant envelopes are decoded to their spoken text and system/developer/tool messages are ignored. Each request still uses a fresh DSH session; DSH's own system prompt comes from the Host, and older/longer history is truncated.

The bridge also exposes `GET /pairing/invite` directly on its loopback port for loopback tooling/tests (Host/Origin guards apply; `allowedOrigins` may list the DSH GUI origin). Keys are read only from the server-side pairing config; they never appear in logs or client source.

`timeoutMs` defaults to `0` (no forced turn timeout): the F300 app waits for a reply until network failure or explicit user cancel (B / 取消发送, which closes the HTTP request and aborts the Agent). Set `timeoutMs` to a positive millisecond value (100..3,600,000) only when an operator hard cap is desired; an expired explicit cap still returns 504 `upstream_timeout`.

Quick start after installing into a profile (defaults to `127.0.0.1:11435`):

```powershell
Invoke-RestMethod 'http://127.0.0.1:11435/health'
$body = @{ model = 'dsh-a2ui'; messages = @(@{ role = 'user'; content = '请用一句中文回答：声谈测试是否成功？' }) } | ConvertTo-Json -Depth 6
Invoke-RestMethod -Method Post -Uri 'http://127.0.0.1:11435/v1/chat/completions' -ContentType 'application/json; charset=utf-8' -Body ([Text.Encoding]::UTF8.GetBytes($body))
```
