#!/usr/bin/env python3
"""Run the model author's published zh-en ONNX reference pipeline on probe texts.

This is the golden reference: piper_phonemize eSpeak (en-us) + official
convert_to_gruut_en_us_strict + published model-steps-6.onnx/vocos FP32 + iSTFT.
It lets us separate pipeline/asset bugs from acoustic-model capability.
"""
from __future__ import annotations
import argparse, importlib.util, json, sys, time
from pathlib import Path
import numpy as np
import soundfile as sf
import kaldi_native_fbank as knf


def main():
    p = argparse.ArgumentParser()
    p.add_argument("--reference-script", type=Path, required=True)
    p.add_argument("--model", type=Path, required=True)
    p.add_argument("--vocoder", type=Path, required=True)
    p.add_argument("--vocab", type=Path, required=True)
    p.add_argument("--out-dir", type=Path, required=True)
    a = p.parse_args()
    spec = importlib.util.spec_from_file_location("official_matcha_ref", a.reference_script)
    ref = importlib.util.module_from_spec(spec); spec.loader.exec_module(ref)
    a.out_dir.mkdir(parents=True, exist_ok=True)
    am = ref.OnnxModel(str(a.model)); voc = ref.OnnxVocosModel(str(a.vocoder))
    pinyin_to_id = ref.create_pinyin_to_id_mapping(str(a.vocab))
    cases = [
        ("01-ai", "AI"),
        ("02-hello", "hello"),
        ("03-english-sentence", "Hello, this is an offline English test."),
        ("04-agent-wifi", "Agent WiFi"),
        ("05-not-ai-content", "not AI content"),
        ("06-mixed", "本机测试回复，不是 AI 内容。"),
        ("07-zh-en", "在这个快速发展的时代，人工智能正在改变我们的生活方式。hello,what is your name?你好,你叫什么名字？"),
    ]
    cfg = knf.StftConfig(n_fft=1024, hop_length=256, win_length=1024, window_type="hann", center=True, pad_mode="reflect", normalized=False)
    istft = knf.IStft(cfg)
    report = []
    for name, text in cases:
        ids = ref.split_and_process(pinyin_to_id, text)
        t0 = time.time(); mel = am(np.array([ids], dtype=np.int64)); mag, x, y = voc(mel)
        st = knf.StftResult(real=(mag*x)[0].transpose().reshape(-1).tolist(), imag=(mag*y)[0].transpose().reshape(-1).tolist(), num_frames=mag.shape[2])
        wav = np.asarray(istft(st), dtype=np.float32); elapsed = (time.time()-t0)*1000
        path = a.out_dir / f"{name}.wav"; sf.write(str(path), wav, am.sample_rate, "PCM_16")
        report.append({"name": name, "text": text, "tokens": ids, "tokenSymbols": [next((k for k,v in pinyin_to_id.items() if v==i and k!=" "), "<space>") for i in ids], "model": a.model.name, "synthesisMs": round(elapsed,1), "samples": len(wav), "durationMs": round(len(wav)*1000/am.sample_rate,1), "rtf": elapsed/(len(wav)*1000/am.sample_rate)})
        print(name, "ids", len(ids), "ms", round(elapsed,1), "dur", round(len(wav)/am.sample_rate,2), "rtf", round(report[-1]["rtf"],3), "tokens", " ".join(report[-1]["tokenSymbols"]), flush=True)
    (a.out_dir/"report.json").write_text(json.dumps(report, ensure_ascii=False, indent=2)+"\n", encoding="utf-8")


if __name__ == "__main__": main()
