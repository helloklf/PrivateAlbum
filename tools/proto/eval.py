# -*- coding: utf-8 -*-
"""在 PC 上用 MobileCLIP-S0 对已拉取的样本做零样本分类原型验证。"""
import sys, os, json
import numpy as np
import onnxruntime as ort
from PIL import Image, ImageOps
from tokenizers import Tokenizer

Image.MAX_IMAGE_PIXELS = None
HERE = os.path.dirname(os.path.abspath(__file__))
SAMPLES = os.path.join(HERE, "..", "samples")
META = os.path.join(HERE, "..", "samples.tsv")

VIS = sys.argv[1] if len(sys.argv) > 1 else "vision_model.onnx"
TXT = "text_model_quantized.onnx"

# 类别 -> 提示词模板（英文，CLIP 原生更擅长）
CLASSES = {
    "动漫": [
        "an anime illustration", "an anime girl illustration", "an anime key visual",
        "a manga page with black and white drawing", "a drawing of a cartoon character",
        "a chibi anime character illustration", "a digital painting of an anime character",
        "a 2d anime style artwork",
    ],
    "截图UI": [
        "a screenshot of a smartphone app user interface",
        "a mobile app screen capture",
        "a user interface design mockup",
        "a screenshot of a web page",
        "a screenshot of a chat conversation or social media post",
        "a phone screenshot showing an app menu or settings",
    ],
    "图文海报": [
        "a poster with text and graphics", "an infographic chart with text",
        "a product label or sticker", "a magazine or book cover",
        "a printed advertisement or flyer",
    ],
    "实拍人物": [
        "a photograph of a real person", "a selfie photograph of a real person",
        "a real life portrait photo of a human", "a candid photo of people taken by a camera",
        "a photo of a baby",
    ],
    "实拍其它": [
        "a photograph of a landscape", "a photograph of food", "a photograph of an everyday object",
        "a photograph of a building or street", "a photo of a screen or electronics device taken by camera",
        "a photograph of plants or animals",
    ],
    "证件卡片": [
        "a photo of an ID card", "a photo of a chinese resident identity card",
        "a photo of a passport", "a photo of a driver's license",
        "a photo of a bank card or credit card", "a photo of a social security card or health insurance card",
        "a photo of a work badge or student ID card", "a photo of a membership card or access card",
    ],
    "证书文书": [
        "a photo of a paper certificate with a red stamp", "a photo of a graduation certificate or diploma",
        "a photo of an award certificate or honor certificate", "a photo of a contract on paper",
        "a photo of a business license", "a photo of a paper receipt or invoice",
        "a photo of a property certificate or title deed", "a photo of a stamped official document on paper",
    ],
}
# 映射到业务类别
TO_BIZ = {"动漫": "动漫", "截图UI": "其它", "图文海报": "其它", "实拍人物": "人物", "实拍其它": "其它", "证件卡片": "证件照", "证书文书": "证件照"}

# 人工目检得到的真值（按 samples.tsv 顺序）
TRUTH = ["其它","动漫","其它","动漫","其它","其它","动漫","动漫","动漫","其它","其它","其它","其它","其它","其它","其它","其它","其它",
         "其它","其它","其它","其它","动漫","动漫","动漫","动漫","动漫","动漫","动漫","动漫","动漫","其它","动漫","其它","其它","动漫",
         "其它","其它","其它","其它","其它"]


def load_tokenizer():
    tok = Tokenizer.from_file(os.path.join(HERE, "tokenizer.json"))
    tok.enable_padding(length=77)
    tok.enable_truncation(max_length=77)
    return tok


class TextEncoder:
    def __init__(self):
        self.sess = ort.InferenceSession(os.path.join(HERE, TXT), providers=["CPUExecutionProvider"])
        self.in_names = [i.name for i in self.sess.get_inputs()]
        self.out_names = [o.name for o in self.sess.get_outputs()]
        self.tok = load_tokenizer()

    def encode(self, texts):
        embs = []
        for t in texts:
            enc = self.tok.encode(t)
            ids = np.array([enc.ids], dtype=np.int64)
            mask = np.array([enc.attention_mask], dtype=np.int64)
            feed = {}
            for n in self.in_names:
                if n == "input_ids": feed[n] = ids
                elif n == "attention_mask": feed[n] = mask
            outs = self.sess.run(None, feed)
            named = dict(zip(self.out_names, outs))
            emb = named.get("text_embeds", outs[0])
            embs.append(emb[0].astype(np.float32))
        return np.stack(embs)


def embed_classes(txt):
    names, proto = [], []
    for cls, templates in CLASSES.items():
        e = txt.encode(templates)
        e = e / np.linalg.norm(e, axis=1, keepdims=True)
        p = e.mean(axis=0)
        p = p / np.linalg.norm(p)
        names.append(cls)
        proto.append(p)
    return names, np.stack(proto)


class ImageEncoder:
    def __init__(self, name):
        self.sess = ort.InferenceSession(os.path.join(HERE, name), providers=["CPUExecutionProvider"])
        self.in_name = self.sess.get_inputs()[0].name
        self.out_names = [o.name for o in self.sess.get_outputs()]

    @staticmethod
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
        arr = np.asarray(im, dtype=np.float32) / 255.0  # 配置：do_normalize = false
        return arr.transpose(2, 0, 1)[None, ...]

    def encode(self, path):
        x = self.preprocess(path)
        outs = self.sess.run(None, {self.in_name: x})
        named = dict(zip(self.out_names, outs))
        emb = named.get("image_embeds", outs[0])
        e = emb[0].astype(np.float32)
        return e / np.linalg.norm(e)


def main():
    txt = TextEncoder()
    names, proto = embed_classes(txt)
    img = ImageEncoder(VIS)
    print("class names:", names)
    rows = [l.rstrip("\n").split("\t") for l in open(META, encoding="utf-8")]
    ok = 0
    confusion = {}
    for i, r in enumerate(rows):
        mid = r[0]
        try:
            e = img.encode(os.path.join(SAMPLES, f"{mid}.img"))
        except Exception as ex:
            print(i, mid, "decode fail", ex); continue
        logits = 100.0 * proto @ e
        p = np.exp(logits - logits.max()); p = p / p.sum()
        order = np.argsort(-p)
        top = names[order[0]]
        biz = TO_BIZ[top]
        truth = TRUTH[i]
        good = biz == truth
        ok += good
        confusion[(truth, biz)] = confusion.get((truth, biz), 0) + 1
        detail = " ".join(f"{names[k]}={p[k]:.2f}" for k in order[:3])
        print(f"{'OK ' if good else 'NG '} #{i:2d} id{mid:>6s} 真值={truth} 预测={biz:2s}({top}) | {detail} | {r[5][:34]}")
    print(f"\naccuracy(4分类, 仅这 {len(rows)} 个样本): {ok}/{len(rows)} = {ok/len(rows):.1%}")
    for k in sorted(confusion): print("  ", k, confusion[k])


if __name__ == "__main__":
    main()
