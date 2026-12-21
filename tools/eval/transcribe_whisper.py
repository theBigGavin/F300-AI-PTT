#!/usr/bin/env python3
"""Independent English ASR transcript generator (faster-whisper tiny.en, CPU int8)."""
import argparse, json, sys
from pathlib import Path
import numpy as np, soundfile as sf
from faster_whisper import WhisperModel
ap=argparse.ArgumentParser(); ap.add_argument('wav',nargs='+',type=Path); ap.add_argument('--model',default='tiny.en'); ap.add_argument('--root',default='.cache/whisper'); ap.add_argument('--out',type=Path); a=ap.parse_args()
model=WhisperModel(a.model,device='cpu',compute_type='int8',download_root=a.root)
rows=[]
for p in a.wav:
    x,sr=sf.read(str(p),dtype='float32',always_2d=False)
    if x.ndim>1: x=x.mean(axis=1)
    if sr!=16000: raise SystemExit('expected 16 kHz WAV')
    segments,info=model.transcribe(np.ascontiguousarray(x,dtype=np.float32),language='en',beam_size=5,vad_filter=False)
    text=' '.join(s.text.strip() for s in segments).strip(); rows.append({'file':str(p),'model':a.model,'language':'en','text':text}); print(p.name,'->',text,file=sys.stderr)
out=json.dumps({'schema':'shengtan.english-asr/1','results':rows},ensure_ascii=False,indent=2)
if a.out: a.out.write_text(out+'\n',encoding='utf-8')
print(out)
