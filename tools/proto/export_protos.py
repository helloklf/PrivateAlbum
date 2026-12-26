# -*- coding: utf-8 -*-
"""用 PC 端 text encoder 预计算各类别的文本原型向量，写入 App assets。
输出: app/src/main/assets/models/clip_text_protos.bin  (float32 LE, shape [5, 512], 已 L2 归一化)
顺序必须与 Kotlin 侧 ClipClassifier.CLASS_NAMES 一致: 动漫, 截图UI, 图文海报, 实拍人物, 实拍其它, 证件卡片, 证书文书
"""
import os, json
import numpy as np
from eval import TextEncoder, embed_classes, CLASSES, HERE

OUT_DIR = os.path.join(HERE, "..", "..", "app", "src", "main", "assets", "models")
os.makedirs(OUT_DIR, exist_ok=True)

txt = TextEncoder()
names, proto = embed_classes(txt)
assert names == ["动漫", "截图UI", "图文海报", "实拍人物", "实拍其它", "证件卡片", "证书文书"], names
proto = proto.astype("<f4")
assert proto.shape == (7, 512), proto.shape
norms = np.linalg.norm(proto, axis=1)
assert np.allclose(norms, 1.0, atol=1e-4), norms
proto.tofile(os.path.join(OUT_DIR, "clip_text_protos.bin"))
with open(os.path.join(HERE, "clip_classes.json"), "w", encoding="utf-8") as f:
    json.dump({"order": names, "prompts": CLASSES}, f, ensure_ascii=False, indent=2)
print("saved protos", proto.shape, "norms", norms)
