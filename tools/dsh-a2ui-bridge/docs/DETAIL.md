# Shengtan A2UI bridge

This Host-only plugin lets the Shengtan (声谈) voice client talk to a real DeepSeek Harness Agent in the running desktop Host. It is not a canned reply server: each request creates its own DSH session, sends the prompt through `agent.followup()`, waits for the durable turn to end, and reads the committed `assistant/message` text from that session's log.

## Endpoints

Default listener: `http://127.0.0.1:11435` (loopback only unless configured otherwise).

| Method and path | Result |
|---|---|
| `GET /health` | `{status:"ok", protocol:"a2ui/1", plugin, version, model:{id, provider, model, reasoningEffort?, source}}`. No credentials or prompt data. |
| `GET /v1/models` | OpenAI model list containing `dsh-a2ui`; also lists the active model id when it differs. |
| `POST /v1/chat/completions` | Standard non-streaming `chat.completion` JSON. `choices[0].message.content` is a string of compact JSON forming an `a2ui/1` envelope with one `VoiceReply` surface. |

### Example

```powershell
$body = @{ model = 'dsh-a2ui'; messages = @(@{ role = 'user'; content = '请用一句中文回答：声谈测试是否成功？' }) } | ConvertTo-Json -Depth 6
$reply = Invoke-RestMethod -Method Post -Uri 'http://127.0.0.1:11435/v1/chat/completions' -ContentType 'application/json; charset=utf-8' -Body ([Text.Encoding]::UTF8.GetBytes($body))
$envelope = $reply.choices[0].message.content | ConvertFrom-Json
$envelope.speak                                   # actual final model reply
$envelope.messages[0].createSurface.components[0] # VoiceReply, text = same actual reply
```

The response headers include `X-DSH-Session-Id` (the real persisted DSH session) and `X-DSH-Protocol: a2ui/1`. `model` is the actual model reported by the committed assistant message. `usage` is included only when every committed assistant message reported a complete token sample; it is real provider accounting, not an estimate. DSH counts cached input separately, so OpenAI `prompt_tokens` is the aggregate of uncached, cache-read and cache-write input, `completion_tokens` is output, and `prompt_tokens_details.cached_tokens` reports cache reads.

## Configuration

Override the row's `config` in the profile patch (or through the profile's normal plugin configuration path):

| Field | Default | Meaning |
|---|---|---|
| `host` | `"127.0.0.1"` | Listen address. |
| `port` | `11435` | Listen port, 1–65535. |
| `timeoutMs` | `120000` | Per-request budget covering agent creation and the turn; on expiry the session is cancelled and the HTTP call returns an OpenAI-style 504 error. |
| `maxBodyBytes` | `262144` | Maximum request body; larger bodies get 413. |
| `maxConcurrent` | `8` | Simultaneous completions; excess requests get a 429 error. Each accepted request still gets its own session. |
| `allowHostTools` | `false` | When false, the bridge applies a scoped `agentCtx.tools.restrict({allow: []})` during Agent setup, so voice turns are plain conversation with no inherited Host tools. Set true to keep the Host's normal tools for bridge sessions. |
| `authToken` | `""` | Optional per-device Bearer credential; when non-empty it must be at least 24 characters. Configured, `POST /v1/chat/completions` requires `Authorization: Bearer <token>` or returns 401 `invalid_api_key`. `/health` stays unauthenticated for reachability probes. |
| `allowedHosts` | loopback binding accepts any loopback Host (`127.0.0.1`/`localhost`/`[::1]`, any port, to cover the F300 visitor's local bind port); non-loopback bindings must set it explicitly | Lowercase `host[:port]` allow-list. Mismatch returns 403 `forbidden_host` and blocks DNS rebinding. |
| `allowedOrigins` | `[]` | Allowed browser origins (`http(s)://host[:port]`). Any request carrying `Origin` is rejected with 403 `forbidden_origin` unless listed; native F300 requests send no Origin. |
| `pairingConfigPath` | `""` | Optional path to the Agent-side pairing credential JSON (`agentId`, `name`, `serverName`, `secretKey`, `bindPort`, `frpsAddr`, `frpsPort`, `frpsToken`, `fingerprint`, optional `apiBasePath`/`ttlSeconds`). With `authToken` and this path configured, the DSH client UI can show a fresh pairing QR. Secrets are never logged or committed. |
| `conversationContext` | `"last_user"` | `last_user`: send only the final user message (earlier turns/system/assistant are dropped). `bounded`: prepend at most the last 6 user/assistant history entries as context before the final user message (assistant `a2ui/1` envelopes are decoded to their spoken text, never replayed raw; system/developer/tool messages are always ignored; each entry <=1500 chars and the total transcript <=6000 chars). The F300 desktop profile currently sets `bounded`. |
| `provider`, `model` | unset | Optional route pair. Both must be set to override the live `ctx.agentDefaultModel.currentSelection()`. |
| `reasoningEffort` | unset | Optional adapter reasoning effort. Overrides the default for the chosen route; a configured provider/model pair does not inherit the old route's effort. |

Example override: `config: { port: 11436, provider: deepseek, model: deepseek-chat }`.

## Request and reply contract

- `messages` must be an array containing a `user` message. The bridge reads the **last** user message. Its `content` may be a string or an array of `{type:"text", text:"..."}` parts; multiple parts are joined with a newline. Blank or missing prompts are rejected with 400.
- Earlier turns are not replayed. System, developer, assistant and tool messages in the request are ignored. The DSH agent still uses its own normal runtime prompt. With the default `allowHostTools:false`, no inherited Host tools are exposed to that bridge-owned Agent; other sessions in the Host are unaffected.
- Successful replies have `message.role === "assistant"`, a string `content`, and `finish_reason` `"stop"` (or `"length"` when the model hit its output ceiling). The string is compact JSON:

```json
{"f300":"a2ui/1","speak":"<trimmed final assistant text>","messages":[{"version":"1.0","createSurface":{"surfaceId":"dsh-<uuid>","catalogId":"https://f300.aiptt.local/catalogs/voice/v1/catalog.json","components":[{"id":"root","component":"VoiceReply","label":"声谈 · DSH","meta":"DSH · <provider/model>","tone":"calm","text":"<same text>","duration":"0:00","playing":false,"playLabel":"重播","playAction":{"event":{"name":"replay_reply"}}}]}}]}
```

- `speak` and the component's `text` are the trimmed real assistant text. Quotes, newlines and Markdown are escaped by JSON serialization, never interpolated into invalid JSON.
- Only committed `assistant/message` text blocks count. Reasoning blocks, transient stream attempts, tool output, user input and error fragments are never returned as the assistant reply.
- Errors use `{"error":{"message","type","param":null,"code"}}` with 400 for malformed JSON or invalid requests, 404 for unknown routes, 405 for wrong methods, 413 for oversized bodies, 429 for concurrency or provider rate limits, 504 for bridge/provider timeouts, 502 for failed or incomplete model turns, and 500/503 for bridge/runtime failures. Raw upstream errors and secrets are not echoed; diagnostic logs contain only safe status/code/session metadata.

## Limitations and operational notes

- **One DSH session per request; optional bounded text context.** Every request still creates a fresh DSH session and returns only its final text; it is not a full Chat Completions implementation (no streaming/`"stream":true` returns 400, no tools/function calling, no multimodal parts, no `n`/logprobs). With `conversationContext:"last_user"` (default) only the last user message is sent and earlier turns are ignored. With `"bounded"`, the last up to 6 text-only user/assistant turns are prepended to the prompt as bounded context; assistant `a2ui/1` envelopes are decoded to their spoken text, system/developer/tool messages are ignored, and per-message/total caps apply. This gives follow-up memory within the F300's stored 12-message window, but DSH's own system prompt still comes from the Host (the F300 `systemPrompt` is not forwarded), older turns are truncated, and prompt tokens grow with history.
- **Real sessions, real cost and data.** Each request is a new DSH session on the configured default model and consumes provider quota. Completed sessions remain in the DSH session store for inspection and are not deleted by the bridge; their prompts and replies are therefore stored there. Avoid sending secrets or regulated data that you would not put in a normal DSH session.
- **Tools are off by default.** Without `allowHostTools:true`, the created Agent has the normal DSH prompt but no inherited tools, so it replies in one conversational turn and cannot run code, read files or use computer control through the bridge. If the operator explicitly sets `allowHostTools:true`, the created session keeps the Host's configured tools and permissions: a prompt can then make the model call code/computer-use, filesystem or shell tools, take many extra turns, consume more quota and read or change data. During development, before this restriction was added, the simple Chinese smoke prompt made the unrestricted agent perform many tool calls, and one run exhausted the initial 120-second budget. Only enable tools for trusted prompts and deployments, and monitor cost and side effects.
- **Optional Bearer authentication plus Host/Origin guards, still no TLS.** Defaults bind only loopback. With `authToken` set, chat completions require `Authorization: Bearer`; `/health` stays open for F300 reachability probes. Loopback Hosts (including visitor ports) are accepted by default; non-loopback Hosts and any unlisted `Origin` are rejected. The bridge itself is plain HTTP; cross-host encryption relies on frp stcp/TLS. Do not bind to a non-loopback address without `allowedHosts` and an additional network security layer.
- **Pairing inside DSH (v1.1.0).** The Client registers a compact 声谈配对 entry in the conversation composer dock. Clicking it opens a centered modal in the app-root `shell.overlay` slot (QR, Agent name/ID, port, expiry countdown, safety fingerprint, refresh; Escape/backdrop close, Tab focus trap, body scroll lock). The Client only calls the same-origin `GET /shengtan/pairing/invite` route registered by the Host half on the DSH WebServer (`auth: required`, using the normal DSH browser session); it does not fetch the bridge port cross-origin and requires no CORS. The bridge port also exposes a direct `GET /pairing/invite` (protected by Host/Origin guards) for loopback tooling and tests. The QR contains the long-lived `frpsToken`, `secretKey` and `apiToken`; show it only on the local machine and do not screenshot/share it. `ttlSeconds` bounds only the QR validity, not a one-time redemption.
- **Static presentation fields.** `duration:"0:00"`, `playing:false`, `tone:"calm"` and the replay action are fixed VoiceReply presentation metadata required by the protocol; the bridge neither synthesizes audio nor measures speech duration. It always emits a `VoiceReply` surface; it does not ask the model to produce arbitrary A2UI components.
- **Model behavior.** The reply is only as available and accurate as the configured provider/model. Provider failures, rate limits, cancellation or timeout return the error statuses above and never fall back to canned text. If a turn finishes without non-blank assistant text, the bridge returns a 502 error.
- **Lifecycle.** Disabling, reloading or otherwise disposing the plugin stops accepting connections, cancels in-flight bridge requests, waits for their Agent handles to be disposed, closes server sockets, and leaves already persisted session logs intact. Shutdown waits up to 15 seconds for in-flight handles before force-closing remaining sockets. Restarting the plugin does not resume old sessions; every request always starts a new one.
