# dsh-shengtan-a2ui-bridge

DeepSeek Harness bundle (Host + Web Client) for the Shengtan (声谈) voice client. The Host half exposes a local OpenAI-compatible endpoint and answers each chat request with the final text of a real DSH Host Agent session, encoded as an `a2ui/1` `VoiceReply` envelope. The Client half adds a **声谈配对** entry under the conversation composer and opens a centered modal in `shell.overlay` with a freshly generated pairing QR code, fingerprint and expiry countdown.

See [docs/DETAIL.md](docs/DETAIL.md) for endpoints, configuration, the reply contract and limitations. The installed bundle's detail page shows the same document.

## Pairing from DSH

Configure `authToken` plus either inline/file pairing credentials via `pairingConfigPath` (JSON with `agentId`, `name`, `serverName`, `secretKey`, `bindPort`, `frpsAddr`, `frpsPort`, `frpsToken`, `fingerprint`, optional `apiBasePath`/`ttlSeconds`). The Host half registers the same-origin, authenticated route `GET /shengtan/pairing/invite` on the DSH WebServer; the Client fetches it with the normal DSH browser session and renders the QR in the modal. No cross-origin call to `127.0.0.1:11435` is made from the page.

The bridge also exposes `GET /pairing/invite` directly on its loopback port for loopback tooling/tests (Host/Origin guards apply; `allowedOrigins` may list the DSH GUI origin). Keys are read only from the server-side pairing config; they never appear in logs or client source.

Quick start after installing into a profile (defaults to `127.0.0.1:11435`):

```powershell
Invoke-RestMethod 'http://127.0.0.1:11435/health'
$body = @{ model = 'dsh-a2ui'; messages = @(@{ role = 'user'; content = '请用一句中文回答：声谈测试是否成功？' }) } | ConvertTo-Json -Depth 6
Invoke-RestMethod -Method Post -Uri 'http://127.0.0.1:11435/v1/chat/completions' -ContentType 'application/json; charset=utf-8' -Body ([Text.Encoding]::UTF8.GetBytes($body))
```
