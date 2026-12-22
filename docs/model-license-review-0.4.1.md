# 模型与数据集许可复核记录（0.4.1 / BUILD 38，2026-12-23）

> 目的：记录 0.4.1/38 生产变体实际打包的模型资产、当前能确认的许可/来源信息，以及尚未确认的再分发风险。本文是工程来源审计，**不是法律意见**；公开或商业分发前需由权利人/法务确认。

## 1. 实际打包资产（生产 kiosk/release/standalone）

| 资产 | 大小（B） | SHA-256 | 上游/来源 | 随包许可/条款 |
|---|---:|---|---|---|
| `assets/models/asr/model.int8.onnx` | 81,828,675 | `3ef6c193…b229ec` | ModelScope `crazyant/speech_paraformer_asr_nat-zh-cn-16k-common-vocab8358-onnx`（sherpa-onnx paraformer-zh-small 归档） | 随包 README 仅写来源 URL，**无许可文本** |
| `assets/models/punctuation/model.int8.onnx` | 75,519,198 | `65a3fb9f…d524b1` | ModelScope `iic/punc_ct-transformer_zh-cn-common-vocab272727-pytorch`（README 仅转换脚本） | **无许可文本** |
| `assets/models/tts-matcha/model-steps-2-int8.onnx` | 71,522,143 | `40f5cfb6…7b20f19` | ModelScope `dengcunqin/matcha_tts_zh_en_20251010` / icefall Matcha | **无 MODEL_CARD/许可文本** |
| `assets/models/tts-matcha/vocos-16khz-univ-int8.onnx` | 14,684,437 | `230f1ba6…4370dbf` | sherpa-onnx vocoder 发布 / Vocos | **无许可文本** |
| `assets/models/tts-piper-en/en_US-lessac-low.onnx` | 17,454,133 | `46068967…19465d` | Piper `vits-piper-en_US-lessac-low` | 随包 `MODEL_CARD` 指向 Blizzard 2013 lessac 数据集许可 URL，**未复核** |
| Matcha 词典/词表/FST | — | — | 随 matcha-icefall-zh-en 归档 | 无单独许可文本 |

软件组件许可（已随仓库提供文本）：sherpa-onnx（Apache-2.0）、ONNX Runtime 1.28.2（MIT，本地含 ARMv7 NEON 修改）、kaldi-native-fbank（Apache-2.0，本地含 RFFT-plan 修改）、Material Icons Round（Apache-2.0）。详见根目录 `THIRD_PARTY_NOTICES.txt` 与 `THIRD_PARTY_*_LICENSE.txt`。

## 2. 关键发现

1. **Piper `en_US-lessac-low` 的数据集条款是当前最明确的潜在商业使用风险**  
   随包 `assets/models/tts-piper-en/MODEL_CARD` 写明：
   - Dataset: `https://www.cstr.ed.ac.uk/projects/blizzard/2013/lessac_blizzard2013/`
   - License: `https://www.cstr.ed.ac.uk/projects/blizzard/2013/lessac_blizzard2013/license.html`
   
   该许可页面未在离线环境复核；Blizzard Challenge 2013 语音数据通常带研究/非商业限制。若生产或商业分发包含该声音，**在法务确认前应视为 blocker**；替代方案：换用条款明确的 Piper 声音、仅保留 Matcha 声音、或取得授权/自录声音。

2. **ASR / 标点 / Matcha / Vocos 的再分发许可均未在仓库内确认**  
   随包 README 只给出 ModelScope/sherpa-onnx 来源，不含许可文本；ModelScope 模型页/上游仓库条款未在离线环境逐项核对。内部试点可记录为已知风险；对外发布前需补齐许可证据。

3. **软件组件许可文本已补齐**：本轮新增 ORT MIT 与 kaldi-native-fbank Apache-2.0 全文，并在 `THIRD_PARTY_NOTICES.txt` 更正了实际 INT8 TTS 资产与各模型哈希（此前仍写全精度 Matcha）。

## 3. 发布前动作清单

- [ ] 法务/负责人复核 Piper lessac 的 Blizzard 2013 许可；若不兼容，替换英文声音并重新验收听感/OOV。
- [ ] 保存 Paraformer / 标点 / Matcha / Vocos 上游许可页面或授权邮件；确认是否允许随 APK 再分发与商业使用。
- [ ] 若上游条款要求署名/许可副本，把对应文本随包或随发行说明提供。
- [ ] 在 `THIRD_PARTY_NOTICES.txt` 记录复核结论（允许/限制/替换），并更新发布门禁。
- [ ] 对外公开仓库/Release 前再次确认：APK 与模型可公开下载是否符合各模型条款。

## 4. 现状判定

- 内部受控试点：可作为**已知风险**继续（模型条款尚未独立确认）。
- 公开/商业分发：**未通过**，至少 Piper lessac 声音需先解决数据集合规；其余模型需补齐再分发许可证据。
