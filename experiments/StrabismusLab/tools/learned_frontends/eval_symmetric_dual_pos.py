"""对称高频双位置分时照明 + 虹膜对齐多帧叠加（Multi-Frame Coherent Stacking）时空联合消歧评测脚本。

支持模式：
- SYMMETRIC_VERTICAL（对称上下，Δy=+40 mm，逐 ON 码元高频交替，单侧停留 ≤125 ms）；
- SYMMETRIC_HORIZONTAL（对称左右，Δx≈-39 mm，逐 ON 码元高频交替，单侧停留 ≤125 ms）；
- 向后兼容 LEGACY_SPLIT_4S（EXP-016 4s/4s 单边垂直切换归档）。

核心管线（零重训复用 EXP-013 weights-v32-clean16-synth35 3A + 锁定 3B）：
1. 精确三态曝光时间线分类（L1_STABLE / L2_STABLE / OFF_STABLE / TRANSITION），
   前半程（0-4s）在 [0, min(60ms, 0.48*chipMs)] 内自适应拟合硬件延迟 lagMs，杜绝泄漏；
2. 逐帧 3B 虹膜椭圆拟合 + 追视眼动审计（对比 L1 与 L2 期间的相对眼角虹膜位移，验证零追视）；
3. 虹膜中心亚像素对齐的多帧相干叠加（约 40 帧 L1、40 帧 L2、85 帧 OFF），同时构建：
   - 160×96 眼区多帧叠加（零重训直接输入 3A 网络：Stacked-3A，及物理带通 MeanDoG）；
   - 240×180 宽视野多帧叠加（清晰观测镜片同码鬼影的大幅跳移）；
4. 时空联合双重因果验证：
   - 时间维：64 码元 m-序列前半程拟合 + 后半程留出 63 错位码零分布检验（及 L1/L2 各自 16 码元相关）；
   - 空间维：凸面镜解析预测位移 Δg_pred(ΔX, ΔY, Z, fx, fy) 与实测位移 Δg_obs 对比，
     用空间曲率位移门控（resid <= 1.5 px @ 1080p）区分真角膜映光与同码眼镜片鬼影；
5. 双光源跨位置 3D 光学反演（分别用 L1 物理坐标与 L2 物理坐标调用 CornealOptics3D），验证一致性并输出融合棱镜度；
6. 自动生成 4 列科研诊断可视化看板 PNG 与结构化 JSON/Markdown 汇总报告。
"""
from __future__ import annotations

import argparse
import json
import math
import sys
from pathlib import Path

import cv2
import numpy as np
import torch
from PIL import Image, ImageDraw, ImageFont

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools" / "learned_frontends"))
sys.path.insert(0, str(ROOT / "build" / "exp015"))

from models import HEIGHT, WIDTH, decode_glints, fit_visible_iris, glint_input, iris_input  # noqa: E402
from replay import (  # noqa: E402
    EYES,
    load_archive,
    load_model,
    pearson_r,
    shifted_code_levels,
    source_xy,
    video_crops,
)
from run_control_b_temporal_ablation import solve_binocular_intrinsics  # noqa: E402

DEFAULT_DATASET_ROOT = Path(r"E:\MyProjects\AierEye\StrabismusDataset")
DEFAULT_WEIGHTS_DIR = ROOT / "build" / "exp013" / "weights-v32-clean16-synth35"
DEFAULT_OUT_DIR = ROOT / "build" / "exp017_sym_dual_pos"

CORNEA_R_MM = 7.8
WIDE_W, WIDE_H = 240, 180
DEFAULT_PER_ON_SLOT_MAP = [
    1, 2, 1, 2, 1, 2, 0, 0, 0, 0, 0, 1, 0, 0, 0, 0,
    2, 1, 0, 0, 0, 2, 0, 1, 0, 0, 2, 1, 2, 1, 0, 2,
    0, 0, 0, 1, 2, 1, 0, 0, 2, 0, 0, 1, 0, 2, 1, 0,
    2, 1, 2, 0, 1, 2, 0, 0, 1, 2, 0, 1, 0, 2, 0, 0,
]


def dog_response(img_f32: np.ndarray) -> np.ndarray:
    return cv2.GaussianBlur(img_f32, (0, 0), 0.9) - cv2.GaussianBlur(img_f32, (0, 0), 3.4)


def parse_dual_position_geometry(meta: dict) -> dict:
    dp = meta.get("dualPositionPilot") or {}
    intr = meta.get("cameraIntrinsics") or {}
    base_x = float(intr.get("lightOffsetXMm", 0.0))
    base_y = float(intr.get("lightOffsetYMm", 27.0))

    mode = dp.get("mode")
    alt = dp.get("alternationScheme")
    axis = dp.get("axis", "VERTICAL")
    if mode is None:
        mode = "LEGACY_SPLIT_4S"
    if alt is None:
        alt = "SPLIT_HALF" if mode == "LEGACY_SPLIT_4S" else "PER_ON_CHIP"

    pos1_x = float(dp["pos1OffsetXMm"]) if dp.get("pos1OffsetXMm") is not None else base_x
    pos1_y = float(dp["pos1OffsetYMm"]) if dp.get("pos1OffsetYMm") is not None else float(dp.get("upperOffsetYMm", base_y))
    pos2_x = float(dp["pos2OffsetXMm"]) if dp.get("pos2OffsetXMm") is not None else base_x
    pos2_y = float(dp["pos2OffsetYMm"]) if dp.get("pos2OffsetYMm") is not None else float(dp.get("lowerOffsetYMm", pos1_y + float(dp.get("deltaYMm", 40.0))))
    delta_x = float(dp["deltaXMm"]) if dp.get("deltaXMm") is not None else (pos2_x - pos1_x)
    delta_y = float(dp.get("deltaYMm", pos2_y - pos1_y))
    fix_x = float(dp["fixationOffsetXMm"]) if dp.get("fixationOffsetXMm") is not None else 0.5 * (pos1_x + pos2_x)
    fix_y = float(dp["fixationOffsetYMm"]) if dp.get("fixationOffsetYMm") is not None else 0.5 * (pos1_y + pos2_y)
    slot_map = dp.get("chipSlotMap") if isinstance(dp.get("chipSlotMap"), list) and len(dp.get("chipSlotMap")) == 64 else DEFAULT_PER_ON_SLOT_MAP

    return {
        "mode": mode,
        "axis": axis,
        "alternationScheme": alt,
        "pos1X": pos1_x,
        "pos1Y": pos1_y,
        "pos2X": pos2_x,
        "pos2Y": pos2_y,
        "deltaX": delta_x,
        "deltaY": delta_y,
        "fixX": fix_x,
        "fixY": fix_y,
        "slotMap": [int(v) for v in slot_map],
        "switchHostTimeMs": dp.get("switchHostTimeMs"),
    }


def classify_frame_slots(
    events: list[dict],
    mapping: list[dict],
    geom: dict,
    chip_ms: float,
    lag_ms: float,
    margin_ms: float = 12.0,
) -> tuple[np.ndarray, np.ndarray, np.ndarray]:
    """根据 display_events + 曝光窗口，将每一帧精确分为：
    slot: 0=OFF, 1=L1, 2=L2, -1=TRANSITION/UNKNOWN
    同时返回总亮灭连续信号 level_total ∈ [0,1] 与分槽位连续信号 level_l1, level_l2。
    """
    n = len(mapping)
    slots = np.full(n, -1, dtype=np.int32)
    level_l1 = np.zeros(n, dtype=np.float64)
    level_l2 = np.zeros(n, dtype=np.float64)

    if not events:
        return slots, level_l1, level_l2

    ev_t = np.array([float(e["hostTimeSec"]) * 1000.0 for e in events], dtype=np.float64)
    ev_chip = np.array([int(e["chip"]) for e in events], dtype=np.int32)
    ev_int = np.array([float(e["intensity"]) for e in events], dtype=np.float64)
    t0_ms = float(ev_t[0]) - float(events[0].get("elapsedSec", 0.0)) * 1000.0
    slot_map = geom["slotMap"]
    is_split = geom["alternationScheme"] == "SPLIT_HALF"
    switch_ms = float(geom["switchHostTimeMs"]) if geom.get("switchHostTimeMs") is not None else (t0_ms + 4000.0)

    def slot_at_display_time(td_ms: float) -> int:
        if td_ms < t0_ms - 5.0:
            return -1
        idx = int(np.searchsorted(ev_t, td_ms, side="right")) - 1
        if idx < 0:
            idx = 0
        if ev_int[idx] <= 0.5:
            return 0
        if is_split:
            return 1 if td_ms < switch_ms else 2
        c = int(ev_chip[idx]) % 64
        s = slot_map[c]
        if s == 0:
            # 码元边界舍入兜底：与 iOS resolveDatasetLightSlot 保持一致
            if c > 0 and slot_map[(c - 1) % 64] != 0:
                return slot_map[(c - 1) % 64]
            if slot_map[(c + 1) % 64] != 0:
                return slot_map[(c + 1) % 64]
            return 1
        return s

    for i, row in enumerate(mapping):
        # 与 replay.py 100% 严格对齐：sourceTimestampMs 为硬件曝光中心，曝光窗为 [center - exp/2, center + exp/2]
        t_src = row.get("sourceTimestampMs")
        t_cam_center = float(t_src) if t_src is not None else float(row["hostTimeMs"])
        exp_ms = float(row["exposureSec"]) * 1000.0 if row.get("exposureSec") is not None else 16.0
        exp_ms = float(np.clip(exp_ms, 4.0, 33.0))
        t_disp_center = t_cam_center - lag_ms
        t_disp_start = t_disp_center - 0.5 * exp_ms
        t_disp_end = t_disp_center + 0.5 * exp_ms
        sample_ts = np.linspace(t_disp_start - margin_ms, t_disp_end + margin_ms, 11)
        sample_s = [slot_at_display_time(float(ts)) for ts in sample_ts]
        inner_ts = np.linspace(t_disp_start, t_disp_end, 7)
        inner_s = [slot_at_display_time(float(ts)) for ts in inner_ts]
        level_l1[i] = float(np.mean([1.0 if v == 1 else 0.0 for v in inner_s]))
        level_l2[i] = float(np.mean([1.0 if v == 2 else 0.0 for v in inner_s]))
        if all(v == sample_s[0] and v in (0, 1, 2) for v in sample_s):
            slots[i] = sample_s[0]
        else:
            slots[i] = -1

    return slots, level_l1, level_l2


def extract_iris_aligned_stacks(mp4_path: Path, mapping: list[dict], iris_v_by_eye: dict[str, np.ndarray]):
    """以逐帧 3B 虹膜中心为原点做亚像素仿射对齐，同时提取：
    - 160×96 眼区栈（与 3A 模型输入尺寸 1:1 对应，虹膜中心精确位于 (80, 48)）
    - 240×180 宽视野镜片栈（虹膜中心精确位于 (120, 90)）
    """
    cap = cv2.VideoCapture(str(mp4_path))
    eye_stacks = {e: [] for e in EYES}
    wide_stacks = {e: [] for e in EYES}
    try:
        for i in range(len(mapping)):
            ok, img = cap.read()
            if not ok:
                break
            gray = cv2.cvtColor(img, cv2.COLOR_BGR2GRAY)
            h, w = gray.shape
            for e in EYES:
                cx, cy = iris_v_by_eye[e][i]
                if not (np.isfinite(cx) and np.isfinite(cy)):
                    cx, cy = w * 0.5, h * 0.5
                M_eye = np.float32([[1.0, 0.0, WIDTH * 0.5 - cx], [0.0, 1.0, HEIGHT * 0.5 - cy]])
                M_wide = np.float32([[1.0, 0.0, WIDE_W * 0.5 - cx], [0.0, 1.0, WIDE_H * 0.5 - cy]])
                eye_stacks[e].append(cv2.warpAffine(gray, M_eye, (WIDTH, HEIGHT), flags=cv2.INTER_LINEAR, borderMode=cv2.BORDER_REFLECT_101))
                wide_stacks[e].append(cv2.warpAffine(gray, M_wide, (WIDE_W, WIDE_H), flags=cv2.INTER_LINEAR, borderMode=cv2.BORDER_REFLECT_101))
    finally:
        cap.release()
    return (
        {e: np.stack(eye_stacks[e]) for e in EYES},
        {e: np.stack(wide_stacks[e]) for e in EYES},
    )


def estimate_pursuit_from_orbit(
    m_l1_wide: np.ndarray,
    m_l2_wide: np.ndarray,
    iris_r_px: float,
) -> tuple[float, float, float]:
    """在虹膜中心对齐的宽视野叠加图上，利用眼眶/眼周皮肤与镜框纹理的亚像素相位相关，
    直接量测 L1 -> L2 期间眼球相对头骨/眼眶的共轭追视量 Δe_pursuit (px @ 1080p)。

    物理原理：
    - 宽视野栈已按 3B 虹膜中心对齐；
    - 若眼球在 L2 时向下追视 +dy，则眼眶/眉毛/鼻梁在虹膜对齐图中会同步向上反向偏移 -dy；
    - 屏蔽中央虹膜区（r < 1.25R）后，对高通纹理做 cv2.phaseCorrelate 即可零噪声读取 Δs_orbit，
      从而得到 Δe_pursuit = -Δs_orbit（正方向与图像坐标一致）。
    """
    h, w = m_l1_wide.shape
    # 高通去直流与光照缓变，只保留眼睑折痕/眉毛/镜框等刚性头骨结构边缘
    hp1 = m_l1_wide.astype(np.float32) - cv2.GaussianBlur(m_l1_wide.astype(np.float32), (0, 0), 6.0)
    hp2 = m_l2_wide.astype(np.float32) - cv2.GaussianBlur(m_l2_wide.astype(np.float32), (0, 0), 6.0)
    # 屏蔽中央虹膜区与四周边界（配 Hann 窗防频谱泄漏）
    yy, xx = np.ogrid[:h, :w]
    cx0, cy0 = w * 0.5, h * 0.5
    iris_mask = ((xx - cx0) ** 2 + (yy - cy0) ** 2) <= ((1.30 * iris_r_px) ** 2)
    win = cv2.createHanningWindow((w, h), cv2.CV_32F)
    w_mask = np.where(iris_mask, 0.0, win).astype(np.float32)
    (dx_orb, dy_orb), resp = cv2.phaseCorrelate(hp1 * w_mask, hp2 * w_mask)
    # 安全限幅：正常微追视在 ±4 px 以内，超界视为无效相关
    if not (np.isfinite(dx_orb) and np.isfinite(dy_orb)) or resp < 0.08 or math.hypot(dx_orb, dy_orb) > 4.5:
        return 0.0, 0.0, float(resp) if np.isfinite(resp) else 0.0
    # phaseCorrelate(src1, src2) 返回 src2 相对 src1 的平移 Δs_orbit；眼球追视 Δe_pursuit = -Δs_orbit
    return float(-dx_orb), float(-dy_orb), float(resp)


def filter_saccade_outlier_frames(
    frame_indices: list[int],
    iris_xy_all: np.ndarray,
    min_keep_ratio: float = 0.75,
) -> tuple[list[int], int]:
    """多帧叠加前自动剔除明显眼跳/瞬态偏离帧（基于逐帧虹膜中心速度与组内 MAD 偏离）。"""
    if len(frame_indices) < 8:
        return frame_indices, 0
    pts = iris_xy_all[frame_indices]
    med = np.median(pts, axis=0)
    dists = np.hypot(pts[:, 0] - med[0], pts[:, 1] - med[1])
    # 同时计算相对相邻帧的瞬时步长（捕捉快速眼跳）
    n_all = len(iris_xy_all)
    vel = np.array([
        math.hypot(
            iris_xy_all[i, 0] - iris_xy_all[max(0, i - 1), 0],
            iris_xy_all[i, 1] - iris_xy_all[max(0, i - 1), 1],
        ) if i > 0 else 0.0
        for i in frame_indices
    ], dtype=np.float64)
    score = dists + 1.5 * vel
    med_s = float(np.median(score))
    mad_s = float(np.median(np.abs(score - med_s))) * 1.4826 + 1e-6
    thresh = med_s + 2.8 * mad_s
    kept = [idx for idx, sc in zip(frame_indices, score) if sc <= thresh]
    min_keep = max(6, int(math.ceil(len(frame_indices) * min_keep_ratio)))
    if len(kept) < min_keep:
        order = np.argsort(score)[:min_keep]
        kept = sorted(frame_indices[int(k)] for k in order)
    return kept, len(frame_indices) - len(kept)


def refine_iris_center_horizontal_limb(
    off_mean_eye: np.ndarray,
    init_radius_px: float,
) -> tuple[float, float, float, float]:
    """在极低噪声的 OFF 多帧叠加眼区均值图上，利用左右水平虹膜缘（±26° 扇区，避开上下眼睑遮挡）
    的径向亮度梯度，精修虹膜中心与半径（与 KMP v1.0-ptmf-limb 同源，抵抗镜片单侧白雾与眼睑压迫）。

    返回: (cx, cy, radius_px, confidence_score)
    """
    h, w = off_mean_eye.shape
    cx0, cy0 = w * 0.5, h * 0.5
    blur = cv2.GaussianBlur(off_mean_eye.astype(np.float32), (0, 0), 1.0)
    gx = cv2.Sobel(blur, cv2.CV_32F, 1, 0, ksize=3) / 8.0
    gy = cv2.Sobel(blur, cv2.CV_32F, 0, 1, ksize=3) / 8.0

    angles = np.concatenate([
        np.deg2rad(np.linspace(-26.0, 26.0, 15)),
        np.deg2rad(np.linspace(154.0, 206.0, 15)),
    ])
    cos_a = np.cos(angles)
    sin_a = np.sin(angles)

    best_score = -1e9
    best_cfg = (cx0, cy0, init_radius_px)
    r_lo = max(10.0, init_radius_px * 0.80)
    r_hi = min(min(w, h) * 0.45, init_radius_px * 1.12)
    radii = np.linspace(r_lo, r_hi, 11)
    dxs = np.linspace(-7.0, 7.0, 15)
    dys = np.linspace(-5.0, 5.0, 11)

    for r in radii:
        for dy in dys:
            cy = cy0 + dy
            ys = np.rint(cy + r * sin_a).astype(np.int32)
            if ys.min() < 1 or ys.max() >= h - 1:
                continue
            for dx in dxs:
                cx = cx0 + dx
                xs = np.rint(cx + r * cos_a).astype(np.int32)
                if xs.min() < 1 or xs.max() >= w - 1:
                    continue
                # 虹膜(暗) -> 巩膜(亮) 的外向径向梯度应为正
                rad_g = gx[ys, xs] * cos_a + gy[ys, xs] * sin_a
                left_s = float(np.median(rad_g[15:]))
                right_s = float(np.median(rad_g[:15]))
                if left_s <= 0.5 or right_s <= 0.5:
                    continue
                # 几何平均要求左右双侧虹膜缘同时清晰，防止单侧白雾拉偏；轻微先验正则防漂远
                sym_score = math.sqrt(left_s * right_s) - 0.12 * math.hypot(dx, dy)
                if sym_score > best_score:
                    best_score = sym_score
                    best_cfg = (cx, cy, float(r))
    return best_cfg[0], best_cfg[1], best_cfg[2], float(max(0.0, best_score))


def curvature_matched_locate(
    dog1: np.ndarray,
    dog2: np.ndarray,
    dog12: np.ndarray,
    cx0: float,
    cy0: float,
    radius: float,
    pred_vec: tuple[float, float],
) -> dict:
    """尺度不变方向性凸面镜相干匹配定位（Scale-Invariant Directional Cross-Ratio Surplus）。

    解析性质（设 d1 = max(0, DoG(L1-OFF)), d2 = max(0, DoG(L2-OFF))）：
    S_dir(p) = max(0, sqrt(d1(p) * d2(p + Δg)) - sqrt(d1(p + Δg) * d2(p)))
    1. 静态环境/窗斑 -> d1 = d2 = 0 => S_dir = 0；
    2. 任意强度比 α 的原地同码镜片漫射雾/静止眼睑边（d1 = α·d2） ->
       sqrt(α·d2(p)·d2(p+Δg)) - sqrt(α·d2(p+Δg)·d2(p)) ≡ 0（解析恒等消去！）；
    3. 同码眼镜片大跳移鬼影（8-35 px >> |Δg|） -> d2(p+Δg) = 0 => S_dir = 0；
    4. 真凸面镜角膜映光（即使 L1/L2 亮度不等且仅相距 1.8 px 存在 PSF 重叠 γ<1） ->
       S_dir(p) = (1 - γ)·sqrt(A·B) > 0，完全克服线性差分 L1-L2 在亮度不均时的误杀；
    5. 粗配对锁定 (px, py) 后，在紧邻域 ±1.6 px 内分别对纯 dog1 / 纯 dog2 做无偏亚像素精修，
       避免混合 dog12 引入偶极子峰斥力偏移。
    """
    h, w = dog1.shape
    du, dv = float(pred_vec[0]), float(pred_vec[1])
    M_back = np.float32([[1.0, 0.0, -du], [0.0, 1.0, -dv]])
    # DoG 本身已含 σ=0.9 高斯带通，不再做重模糊以免 1.8px 邻近两峰人为增大 swap 重叠
    dog1_s = np.maximum(0.0, dog1.astype(np.float32))
    dog2_s = np.maximum(0.0, dog2.astype(np.float32))
    dog1_at_p2 = cv2.warpAffine(dog1_s, M_back, (w, h), flags=cv2.INTER_LINEAR, borderMode=cv2.BORDER_CONSTANT, borderValue=0.0)
    dog2_at_p2 = cv2.warpAffine(dog2_s, M_back, (w, h), flags=cv2.INTER_LINEAR, borderMode=cv2.BORDER_CONSTANT, borderValue=0.0)

    # 尺度不变方向性盈余：S_dir = sqrt(P_true * max(0, P_true - P_swap))
    # 性质：任意强度比 α 的原地静态边/同码漫射雾严格满足 P_true ≡ P_swap => S_dir ≡ 0，
    # 同时保留 P_true 能量权重，防止弱单侧噪声因无重叠反超真角膜映光。
    pair_true = np.sqrt(dog1_s * dog2_at_p2)
    pair_swap = np.sqrt(dog1_at_p2 * dog2_s)
    score_map = np.sqrt(pair_true * np.maximum(0.0, pair_true - pair_swap))

    yy, xx = np.ogrid[:h, :w]
    mask = ((xx - cx0) ** 2 + (yy - cy0) ** 2) <= (radius ** 2)
    masked_score = np.where(mask, score_map, -1.0)
    idx = int(np.argmax(masked_score))
    py, px = divmod(idx, w)
    joint_score = float(score_map[py, px])
    swap_score = float(pair_swap[py, px])

    # 在纯 dog1 / 纯 dog2 上紧邻域（±1.6 px）无偏亚像素精修，彻底消除偶极子峰斥力且防跳向相邻眼睑边
    x1, y1, _ = refine_dog_peak(dog1.astype(np.float32), float(px), float(py), radius=1.6)
    x2, y2, _ = refine_dog_peak(dog2.astype(np.float32), float(px) + du, float(py) + dv, radius=1.6)
    p1 = float(dog1[int(np.clip(round(y1), 0, h - 1)), int(np.clip(round(x1), 0, w - 1))])
    p2 = float(dog2[int(np.clip(round(y2), 0, h - 1)), int(np.clip(round(x2), 0, w - 1))])
    dip_p1 = float(dog12[int(np.clip(round(y1), 0, h - 1)), int(np.clip(round(x1), 0, w - 1))])
    dip_p2 = float(-dog12[int(np.clip(round(y2), 0, h - 1)), int(np.clip(round(x2), 0, w - 1))])
    zero_score = float(np.sqrt(max(0.0, float(dog1[py, px])) * max(0.0, float(dog2[py, px]))))
    shift = (x2 - x1, y2 - y1)
    resid = math.hypot(shift[0] - du, shift[1] - dv)
    return {
        "xy1": (x1, y1),
        "xy2": (x2, y2),
        "peakGrayL1": round(p1, 2),
        "peakGrayL2": round(p2, 2),
        "dipolePeakL1": round(dip_p1, 2),
        "dipolePeakL2": round(dip_p2, 2),
        "jointScore": round(joint_score, 2),
        "swapScore": round(swap_score, 2),
        "zeroShiftScore": round(zero_score, 2),
        "relL1Px": [round(x1 - cx0, 3), round(y1 - cy0, 3)],
        "relL2Px": [round(x2 - cx0, 3), round(y2 - cy0, 3)],
        "shiftPx": [round(shift[0], 3), round(shift[1], 3)],
        "residPx": round(resid, 3),
    }


def refine_dog_peak(dog_img: np.ndarray, cx0: float, cy0: float, radius: float) -> tuple[float, float, float]:
    h, w = dog_img.shape
    yy, xx = np.ogrid[:h, :w]
    mask = ((xx - cx0) ** 2 + (yy - cy0) ** 2) <= (radius ** 2)
    work = np.where(mask, dog_img, -1e9)
    idx = int(np.argmax(work))
    py, px = divmod(idx, w)
    val = float(dog_img[py, px])
    if 1 <= px < w - 1 and 1 <= py < h - 1:
        dx_d = dog_img[py, px - 1] - 2.0 * dog_img[py, px] + dog_img[py, px + 1]
        dy_d = dog_img[py - 1, px] - 2.0 * dog_img[py, px] + dog_img[py + 1, px]
        dx = 0.5 * (dog_img[py, px - 1] - dog_img[py, px + 1]) / dx_d if abs(dx_d) > 1e-6 else 0.0
        dy = 0.5 * (dog_img[py - 1, px] - dog_img[py + 1, px]) / dy_d if abs(dy_d) > 1e-6 else 0.0
        return float(px + np.clip(dx, -0.5, 0.5)), float(py + np.clip(dy, -0.5, 0.5)), val
    return float(px), float(py), val


def detect_all_diff_peaks(
    diff_img: np.ndarray,
    iris_center: tuple[float, float],
    max_peaks: int = 6,
    min_dist: float = 10.0,
    min_val: float = 1.5,
) -> list[dict]:
    """在宽视野多帧叠加差分图中提取所有显著亮斑候选（涵盖真角膜映光 + 同码眼镜片鬼影）。"""
    smooth = cv2.GaussianBlur(diff_img.astype(np.float32), (0, 0), 1.4)
    h, w = diff_img.shape
    yy, xx = np.ogrid[:h, :w]
    work = smooth.copy()
    work[:14, :] = -1e9
    work[-14:, :] = -1e9
    work[:, :16] = -1e9
    work[:, -16:] = -1e9

    peaks = []
    for _ in range(max_peaks):
        idx = int(np.argmax(work))
        py, px = divmod(idx, w)
        val = float(work[py, px])
        if val < min_val:
            break
        y0, y1 = max(0, py - 4), min(h, py + 5)
        x0, x1 = max(0, px - 4), min(w, px + 5)
        sub = np.maximum(0.0, smooth[y0:y1, x0:x1] - 0.35 * val)
        s = float(sub.sum())
        if s > 1e-6:
            gy, gx = np.mgrid[y0:y1, x0:x1]
            cx, cy = float((sub * gx).sum() / s), float((sub * gy).sum() / s)
        else:
            cx, cy = float(px), float(py)
        dist_iris = math.hypot(cx - iris_center[0], cy - iris_center[1])
        peaks.append({
            "xy": [round(cx, 2), round(cy, 2)],
            "relIrisPx": [round(cx - iris_center[0], 2), round(cy - iris_center[1], 2)],
            "distIrisPx": round(dist_iris, 2),
            "deltaGray": round(val, 2),
        })
        work[((xx - px) ** 2 + (yy - py) ** 2) <= (min_dist ** 2)] = -1e9
    return peaks


def match_secondary_ghost_shift(
    diff1: np.ndarray,
    diff2: np.ndarray,
    cornea1_xy: tuple[float, float],
    cornea2_xy: tuple[float, float],
    pred_vec: tuple[float, float],
) -> tuple[list[dict], list[dict], dict | None]:
    """在宽视野均值差分图中找排除真角膜邻域（r > 16px）后的最强同码镜片鬼影及其跳移向量。"""
    def find_ghosts(diff_img, cornea_xy):
        smooth = cv2.GaussianBlur(diff_img.astype(np.float32), (0, 0), 2.3)
        h, w = diff_img.shape
        yy, xx = np.ogrid[:h, :w]
        mask = ((xx - cornea_xy[0]) ** 2 + (yy - cornea_xy[1]) ** 2) > (16.0 ** 2)
        mask[:18, :] = False
        mask[-16:, :] = False
        mask[:, :20] = False
        mask[:, -20:] = False
        work = np.where(mask, smooth, -1e9)
        out = []
        for _ in range(3):
            idx = int(np.argmax(work))
            py, px = divmod(idx, w)
            val = float(work[py, px])
            if val < 1.5:
                break
            y0, y1 = max(0, py - 5), min(h, py + 6)
            x0, x1 = max(0, px - 5), min(w, px + 6)
            sub = np.maximum(0.0, smooth[y0:y1, x0:x1] - 0.35 * val)
            s = float(sub.sum())
            if s > 1e-6:
                gy, gx = np.mgrid[y0:y1, x0:x1]
                cx, cy = float((sub * gx).sum() / s), float((sub * gy).sum() / s)
            else:
                cx, cy = float(px), float(py)
            out.append({"xy": [round(cx, 2), round(cy, 2)], "deltaGray": round(val, 2)})
            work[((xx - px) ** 2 + (yy - py) ** 2) <= (18.0 ** 2)] = -1e9
        return out

    g1 = find_ghosts(diff1, cornea1_xy)
    g2 = find_ghosts(diff2, cornea2_xy)
    shift = None
    if g1 and g2:
        # 优先匹配位移方向与光源基线方向一致（点积 > 0）的最强鬼影对
        best_pair = None
        pred_norm = math.hypot(pred_vec[0], pred_vec[1])
        for a in g1:
            for b in g2:
                dx = b["xy"][0] - a["xy"][0]
                dy = b["xy"][1] - a["xy"][1]
                dist = math.hypot(dx, dy)
                if dist < 4.0:
                    continue
                align = (dx * pred_vec[0] + dy * pred_vec[1]) / (dist * max(1e-6, pred_norm))
                score = (a["deltaGray"] + b["deltaGray"]) * (1.0 + 0.5 * align)
                if best_pair is None or score > best_pair[0]:
                    best_pair = (score, a, b, dx, dy, dist)
        if best_pair is not None:
            _, a, b, dx, dy, dist = best_pair
            shift = {
                "g1Xy": a["xy"],
                "g2Xy": b["xy"],
                "vecPx": [round(dx, 2), round(dy, 2)],
                "normPx": round(dist, 2),
                "residVsCorneaPredPx": round(math.hypot(dx - pred_vec[0], dy - pred_vec[1]), 2),
            }
    return g1, g2, shift


def fit_best_lag_first_half(
    eye_stack: np.ndarray,
    events: list[dict],
    mapping: list[dict],
    chip_ms: float,
    iris_r_px: float,
) -> tuple[float, float]:
    """严格仅使用前半程（0..n/2）在半码元上界内拟合硬件系统延迟 lagMs（零留出泄漏）。"""
    n = len(mapping)
    half = n // 2
    max_lag = min(60.0, 0.48 * chip_ms)
    # 中心 ±0.80R 内取 DoG 响应均值波形作为粗信号拟合延迟
    dogs = np.stack([dog_response(eye_stack[i].astype(np.float32)) for i in range(half)])
    best_lag, best_score = 24.0, -1e9
    cx0, cy0 = WIDTH * 0.5, HEIGHT * 0.5
    yy, xx = np.ogrid[:HEIGHT, :WIDTH]
    roi_mask = ((xx - cx0) ** 2 + (yy - cy0) ** 2) <= ((0.75 * iris_r_px) ** 2)
    for lag in np.arange(0.0, max_lag + 0.1, 4.0):
        code = shifted_code_levels(events, mapping[:half], float(lag), chip_ms, shift=0)
        on_m = code >= 0.85
        off_m = code <= 0.15
        if on_m.sum() < 6 or off_m.sum() < 6:
            continue
        diff_dog = dogs[on_m].mean(axis=0) - dogs[off_m].mean(axis=0)
        peak = float(np.max(np.where(roi_mask, diff_dog, -1e9)))
        if peak > best_score:
            best_score = peak
            best_lag = float(lag)
    return best_lag, best_score


def code63_verify_dual_anchor(
    eye_stack: np.ndarray,
    xy1: tuple[float, float],
    xy2: tuple[float, float],
    events: list[dict],
    mapping: list[dict],
    chip_ms: float,
    train_off_indices: list[int] | None = None,
) -> dict:
    """严格无泄漏双位置时间因果验证（含前半程 OFF 静态底图减除抗雾晕/眼睑亮边）：
    1. 仅使用前半程（0..n/2）OFF 帧均值构造静态参考底图 I_off_train（零留出泄漏）；
    2. 对每帧计算去静态底图后的带通响应 DoG(I_t - I_off_train)，并提取对 63 错码无偏的盲双点均值波形；
    3. 仅用前半程（0..n/2）在半码元上界 [0, min(60 ms, 0.48*chipMs)] 内最大化 trainR 拟合 lagMs；
    4. 冻结 lagMs 在后半程（n/2..n）计算留出 heldOutR 与全部 63 个错位码零分布。
    """
    n = len(mapping)
    half = n // 2
    x1, y1 = int(np.clip(round(xy1[0]), 2, WIDTH - 3)), int(np.clip(round(xy1[1]), 2, HEIGHT - 3))
    x2, y2 = int(np.clip(round(xy2[0]), 2, WIDTH - 3)), int(np.clip(round(xy2[1]), 2, HEIGHT - 3))

    # 严格仅使用前半程 OFF 帧构造静态去底模板（彻底剥离紧邻瞳孔的镜片白雾带与上眼睑静亮边）
    if train_off_indices:
        tr_off = [i for i in train_off_indices if i < half]
    else:
        tr_off = []
    bg_train = eye_stack[tr_off].astype(np.float32).mean(axis=0) if len(tr_off) >= 4 else eye_stack[:half].astype(np.float32).mean(axis=0)

    sig = np.empty(n, dtype=np.float64)
    for i in range(n):
        d = dog_response(eye_stack[i].astype(np.float32) - bg_train)
        v1 = float(d[y1 - 1:y1 + 2, x1 - 1:x1 + 2].mean())
        v2 = float(d[y2 - 1:y2 + 2, x2 - 1:x2 + 2].mean())
        sig[i] = max(v1, v2)

    def winsor(arr: np.ndarray) -> np.ndarray:
        med = np.median(arr)
        mad = np.median(np.abs(arr - med)) + 1e-6
        return np.clip(arr, med - 3.5 * 1.4826 * mad, med + 3.5 * 1.4826 * mad)

    s_tr = winsor(sig[:half])
    s_ho = winsor(sig[half:])

    max_lag = min(60.0, 0.48 * chip_ms)
    best_lag, best_tr = 20.0, -2.0
    for lag in np.arange(0.0, max_lag + 0.1, 4.0):
        c_tr = shifted_code_levels(events, mapping[:half], float(lag), chip_ms, shift=0)
        r = float(pearson_r(s_tr, c_tr))
        if np.isfinite(r) and r > best_tr:
            best_tr = r
            best_lag = float(lag)

    train_r = best_tr if best_tr > -1.5 else float("nan")
    c_ho = shifted_code_levels(events, mapping[half:], best_lag, chip_ms, shift=0)
    held_r = float(pearson_r(s_ho, c_ho))
    wrong_rs = []
    for sh in range(1, 64):
        cw = shifted_code_levels(events, mapping[half:], best_lag, chip_ms, shift=sh)
        rw = float(pearson_r(s_ho, cw))
        if np.isfinite(rw):
            wrong_rs.append(rw)
    max_wrong = max(wrong_rs) if wrong_rs else 0.0
    margin = held_r - max_wrong
    passed = bool(
        np.isfinite(train_r) and np.isfinite(held_r)
        and train_r >= 0.35 and held_r >= 0.30 and margin > 0.15
    )
    return {
        "lagMs": best_lag,
        "trainR": round(train_r, 4) if np.isfinite(train_r) else None,
        "heldOutR": round(held_r, 4) if np.isfinite(held_r) else None,
        "maxWrongR": round(max_wrong, 4),
        "margin": round(margin, 4) if np.isfinite(margin) else None,
        "passed": passed,
    }


def analyze_sample(sample_dir: Path, glint_model, iris_model, device: str, shift_gate_px: float = 1.5) -> tuple[dict, dict]:
    meta = json.loads((sample_dir / "dataset_meta.json").read_text(encoding="utf-8"))
    dp = meta.get("dualPositionPilot")
    assert dp and dp.get("enabled"), f"非双位置样本: {sample_dir.name}"
    geom = parse_dual_position_geometry(meta)
    report, mapping, frames, events = load_archive(sample_dir)
    intr = report["cameraIntrinsics"]
    chip_ms = float(report["config"]["chipDurationMs"])
    n = len(mapping)
    sx = mapping[0]["videoWidth"] / mapping[0]["sourceWidth"]
    sy = mapping[0]["videoHeight"] / mapping[0]["sourceHeight"]

    # 1. 全帧 3B 虹膜椭圆拟合（逐帧平滑跟眼 ROI；优先用 video_frames.jsonl 中位 MediaPipe 眼心兜底，避免戴框镜触发 OpenCV Haar 首帧漏检）
    fb_centers = None
    lx_vs = [r["leftIrisX"] * sx for r in mapping if r.get("leftIrisX") is not None]
    ly_vs = [r["leftIrisY"] * sy for r in mapping if r.get("leftIrisY") is not None]
    rx_vs = [r["rightIrisX"] * sx for r in mapping if r.get("rightIrisX") is not None]
    ry_vs = [r["rightIrisY"] * sy for r in mapping if r.get("rightIrisY") is not None]
    if lx_vs and ly_vs and rx_vs and ry_vs:
        fb_centers = {
            "left": (float(np.median(lx_vs)), float(np.median(ly_vs))),
            "right": (float(np.median(rx_vs)), float(np.median(ry_vs))),
        }
    patches, origins = video_crops(sample_dir / "original.mp4", mapping, frames, fb_centers, tracking_mode="smooth")
    iris_v_interp = {}
    iris_diam_med_video = {}
    iris_valid_mask = {}
    iris_align_source = {}
    iris_fit_rate = {}
    with torch.inference_mode():
        for e in EYES:
            ib = torch.from_numpy(np.stack([iris_input(patches[e][i]) for i in range(n)])).to(device)
            masks = iris_model(ib).argmax(dim=1).cpu().numpy()
            ic_v = np.full((n, 2), np.nan, dtype=np.float64)
            diams = []
            for i in range(n):
                fit = fit_visible_iris(masks[i])
                if fit is not None:
                    ic_v[i, 0] = fit["xy"][0] + origins[e][i][0]
                    ic_v[i, 1] = fit["xy"][1] + origins[e][i][1]
                    diams.append(float(fit["majorDiameterPx"]))
            valid = np.flatnonzero(np.isfinite(ic_v[:, 0]))
            fit_rate = len(valid) / max(1, n)
            iris_fit_rate[e] = round(fit_rate, 3)

            # 同步抽取 MediaPipe 全帧眼心与直径作为强镜片雾晕下的稳健配准兜底
            kx = "leftIrisX" if e == "left" else "rightIrisX"
            ky = "leftIrisY" if e == "left" else "rightIrisY"
            kd = "leftIrisDiameterPx" if e == "left" else "rightIrisDiameterPx"
            mp_v = np.full((n, 2), np.nan, dtype=np.float64)
            mp_diams = []
            for i, row in enumerate(mapping):
                if row.get(kx) is not None and row.get(ky) is not None:
                    mp_v[i, 0] = float(row[kx]) * sx
                    mp_v[i, 1] = float(row[ky]) * sy
                if row.get(kd) is not None and float(row[kd]) > 0:
                    mp_diams.append(float(row[kd]) * sx)
            mp_valid = np.flatnonzero(np.isfinite(mp_v[:, 0]))
            if len(mp_valid) >= 2:
                mp_v[:, 0] = np.interp(np.arange(n), mp_valid, mp_v[mp_valid, 0])
                mp_v[:, 1] = np.interp(np.arange(n), mp_valid, mp_v[mp_valid, 1])
            mp_diam_med = float(np.median(mp_diams)) if mp_diams else 40.0
            d3b_med = float(np.median(diams)) if diams else 0.0

            # 稳健配准门控：当 3B 拟合率 >= 70% 且直径未因强镜片反光带异常截断（>= 0.78 * MP）时使用 3B；
            # 否则改用 240/240 满帧稳健 MediaPipe 眼心做无丢帧叠加配准，随后在清晰 OFF 均值图上做水平虹膜缘圆心精修！
            if fit_rate >= 0.70 and len(valid) >= 2 and d3b_med >= 0.78 * mp_diam_med:
                ic_v[:, 0] = np.interp(np.arange(n), valid, ic_v[valid, 0])
                ic_v[:, 1] = np.interp(np.arange(n), valid, ic_v[valid, 1])
                iris_v_interp[e] = ic_v
                iris_valid_mask[e] = np.isfinite(ic_v[:, 0])
                iris_diam_med_video[e] = d3b_med
                iris_align_source[e] = "3B_FULL"
            elif len(mp_valid) >= 2:
                iris_v_interp[e] = mp_v
                iris_valid_mask[e] = np.ones(n, dtype=bool)
                # MediaPipe 直径常系统偏大 ~10%，先以 0.90*MP 作初值，后由 OFF 水平虹膜缘精修锁定真实直径与圆心
                iris_diam_med_video[e] = 0.90 * mp_diam_med
                iris_align_source[e] = "MP_STACK_LIMB_REFINE"
            else:
                if len(valid) >= 2:
                    ic_v[:, 0] = np.interp(np.arange(n), valid, ic_v[valid, 0])
                    ic_v[:, 1] = np.interp(np.arange(n), valid, ic_v[valid, 1])
                iris_v_interp[e] = ic_v
                iris_valid_mask[e] = np.isfinite(ic_v[:, 0])
                iris_diam_med_video[e] = d3b_med if d3b_med > 0 else 36.0
                iris_align_source[e] = "3B_FALLBACK"

    # 2. 虹膜中心亚像素对齐抽取 160×96 眼区栈 + 240×180 宽视野栈
    eye_stacks, wide_stacks = extract_iris_aligned_stacks(sample_dir / "original.mp4", mapping, iris_v_interp)

    # 3. 双目联合前半程拟合最佳系统延迟 lagMs（严格无泄漏，半码元上界）
    lags = []
    for e in EYES:
        lag_e, _ = fit_best_lag_first_half(eye_stacks[e], events, mapping, chip_ms, iris_diam_med_video[e] * 0.5)
        lags.append(lag_e)
    lag_ms = float(np.median(lags))

    # 4. 精确曝光对齐三态分类（L1 / L2 / OFF / TRANSITION）
    slots, level_l1, level_l2 = classify_frame_slots(events, mapping, geom, chip_ms, lag_ms=lag_ms, margin_ms=10.0)
    idx_l1 = np.flatnonzero(slots == 1)
    idx_l2 = np.flatnonzero(slots == 2)
    idx_off = np.flatnonzero(slots == 0)

    # 若严格 10ms 保护带导致某状态帧数过少，回退至 4ms 保护带
    if min(len(idx_l1), len(idx_l2), len(idx_off)) < 8:
        slots, level_l1, level_l2 = classify_frame_slots(events, mapping, geom, chip_ms, lag_ms=lag_ms, margin_ms=4.0)
        idx_l1 = np.flatnonzero(slots == 1)
        idx_l2 = np.flatnonzero(slots == 2)
        idx_off = np.flatnonzero(slots == 0)

    # 5. 理论凸面镜双位置位移预测（同时支持垂直 Δy 与水平 Δx）
    fx_video = float(intr["fx"]) * sx
    fy_video = float(intr["fy"]) * sy
    z_mm = float(meta["distanceStats"]["meanCm"]) * 10.0
    fc = CORNEA_R_MM * 0.5
    scale_mirror = fc / (z_mm + fc)
    pred_du_video = fx_video * scale_mirror * (geom["deltaX"] / z_mm)
    pred_dv_video = fy_video * scale_mirror * (geom["deltaY"] / z_mm)
    pred_vec = (pred_du_video, pred_dv_video)

    # 6. 审计 L1 vs L2 期间的头姿、距离和追视稳定性（验证高频对称消除慢漂移与追视！）
    def group_pose(idxs: np.ndarray) -> dict:
        if len(idxs) == 0:
            return {}
        out = {}
        for key in ("distanceCm", "yawDeg", "pitchDeg", "rollDeg"):
            vals = [float(frames[mapping[i]["engineFrameIndex"]][key]) for i in idxs if frames[mapping[i]["engineFrameIndex"]].get(key) is not None]
            out[key] = round(float(np.median(vals)), 2) if vals else None
        return out

    pose_l1 = group_pose(idx_l1)
    pose_l2 = group_pose(idx_l2)

    # 7. 多帧相干叠加定位（Stacked-3A + Stacked-MeanDoG）+ 时空双重验证
    eye_results = {}
    vis_panels = {}
    stacked_rel_for_3d = {"L1": {}, "L2": {}}

    with torch.inference_mode():
        for e in EYES:
            iris_r_v = iris_diam_med_video[e] * 0.5
            # 只对 3B 有效拟合的帧做叠加（避免眨眼帧混入）
            valid_l1 = [int(i) for i in idx_l1 if iris_valid_mask[e][i]]
            valid_l2 = [int(i) for i in idx_l2 if iris_valid_mask[e][i]]
            valid_off = [int(i) for i in idx_off if iris_valid_mask[e][i]]
            if len(valid_l1) < 3:
                valid_l1 = [int(i) for i in idx_l1]
            if len(valid_l2) < 3:
                valid_l2 = [int(i) for i in idx_l2]
            if len(valid_off) < 3:
                valid_off = [int(i) for i in idx_off]

            # 兼容旧版 4s/4s SPLIT_HALF：各半段减各自半段的 OFF 防止 4s 慢漂移眼睑边；
            # 新版 PER_ON_CHIP 高频交错：L1/L2/OFF 全程共时穿插，共享全部 OFF 帧获得最高信噪比！
            if geom["alternationScheme"] == "SPLIT_HALF":
                half_idx = n // 2
                valid_off_l1 = [i for i in valid_off if i < half_idx] or valid_off
                valid_off_l2 = [i for i in valid_off if i >= half_idx] or valid_off
            else:
                valid_off_l1 = valid_off
                valid_off_l2 = valid_off

            # 多帧叠加前自动剔除快速眼跳/瞬态偏离帧（Fixation-Gated Coherent Stacking）
            valid_l1, dropped_l1 = filter_saccade_outlier_frames(valid_l1, iris_v_interp[e])
            valid_l2, dropped_l2 = filter_saccade_outlier_frames(valid_l2, iris_v_interp[e])
            valid_off_l1, dropped_off1 = filter_saccade_outlier_frames(valid_off_l1, iris_v_interp[e])
            valid_off_l2, dropped_off2 = filter_saccade_outlier_frames(valid_off_l2, iris_v_interp[e])

            # 160×96 眼区多帧均值叠加
            m_l1_eye = eye_stacks[e][valid_l1].astype(np.float32).mean(axis=0)
            m_l2_eye = eye_stacks[e][valid_l2].astype(np.float32).mean(axis=0)
            m_off1_eye = eye_stacks[e][valid_off_l1].astype(np.float32).mean(axis=0)
            m_off2_eye = eye_stacks[e][valid_off_l2].astype(np.float32).mean(axis=0)
            diff1_eye = m_l1_eye - m_off1_eye
            diff2_eye = m_l2_eye - m_off2_eye
            dog1_eye = dog_response(diff1_eye)
            dog2_eye = dog_response(diff2_eye)
            dog12_eye = dog_response(m_l1_eye - m_l2_eye)

            # 当采用无丢帧 MediaPipe 配准兜底时，在 100 帧极低噪声 OFF 均值图上做水平虹膜缘圆心与半径精修，
            # 彻底修正 MediaPipe 在戴镜缩像/斜雾晕下的系统偏心！
            iris_cx_eye, iris_cy_eye = WIDTH * 0.5, HEIGHT * 0.5
            limb_conf = None
            if iris_align_source[e] == "MP_STACK_LIMB_REFINE":
                m_off_all = 0.5 * (m_off1_eye + m_off2_eye)
                rcx, rcy, rr, lconf = refine_iris_center_horizontal_limb(m_off_all, iris_r_v)
                limb_conf = round(lconf, 2)
                if lconf >= 1.5:
                    iris_cx_eye, iris_cy_eye = rcx, rcy
                    iris_r_v = rr
                    iris_diam_med_video[e] = 2.0 * rr

            # 240×180 宽视野多帧均值叠加
            m_l1_wide = wide_stacks[e][valid_l1].astype(np.float32).mean(axis=0)
            m_l2_wide = wide_stacks[e][valid_l2].astype(np.float32).mean(axis=0)
            m_off1_wide = wide_stacks[e][valid_off_l1].astype(np.float32).mean(axis=0)
            m_off2_wide = wide_stacks[e][valid_off_l2].astype(np.float32).mean(axis=0)
            diff1_wide = m_l1_wide - m_off1_wide
            diff2_wide = m_l2_wide - m_off2_wide

            # 眼眶相位相关亚像素追视量测与补偿（Pursuit-Compensated Spatial Gate）：
            # 若受试者在 L2 时微弱追视 Δe_pursuit，则相对虹膜中心的表观角膜位移会减少约 Δe_pursuit，
            # 补偿后预测位移 Δg_pred_comp = Δg_pred - Δe_pursuit（仅沿主基线方向补偿，防正交噪声）。
            p_dx, p_dy, p_resp = estimate_pursuit_from_orbit(m_l1_wide, m_l2_wide, iris_r_v)
            # 沿物理基线单位向量投影追视分量（抑制非基线轴向干扰）
            pred_norm = math.hypot(pred_vec[0], pred_vec[1])
            if pred_norm > 1e-6:
                ux, uy = pred_vec[0] / pred_norm, pred_vec[1] / pred_norm
                p_proj = p_dx * ux + p_dy * uy
                # 仅补偿与光源同向的追视（0 <= p_proj <= 1.2 * pred_norm），不把反向噪声引入门控
                p_comp_mag = float(np.clip(p_proj, 0.0, 1.2 * pred_norm))
                pred_vec_comp = (pred_vec[0] - p_comp_mag * ux, pred_vec[1] - p_comp_mag * uy)
            else:
                p_proj, p_comp_mag, pred_vec_comp = 0.0, 0.0, pred_vec

            # 路径 A：零重训 Stacked-3A（直接把多帧叠加均值图喂给 3A 网络，并在 0.80R 内解码）
            in1 = glint_input(np.clip(m_l1_eye, 0, 255).astype(np.uint8), np.clip(m_off1_eye, 0, 255).astype(np.uint8), np.clip(m_off1_eye, 0, 255).astype(np.uint8))
            in2 = glint_input(np.clip(m_l2_eye, 0, 255).astype(np.uint8), np.clip(m_off2_eye, 0, 255).astype(np.uint8), np.clip(m_off2_eye, 0, 255).astype(np.uint8))
            in_off = glint_input(np.clip(m_off1_eye, 0, 255).astype(np.uint8), np.clip(m_off1_eye, 0, 255).astype(np.uint8), np.clip(m_off1_eye, 0, 255).astype(np.uint8))
            gb = torch.from_numpy(np.stack([in1, in2, in_off])).to(device)
            gxy, gconf, _ = decode_glints(*glint_model(gb))
            s3a_l1_rel = (float(gxy[0, 0] - iris_cx_eye), float(gxy[0, 1] - iris_cy_eye))
            s3a_l2_rel = (float(gxy[1, 0] - iris_cx_eye), float(gxy[1, 1] - iris_cy_eye))
            s3a_conf = (float(gconf[0]), float(gconf[1]), float(gconf[2]))
            s3a_in_iris = (
                math.hypot(s3a_l1_rel[0], s3a_l1_rel[1]) <= 0.80 * iris_r_v
                and math.hypot(s3a_l2_rel[0], s3a_l2_rel[1]) <= 0.80 * iris_r_v
            )
            s3a_shift = (s3a_l2_rel[0] - s3a_l1_rel[0], s3a_l2_rel[1] - s3a_l1_rel[1])
            s3a_resid = math.hypot(s3a_shift[0] - pred_vec[0], s3a_shift[1] - pred_vec[1])
            s3a_resid_comp = math.hypot(s3a_shift[0] - pred_vec_comp[0], s3a_shift[1] - pred_vec_comp[1])
            s3a_spatial_pass = (
                s3a_conf[0] >= 0.5 and s3a_conf[1] >= 0.5 and s3a_in_iris
                and min(s3a_resid, s3a_resid_comp) <= shift_gate_px
            )

            # 路径 B：多帧叠加物理带通独立 argmax（对照基线）
            search_r = max(10.0, 0.80 * iris_r_v)
            md1_x, md1_y, md1_peak = refine_dog_peak(dog1_eye, iris_cx_eye, iris_cy_eye, search_r)
            md2_x, md2_y, md2_peak = refine_dog_peak(dog2_eye, iris_cx_eye, iris_cy_eye, search_r)
            md_l1_rel = (md1_x - iris_cx_eye, md1_y - iris_cy_eye)
            md_l2_rel = (md2_x - iris_cx_eye, md2_y - iris_cy_eye)
            md_shift = (md_l2_rel[0] - md_l1_rel[0], md_l2_rel[1] - md_l1_rel[1])
            md_resid = math.hypot(md_shift[0] - pred_vec[0], md_shift[1] - pred_vec[1])
            md_spatial_pass = (md1_peak >= 2.0 and md2_peak >= 2.0 and md_resid <= shift_gate_px)

            # 路径 B+（核心新方法）：尺度不变方向性凸面镜相干匹配（解析消去静态边/同码原地漫射雾/大跳移鬼影）
            cm = curvature_matched_locate(dog1_eye, dog2_eye, dog12_eye, iris_cx_eye, iris_cy_eye, search_r, pred_vec_comp)
            cm_resid_raw = math.hypot(cm["shiftPx"][0] - pred_vec[0], cm["shiftPx"][1] - pred_vec[1])
            cm["residRawPx"] = round(cm_resid_raw, 3)
            cm["residCompPx"] = cm["residPx"]
            cm_spatial_pass = (
                cm["peakGrayL1"] >= 1.5 and cm["peakGrayL2"] >= 1.5
                and cm["jointScore"] >= 0.8
                and min(cm_resid_raw, cm["residPx"]) <= shift_gate_px
            )
            cm["spatialPass"] = cm_spatial_pass

            # 优先使用高置信 Stacked-3A（若通过空间门控），否则使用方向性凸面镜相干匹配
            if s3a_spatial_pass:
                chosen_l1_rel = s3a_l1_rel
                chosen_l2_rel = s3a_l2_rel
                chosen_source = "STACKED_3A"
                chosen_spatial_pass = True
            else:
                chosen_l1_rel = (cm["relL1Px"][0], cm["relL1Px"][1])
                chosen_l2_rel = (cm["relL2Px"][0], cm["relL2Px"][1])
                chosen_source = "CURVATURE_DIR"
                chosen_spatial_pass = cm_spatial_pass

            stacked_rel_for_3d["L1"][e] = chosen_l1_rel
            stacked_rel_for_3d["L2"][e] = chosen_l2_rel

            # 路径 C：时间维双位置去静态底图 63 错位码零分布检验（严防留出泄漏）
            xy1_eye = (iris_cx_eye + chosen_l1_rel[0], iris_cy_eye + chosen_l1_rel[1])
            xy2_eye = (iris_cx_eye + chosen_l2_rel[0], iris_cy_eye + chosen_l2_rel[1])
            code63 = code63_verify_dual_anchor(
                eye_stacks[e], xy1_eye, xy2_eye, events, mapping, chip_ms, train_off_indices=valid_off_l1
            )

            # L1 / L2 各自 16 码元独立时间相关性（在各自精定位处采样）
            def slot_corr(rel_xy, target_level):
                px = int(np.clip(round(iris_cx_eye + rel_xy[0]), 2, WIDTH - 3))
                py = int(np.clip(round(iris_cy_eye + rel_xy[1]), 2, HEIGHT - 3))
                sig = np.array([float(dog_response(eye_stacks[e][i].astype(np.float32))[py - 1:py + 2, px - 1:px + 2].max()) for i in range(n)])
                r = float(pearson_r(sig, target_level))
                return round(r, 4) if np.isfinite(r) else None

            r_l1_only = slot_corr(stacked_rel_for_3d["L1"][e], level_l1)
            r_l2_only = slot_corr(stacked_rel_for_3d["L2"][e], level_l2)

            # 宽视野同码眼镜片鬼影检测与位移分离比（按精修后虹膜中心平移回宽视野坐标）
            iris_shift_x = iris_cx_eye - WIDTH * 0.5
            iris_shift_y = iris_cy_eye - HEIGHT * 0.5
            c1_wide = (WIDE_W * 0.5 + iris_shift_x + stacked_rel_for_3d["L1"][e][0], WIDE_H * 0.5 + iris_shift_y + stacked_rel_for_3d["L1"][e][1])
            c2_wide = (WIDE_W * 0.5 + iris_shift_x + stacked_rel_for_3d["L2"][e][0], WIDE_H * 0.5 + iris_shift_y + stacked_rel_for_3d["L2"][e][1])
            g1, g2, ghost_shift = match_secondary_ghost_shift(diff1_wide, diff2_wide, c1_wide, c2_wide, pred_vec)

            eye_results[e] = {
                "irisAlignSource": iris_align_source[e],
                "iris3BFitRate": iris_fit_rate[e],
                "limbRefineShiftPx": [round(iris_shift_x, 2), round(iris_shift_y, 2)],
                "limbRefineConf": limb_conf,
                "nStackedFrames": {"L1": len(valid_l1), "L2": len(valid_l2), "OFF": len(valid_off_l1)},
                "saccadeFramesDropped": {"L1": dropped_l1, "L2": dropped_l2, "OFF": dropped_off1},
                "orbitPursuit": {
                    "vecPx": [round(p_dx, 3), round(p_dy, 3)],
                    "axisProjPx": round(p_proj, 3),
                    "compAppliedPx": round(p_comp_mag, 3),
                    "predCompVideoPx": [round(pred_vec_comp[0], 3), round(pred_vec_comp[1], 3)],
                    "phaseCorrResp": round(p_resp, 3),
                },
                "irisDiamMedVideoPx": round(iris_diam_med_video[e], 2),
                "chosenSource": chosen_source,
                "stacked3A": {
                    "confL1": round(s3a_conf[0], 4),
                    "confL2": round(s3a_conf[1], 4),
                    "confOffSelf": round(s3a_conf[2], 4),
                    "relL1Px": [round(s3a_l1_rel[0], 3), round(s3a_l1_rel[1], 3)],
                    "relL2Px": [round(s3a_l2_rel[0], 3), round(s3a_l2_rel[1], 3)],
                    "shiftPx": [round(s3a_shift[0], 3), round(s3a_shift[1], 3)],
                    "residPx": round(s3a_resid, 3),
                    "residCompPx": round(s3a_resid_comp, 3),
                    "spatialPass": s3a_spatial_pass,
                },
                "stackedMeanDoG": {
                    "peakGrayL1": round(md1_peak, 2),
                    "peakGrayL2": round(md2_peak, 2),
                    "relL1Px": [round(md_l1_rel[0], 3), round(md_l1_rel[1], 3)],
                    "relL2Px": [round(md_l2_rel[0], 3), round(md_l2_rel[1], 3)],
                    "shiftPx": [round(md_shift[0], 3), round(md_shift[1], 3)],
                    "residPx": round(md_resid, 3),
                    "spatialPass": md_spatial_pass,
                },
                "curvatureMatched": {k: v for k, v in cm.items() if k not in ("xy1", "xy2")},
                "temporalCode63": code63,
                "slotCorrL1": r_l1_only,
                "slotCorrL2": r_l2_only,
                "spatioTemporalPass": bool(code63["passed"] and chosen_spatial_pass),
                "secondaryGhostsL1": g1,
                "secondaryGhostsL2": g2,
                "ghostShift": ghost_shift,
            }
            vis_panels[e] = {
                "on1": m_l1_wide,
                "diff1": diff1_wide,
                "diff2": diff2_wide,
                "iris_c": (WIDE_W * 0.5 + iris_shift_x, WIDE_H * 0.5 + iris_shift_y),
                "c1": c1_wide,
                "c2": c2_wide,
                "g1": g1,
                "g2": g2,
            }

    # 8. 跨光源位置 3D 光学反演一致性核验（L1 独立反演 vs L2 独立反演 vs 双位融合）
    med_iris_src = {}
    for e in EYES:
        valid = iris_valid_mask[e]
        shx, shy = eye_results[e]["limbRefineShiftPx"]
        cx_v = (float(np.median(iris_v_interp[e][valid, 0])) if valid.any() else float(np.median(iris_v_interp[e][:, 0]))) + shx
        cy_v = (float(np.median(iris_v_interp[e][valid, 1])) if valid.any() else float(np.median(iris_v_interp[e][:, 1]))) + shy
        med_iris_src[e] = (cx_v / sx, cy_v / sy, iris_diam_med_video[e] / sx)

    optics_3d = {}
    for tag, lx, ly in (("L1", geom["pos1X"], geom["pos1Y"]), ("L2", geom["pos2X"], geom["pos2Y"])):
        intr_t = dict(intr)
        intr_t["lightOffsetXMm"] = lx
        intr_t["lightOffsetYMm"] = ly
        lx_i, ly_i, ld_i = med_iris_src["left"]
        rx_i, ry_i, rd_i = med_iris_src["right"]
        gl_rel = stacked_rel_for_3d[tag]["left"]
        gr_rel = stacked_rel_for_3d[tag]["right"]
        sol = solve_binocular_intrinsics(
            lx_i, ly_i, lx_i + gl_rel[0] / sx, ly_i + gl_rel[1] / sy, ld_i,
            rx_i, ry_i, rx_i + gr_rel[0] / sx, ry_i + gr_rel[1] / sy, rd_i,
            intr_t,
        )
        optics_3d[tag] = {
            "lightOffsetMm": [round(lx, 2), round(ly, 2)],
            "hdePd": round(float(sol[0]), 2) if sol is not None else None,
            "vdePd": round(float(sol[1]), 2) if sol is not None else None,
        }
    if optics_3d["L1"]["hdePd"] is not None and optics_3d["L2"]["hdePd"] is not None:
        optics_3d["fused"] = {
            "hdePd": round(0.5 * (optics_3d["L1"]["hdePd"] + optics_3d["L2"]["hdePd"]), 2),
            "vdePd": round(0.5 * (optics_3d["L1"]["vdePd"] + optics_3d["L2"]["vdePd"]), 2),
            "crossLightDeltaHdePd": round(abs(optics_3d["L1"]["hdePd"] - optics_3d["L2"]["hdePd"]), 2),
            "crossLightDeltaVdePd": round(abs(optics_3d["L1"]["vdePd"] - optics_3d["L2"]["vdePd"]), 2),
        }

    return {
        "sampleId": sample_dir.name,
        "subjectId": meta.get("subjectId"),
        "targetDistanceCm": meta.get("targetDistanceCm"),
        "meanDistanceCm": round(float(meta["distanceStats"]["meanCm"]), 2),
        "maxDistErrCm": round(float(meta["distanceStats"]["maxAbsErrorCm"]), 2),
        "glasses": meta.get("glasses"),
        "stimulusDiameterMm": meta.get("stimulusDiameterMm"),
        "mode": geom["mode"],
        "axis": geom["axis"],
        "alternationScheme": geom["alternationScheme"],
        "baselineMm": [round(geom["deltaX"], 2), round(geom["deltaY"], 2)],
        "fittedLagMs": lag_ms,
        "frameCounts": {
            "total": n,
            "L1_stable": int(len(idx_l1)),
            "L2_stable": int(len(idx_l2)),
            "OFF_stable": int(len(idx_off)),
            "transition": int(np.sum(slots == -1)),
        },
        "poseL1": pose_l1,
        "poseL2": pose_l2,
        "predShiftVideoPx": [round(pred_du_video, 3), round(pred_dv_video, 3)],
        "predShiftSource4KPx": [round(pred_du_video / sx, 3), round(pred_dv_video / sy, 3)],
        "eyes": eye_results,
        "optics3D": optics_3d,
    }, vis_panels


def save_showcase_png(res: dict, vis_panels: dict, out_path: Path):
    scale = 2
    pw, ph = WIDE_W * scale, WIDE_H * scale
    margin, top = 14, 62
    row_h = ph + 50
    board = Image.new("RGB", (4 * (pw + 10) + margin * 2, top + row_h * 2), "#090C10")
    draw = ImageDraw.Draw(board)
    font_path = Path("C:/Windows/Fonts/consola.ttf")
    font = ImageFont.truetype(str(font_path), 13) if font_path.is_file() else ImageFont.load_default()

    pdu, pdv = res["predShiftVideoPx"]
    fused = res["optics3D"].get("fused") or {}
    draw.text(
        (margin, 10),
        f"Symmetric Dual-Position Multi-Frame Stacking | {res['sampleId']} | {res['mode']} | "
        f"pred dG=({pdu:+.2f},{pdv:+.2f})px | Fused HDE={fused.get('hdePd')}Δ (ΔL1L2={fused.get('crossLightDeltaHdePd')}Δ)",
        font=font, fill="#F1F5F9",
    )
    draw.text(
        (margin, 32),
        f"Col1: L1 Mean ({res['frameCounts']['L1_stable']}f) | Col2: L1(ON-OFF) Cyan=Cornea Orange=Ghost | "
        f"Col3: L2(ON-OFF) ({res['frameCounts']['L2_stable']}f) Red=Cornea | Col4: Dual-Color Overlay (Cyan=L1, Red=L2)",
        font=font, fill="#94A3B8",
    )

    for r_idx, eye in enumerate(EYES):
        y = top + r_idx * row_h
        er = res["eyes"][eye]
        vp = vis_panels[eye]
        s3 = er["stacked3A"]
        cm = er["curvatureMatched"]
        c63 = er["temporalCode63"]
        gs = er.get("ghostShift") or {}
        title = (
            f"{eye.upper()} [{er['chosenSource']}] | CurvMatch dG={cm['shiftPx']} res={cm['residPx']}px | "
            f"3A res={s3['residPx']}px (p={s3['confL1']:.2f}/{s3['confL2']:.2f}) | "
            f"Code63 tr={c63['trainR']} ho={c63['heldOutR']} m={c63['margin']} PASS={er['spatioTemporalPass']} | "
            f"Ghost={gs.get('normPx', '-')}px"
        )
        draw.text((margin, y), title, font=font, fill="#E2E8F0")

        d1_u8 = np.clip(128.0 + 7.0 * vp["diff1"], 0, 255).astype(np.uint8)
        d2_u8 = np.clip(128.0 + 7.0 * vp["diff2"], 0, 255).astype(np.uint8)
        pos1 = np.clip(vp["diff1"] * 10.0, 0, 255)
        pos2 = np.clip(vp["diff2"] * 10.0, 0, 255)
        ov = np.stack([pos2, pos1, pos1], axis=2).astype(np.uint8)

        cols = [np.clip(vp["on1"], 0, 255).astype(np.uint8), d1_u8, d2_u8, ov]
        for c_idx, arr in enumerate(cols):
            x = margin + c_idx * (pw + 10)
            im = Image.fromarray(arr).resize((pw, ph), Image.Resampling.NEAREST).convert("RGB")
            board.paste(im, (x, y + 22))
            ic_xy = vp.get("iris_c", (WIDE_W * 0.5, WIDE_H * 0.5))
            icx, icy = x + ic_xy[0] * scale, y + 22 + ic_xy[1] * scale
            draw.line((icx - 6, icy, icx + 6, icy), fill="#64748B", width=1)
            draw.line((icx, icy - 6, icx, icy + 6), fill="#64748B", width=1)
            if c_idx in (0, 1, 3):
                cx, cy = x + vp["c1"][0] * scale, y + 22 + vp["c1"][1] * scale
                draw.ellipse((cx - 8, cy - 8, cx + 8, cy + 8), outline="#38BDF8", width=2)
            if c_idx in (2, 3):
                cx, cy = x + vp["c2"][0] * scale, y + 22 + vp["c2"][1] * scale
                draw.ellipse((cx - 8, cy - 8, cx + 8, cy + 8), outline="#F43F5E", width=2)
            if c_idx == 1 and vp["g1"]:
                gx, gy = x + vp["g1"][0]["xy"][0] * scale, y + 22 + vp["g1"][0]["xy"][1] * scale
                draw.rectangle((gx - 10, gy - 10, gx + 10, gy + 10), outline="#F59E0B", width=2)
            if c_idx == 2 and vp["g2"]:
                gx, gy = x + vp["g2"][0]["xy"][0] * scale, y + 22 + vp["g2"][0]["xy"][1] * scale
                draw.rectangle((gx - 10, gy - 10, gx + 10, gy + 10), outline="#FBBF24", width=2)

    board.save(out_path)


def format_markdown_summary(results: list[dict]) -> str:
    lines = [
        "# 对称高频双位置分时照明 + 多帧叠加真机评测汇总",
        "",
        "| 样本 ID | 模式 | 距离 / 戴镜 | 帧数 (L1/L2/OFF) | 理论位移 (px) | 左眼 Stacked-3A 残差 / 鬼影跳移 | 右眼 Stacked-3A 残差 / 鬼影跳移 | 双眼时空过关 | 3D HDE (L1 / L2 / 融合) |",
        "|---|---|---|---:|---:|---:|---:|:---:|---:|",
    ]
    for r in results:
        fc = r["frameCounts"]
        p = r["predShiftVideoPx"]
        le, re = r["eyes"]["left"], r["eyes"]["right"]
        l_g = (le.get("ghostShift") or {}).get("normPx", "-")
        r_g = (re.get("ghostShift") or {}).get("normPx", "-")
        both_ok = "PASS" if (le["spatioTemporalPass"] and re["spatioTemporalPass"]) else "FAIL"
        o3 = r["optics3D"]
        h1, h2 = o3["L1"]["hdePd"], o3["L2"]["hdePd"]
        hf = (o3.get("fused") or {}).get("hdePd")
        l_res = le["stacked3A"]["residPx"] if le["chosenSource"] == "STACKED_3A" else le["curvatureMatched"]["residPx"]
        r_res = re["stacked3A"]["residPx"] if re["chosenSource"] == "STACKED_3A" else re["curvatureMatched"]["residPx"]
        lines.append(
            f"| `{r['sampleId']}` | `{r['mode']}` | {r['meanDistanceCm']} cm · {r['glasses']} | "
            f"{fc['L1_stable']}/{fc['L2_stable']}/{fc['OFF_stable']} | ({p[0]:+.2f}, {p[1]:+.2f}) | "
            f"{l_res:.2f} px ({le['chosenSource']}) / {l_g} px | {r_res:.2f} px ({re['chosenSource']}) / {r_g} px | "
            f"**{both_ok}** | {h1} / {h2} / **{hf}Δ** |"
        )
    return "\n".join(lines) + "\n"


def main():
    parser = argparse.ArgumentParser(description="对称高频双位置分时照明 + 多帧叠加真机评测脚本")
    parser.add_argument("--root", type=Path, default=DEFAULT_DATASET_ROOT, help="StrabismusDataset 根目录")
    parser.add_argument("--weights", type=Path, default=DEFAULT_WEIGHTS_DIR, help="3A/3B 权重目录")
    parser.add_argument("--out", type=Path, default=DEFAULT_OUT_DIR, help="输出目录")
    parser.add_argument("--filter", type=str, default="", help="仅评测样本名包含该子串的双位置样本")
    parser.add_argument("--shift-gate-px", type=float, default=1.5, help="空间曲率位移门控阈值（1080p px）")
    args = parser.parse_args()

    args.out.mkdir(parents=True, exist_ok=True)
    device = "cuda" if torch.cuda.is_available() else "cpu"
    glint_model, _ = load_model(args.weights / "glint.pt", "glint", device)
    iris_model, _ = load_model(args.weights / "iris.pt", "iris", device)

    dp_samples = []
    for meta_path in sorted(args.root.glob("*/dataset_meta.json")):
        m = json.loads(meta_path.read_text(encoding="utf-8"))
        if (m.get("dualPositionPilot") or {}).get("enabled"):
            if not args.filter or args.filter in meta_path.parent.name:
                dp_samples.append(meta_path.parent)

    if not dp_samples:
        sys.stdout.buffer.write(f"未在 {args.root} 找到匹配的双位置样本。\n".encode("utf-8"))
        return

    results = []
    for sdir in dp_samples:
        res, panels = analyze_sample(sdir, glint_model, iris_model, device, shift_gate_px=args.shift_gate_px)
        results.append(res)
        save_showcase_png(res, panels, args.out / f"sym_dual_pos_{sdir.name}.png")
        sys.stdout.buffer.write(
            f"[DONE] {res['sampleId']} | {res['mode']} | lag={res['fittedLagMs']:.0f}ms | "
            f"L1/L2/OFF={res['frameCounts']['L1_stable']}/{res['frameCounts']['L2_stable']}/{res['frameCounts']['OFF_stable']} | "
            f"L_res={res['eyes']['left']['stacked3A']['residPx']:.2f}px R_res={res['eyes']['right']['stacked3A']['residPx']:.2f}px | "
            f"FusedHDE={(res['optics3D'].get('fused') or {}).get('hdePd')}Δ\n".encode("utf-8")
        )

    (args.out / "sym_dual_pos_report.json").write_text(json.dumps(results, ensure_ascii=False, indent=2), encoding="utf-8")
    md = format_markdown_summary(results)
    (args.out / "sym_dual_pos_summary.md").write_text(md, encoding="utf-8")
    sys.stdout.buffer.write(("\n" + md).encode("utf-8"))


if __name__ == "__main__":
    main()
