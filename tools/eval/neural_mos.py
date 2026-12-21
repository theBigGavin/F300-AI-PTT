#!/usr/bin/env python3
"""Automatic neural MOS proxies (DNSMOS P.835 non-personalized, bundled ONNX) for TTS WAVs."""
import argparse,json,sys
from pathlib import Path
from speechmos import dnsmos
ap=argparse.ArgumentParser(); ap.add_argument('wav',nargs='+',type=Path); ap.add_argument('--out',type=Path); a=ap.parse_args(); rows=[]
for p in a.wav:
    d=dnsmos.run(str(p),sr=16000,model_type='dnsmos',return_df=False)
    r={'file':str(p),'dnsmosOvrl':round(float(d['ovrl_mos']),4),'dnsmosSig':round(float(d['sig_mos']),4),'dnsmosBak':round(float(d['bak_mos']),4),'dnsmosP808':round(float(d['p808_mos']),4)}; rows.append(r); print(p.name,r,file=sys.stderr)
out=json.dumps({'schema':'shengtan.neural-mos/1','model':'DNSMOS P.835 v8 ONNX non-personalized','results':rows},indent=2)
if a.out: a.out.write_text(out+'\n',encoding='utf-8')
