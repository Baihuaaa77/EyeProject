"""离线复核 iPhone 看近录像。只在本机处理，输出含眼区像素，请勿提交。"""
import argparse
import json
from pathlib import Path
import struct

import cv2
import numpy as np


def prepare(folder, out, result=None):
    manifest = json.loads((folder / 'manifest.json').read_text(encoding='utf-8'))
    origin = manifest['videoTimeOriginMs']
    if out.suffix != '.near' or out.exists() or out.with_suffix('.zero').exists():
        raise ValueError('请使用新的 .near 文件，避免上次校准值混入')
    zero = None
    if result:
        data = json.loads(result.read_text(encoding='utf-8'))
        if not data.get('diagnosticSessionId') or data['diagnosticSessionId'] != folder.name:
            raise ValueError('仅可使用同一次测试的校准值，保留原始诊断目录名')
        cover = data.get('coverCode') or {}
        if cover.get('calibrated'):
            zero = [float(cover[k]) for k in ('leftZero', 'rightZero', 'noise')]
            if not np.isfinite(zero).all():
                raise ValueError('遮盖校准值无效')
    rows = [json.loads(x) for x in (folder / 'frames.jsonl').read_text(encoding='utf-8').splitlines() if x]
    frames = [r for r in rows if r.get('phase') == 'FIXATION' and r['event'] == 'frame' and r.get('dualBuffered')]
    if not frames:
        raise ValueError('缺少看近帧')
    if result and frames[0].get('sessionId') != data['diagnosticSessionId']:
        raise ValueError('帧记录不属于这次测试')
    start = frames[0]['stageStartMs']
    ticks = [r for r in rows if r.get('phase') == 'FIXATION' and r['event'] == 'light' and r['lightChip'] >= 0]
    cap = cv2.VideoCapture(str(folder / 'original.mp4'))
    used = set()
    samples = []
    try:
        while True:
            ok, img = cap.read()
            if not ok:
                break
            ms = cap.get(cv2.CAP_PROP_POS_MSEC) + origin
            if ms >= start + 8200:
                break
            r = min(frames, key=lambda row: abs(row['captureTimeMs'] - ms))
            if abs(r['captureTimeMs'] - ms) > 10 or r['opticalTimeMs'] in used:
                continue
            if img.shape[:2] != (3840, 2160):
                raise ValueError('仅支持 2160×3840 原始竖屏录像')
            sample = struct.pack('>qfd', r['opticalTimeMs'], r['distanceCm'], r['effectiveExposureSec'])
            for side in ('left', 'right'):
                eye = r[side]
                if not eye or not eye['iris'] or not eye['irisDiameter']:
                    break
                x, y = eye['iris'][0]
                u, w = int(x / 2 + .5) - 96, int(y / 2 + .5) - 64
                region = img[2*w:2*w+256, 2*u:2*u+384]
                if region.shape[:2] != (256, 384):
                    break
                gray = np.floor(region @ np.array([.0722, .7152, .2126]) + .5).astype(np.uint16)
                patch = ((gray.reshape(128, 2, 192, 2).sum((1, 3)) + 2) // 4).astype(np.uint8)
                lid = np.array(eye['lid'])
                def dist(i, j):
                    return np.linalg.norm(lid[i] - lid[j])
                opened = len(lid) >= 6 and dist(0, 3) > 0 and (dist(1, 5)+dist(2, 4)) >= .28*dist(0, 3)
                sample += struct.pack('>fffii?', x, y, eye['irisDiameter'], u, w, bool(opened)) + patch.tobytes()
            else:
                used.add(r['opticalTimeMs'])
                samples.append(sample)
    finally:
        cap.release()
    if not ticks or len(samples) < 24:
        raise ValueError('可对齐的帧不足')
    with out.open('xb') as f:
        f.write(struct.pack('>qdi', start, frames[0]['focalLengthPx'], len(ticks)))
        for t in ticks:
            f.write(struct.pack('>qii', t['lightRenderTimeMs'], t['lightChip'], t['lightSlot']))
        f.write(struct.pack('>i', len(samples)))
        f.writelines(samples)
    if zero is not None:
        with out.with_suffix('.zero').open('x', encoding='ascii') as f:
            f.write(' '.join(map(str, zero)))
    print(out.name, len(samples), '帧', len(ticks), '次灯光显示')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('folder', type=Path)
    parser.add_argument('output', type=Path, help='新文件，后缀 .near')
    parser.add_argument('--result', type=Path, help='同次结果 JSON，仅取遮盖校准值')
    args = parser.parse_args()
    prepare(args.folder, args.output, args.result)
