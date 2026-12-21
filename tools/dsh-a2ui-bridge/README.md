# dsh-shengtan-a2ui-bridge

Host-only DeepSeek Harness plugin that exposes a local OpenAI-compatible endpoint for the Shengtan (声谈) voice client and answers each chat request with the final text of a real DSH Host Agent session, encoded as an `a2ui/1` `VoiceReply` envelope.

See [docs/DETAIL.md](docs/DETAIL.md) for endpoints, configuration, the reply contract and limitations. The installed bundle's detail page shows the same document.

Quick start after installing into a profile (defaults to `127.0.0.1:11435`):

```powershell
Invoke-RestMethod 'http://127.0.0.1:11435/health'
$body = @{ model = 'dsh-a2ui'; messages = @(@{ role = 'user'; content = '请用一句中文回答：声谈测试是否成功？' }) } | ConvertTo-Json -Depth 6
Invoke-RestMethod -Method Post -Uri 'http://127.0.0.1:11435/v1/chat/completions' -ContentType 'application/json; charset=utf-8' -Body ([Text.Encoding]::UTF8.GetBytes($body))
```
