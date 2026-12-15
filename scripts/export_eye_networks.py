"""导出 StrabismusLab EXP-024 双灯方案的 3A、3B 权重，逐一与实验解码核对。"""

import argparse
import hashlib
import sys
from pathlib import Path

import cv2
import numpy as np
import onnx
import onnxruntime as ort
import torch
from torch import nn
from torch.nn import functional as F


WEIGHTS = {
    "glint": ("exp013/weights-v32-clean16-synth35/glint.pt",
              "7215f3bd2dad18a58930c2045ba35050fb808864526d7d7f61d8bdd8522bd3b5"),
    "iris": ("exp024_cn_v2/weights-cnv2-phys20/iris.pt",
             "b98681bed7056558fcc5c38000334425e4766c627500e2cedd749067ddb80cb9"),
}


class Iris(nn.Module):
    def __init__(self, model):
        super().__init__()
        self.model = model
        # 实验 cv2.GaussianBlur(float32, (0,0), 6) 默认核长为 49，边界为 REFLECT_101。
        kernel = cv2.getGaussianKernel(49, 6, cv2.CV_32F)
        self.register_buffer("kernel", torch.from_numpy(kernel).reshape(1, 1, 49, 1))

    def forward(self, image):
        blur = F.conv2d(F.pad(image, (24, 24, 0, 0), mode="reflect"), self.kernel.transpose(2, 3))
        blur = F.conv2d(F.pad(blur, (0, 0, 24, 24), mode="reflect"), self.kernel)
        logits = self.model(torch.cat((image, image - blur), dim=1))
        labels = logits.argmax(dim=1, keepdim=True).float()
        return torch.cat((labels, logits.softmax(dim=1)[:, 2:4]), dim=1).flatten()


class Glint(nn.Module):
    def __init__(self, model, local_expectation):
        super().__init__()
        self.model = model
        self.local_expectation = local_expectation

    def forward(self, pair):
        on, off = pair[:, :1], pair[:, 1:]
        heatmap, presence, _ = self.model(torch.cat((on, off, off, on - off), dim=1))
        peak = heatmap.flatten(1).argmax(dim=1)
        xy = self.local_expectation(heatmap, torch.stack((peak % 160, peak // 160), dim=1))
        return torch.cat((xy.flatten(), presence.sigmoid()))


def fixture():
    # 与 JVM、iOS 的回归用例共用，完全由公式生成，不含真人数据。
    y, x = np.mgrid[:96, :160]
    r2 = (x - 79) ** 2 + (y - 48) ** 2
    off = np.where(r2 < 24**2, 56, 155) + (x * 3 + y * 5) % 11
    off[r2 < 9**2] = 25
    on = off.copy()
    on[(x - 75) ** 2 + (y - 43) ** 2 <= 4] = 249
    return on.astype(np.uint8), off.astype(np.uint8)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("lab", type=Path, help="独立实验工作树中的 experiments/StrabismusLab")
    parser.add_argument("--output", type=Path, default=Path(__file__).resolve().parents[1] / "shared/eye-networks")
    args = parser.parse_args()
    sys.path.insert(0, str(args.lab / "tools/learned_frontends"))
    import models
    from replay import load_model

    torch.set_num_threads(1)
    args.output.mkdir(parents=True, exist_ok=True)
    rng = np.random.default_rng(24)
    inputs = [fixture()] + [tuple(rng.integers(0, 256, (96, 160), np.uint8) for _ in range(2)) for _ in range(4)]
    for name, (relative, expected) in WEIGHTS.items():
        weight = args.lab / "build" / relative
        if hashlib.sha256(weight.read_bytes()).hexdigest() != expected:
            raise ValueError(f"{name} 权重与基线不一致")
        model, _ = load_model(weight, name, "cpu")
        iris = name == "iris"
        wrapper = Iris(model) if iris else Glint(model, models.local_expectation)
        target = args.output / f"{name}.onnx"
        torch.onnx.export(wrapper.eval(), torch.zeros((1, 1 if iris else 2, 96, 160)), str(target),
                          opset_version=17, input_names=["pixels"], output_names=["result"], dynamo=False)
        onnx.checker.check_model(str(target))
        session = ort.InferenceSession(str(target), providers=["CPUExecutionProvider"])
        for index, (on, off) in enumerate(inputs):
            if iris:
                reference = models.iris_input(off)
                logits = model(torch.from_numpy(reference[None]))
                probs = logits.softmax(dim=1).numpy()[0, 2:4]
                data = reference[None, :1]
            else:
                reference = models.glint_input(on, off, off)
                xy, p, _ = models.decode_glints(*model(torch.from_numpy(reference[None])))
                data = reference[None, :2]
            result = session.run(["result"], {"pixels": data})[0]
            if iris:
                labels, iris_p, upper_p = result.reshape(3, 96, 160)
                np.testing.assert_array_equal(labels, logits.argmax(dim=1).numpy()[0])
                np.testing.assert_allclose(np.stack((iris_p, upper_p)), probs, atol=2e-5)
                if index == 0:
                    print(name, np.bincount(labels.astype(int).flatten(), minlength=5),
                          iris_p.sum(), upper_p.sum(), iris_p[48, 79], upper_p[24, 79])
            else:
                np.testing.assert_allclose(result, np.r_[xy[0], p], atol=3e-5)
                if index == 0:
                    print(name, result)
        print(target.name, hashlib.sha256(target.read_bytes()).hexdigest())


if __name__ == "__main__":
    with torch.inference_mode():
        main()
