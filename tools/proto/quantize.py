# -*- coding: utf-8 -*-
"""把 MobileCLIP-S0 视觉编码器做静态 int8 QDQ 量化，并与 fp32 版本对比输出。"""
import os, glob, sys
import numpy as np
import onnxruntime as ort
from PIL import Image, ImageOps
from onnxruntime.quantization import quantize_static, CalibrationDataReader, QuantFormat, QuantType

Image.MAX_IMAGE_PIXELS = None
HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.abspath(os.path.join(HERE, "..", ".."))
FP32 = os.path.abspath(os.path.join(HERE, "..", "backup", "clip_vision_mobileclip_s0_fp32.onnx"))
INT8 = os.path.join(HERE, "clip_vision_int8.onnx")
CALIB_DIR = os.path.abspath(os.path.join(HERE, "..", "calib"))

NAMES = ["动漫", "截图UI", "图文海报", "实拍人物", "实拍其它"]
PROTOS = np.fromfile(os.path.join(ROOT, "app", "src", "main", "assets", "models", "clip_text_protos.bin"), dtype="<f4").reshape(5, 512)


def preprocess(path):
    im = Image.open(path)
    im = ImageOps.exif_transpose(im)
    if im.mode != "RGB":
        im = im.convert("RGB")
    w, h = im.size
    scale = 256 / min(w, h)
    nw, nh = max(256, round(w * scale)), max(256, round(h * scale))
    im = im.resize((nw, nh), Image.BICUBIC)
    left, top = (nw - 256) // 2, (nh - 256) // 2
    im = im.crop((left, top, left + 256, top + 256))
    return (np.asarray(im, dtype=np.float32) / 255.0).transpose(2, 0, 1)[None, ...]


FILES = sorted(glob.glob(os.path.join(CALIB_DIR, "*.img")))
TENSORS = []
for f in FILES:
    try:
        TENSORS.append((f, preprocess(f)))
    except Exception as e:
        print("skip", f, e)
print("calib images:", len(TENSORS))


class Reader(CalibrationDataReader):
    def __init__(self):
        self.it = iter(TENSORS)

    def get_next(self):
        try:
            _, x = next(self.it)
            return {"pixel_values": x}
        except StopIteration:
            return None

    def rewind(self):
        self.it = iter(TENSORS)


def main():
    if len(sys.argv) > 1 and sys.argv[1] == "eval":
        pass
    else:
        import onnx
        # 原模型 opset 14 太老，QDQ 的 per-channel DequantizeLinear(axis) 需要更高 opset
        m = onnx.load(FP32)
        m = onnx.version_converter.convert_version(m, 17)
        fp_base = os.path.join(HERE, "clip_vision_fp32_op17.onnx")
        onnx.save(m, fp_base)
        quantize_static(
            fp_base, INT8, Reader(),
            quant_format=QuantFormat.QDQ,
            activation_type=QuantType.QUInt8,
            weight_type=QuantType.QInt8,
            per_channel=True,
            extra_options={"ActivationSymmetric": False, "WeightSymmetric": True},
        )
        print(f"quantized: {os.path.getsize(FP32)/1048576:.1f} MB -> {os.path.getsize(INT8)/1048576:.1f} MB")

    def embeds(model_path):
        sess = ort.InferenceSession(model_path, providers=["CPUExecutionProvider"])
        out = []
        import time
        t0 = time.time()
        for _, x in TENSORS:
            e = sess.run(None, {"pixel_values": x})[0][0].astype(np.float32)
            out.append(e / np.linalg.norm(e))
        dt = (time.time() - t0) / len(TENSORS) * 1000
        return np.stack(out), dt

    e32, t32 = embeds(FP32)
    e8, t8 = embeds(INT8)

    def probs(e):
        logits = 100.0 * e @ PROTOS.T
        logits -= logits.max(axis=1, keepdims=True)
        p = np.exp(logits)
        return p / p.sum(axis=1, keepdims=True)

    p32, p8 = probs(e32), probs(e8)
    top32, top8 = p32.argmax(1), p8.argmax(1)
    agree = (top32 == top8).mean()
    print(f"top1 一致率: {agree:.1%} ({int((top32==top8).sum())}/{len(top32)})")
    print(f"top1 概率平均绝对差: {np.abs(p32.max(1) - p8.max(1)).mean():.4f}")
    print(f"余弦相似度(图像向量): {np.sum(e32*e8, axis=1).mean():.4f}")
    print(f"PC 单张耗时: fp32 {t32:.1f} ms -> int8 {t8:.1f} ms")
    for i in range(len(top32)):
        if top32[i] != top8[i]:
            print(f"  DIFF #{i} fp32={NAMES[top32[i]]}({p32[i].max():.2f}) int8={NAMES[top8[i]]}({p8[i].max():.2f})  fp32p=[{' '.join(f'{v:.2f}' for v in p32[i])}] int8p=[{' '.join(f'{v:.2f}' for v in p8[i])}]")


if __name__ == "__main__":
    main()
