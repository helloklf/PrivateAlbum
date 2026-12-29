# 藏图（PrivateAlbum）

一款纯本地运行的 Android 相册自动分类与隐私相册工具：在手机上离线识别照片分类，把不想被系统相册索引的照片收进 `.nomedia` 隐私目录，并可选备份到 **中国移动云盘（139 云盘）**（使用用户自己的账号）。

> 本项目为个人自用 / 学习交流项目，与任何云盘服务商官方无关，不提供任何数据恢复或云服务可用性保证。

## 界面预览

<table>
  <tr>
    <td align="center" width="33%">
      <img src="screenshots/1.jpg" width="100%" alt="功能菜单" /><br />
      <sub>功能菜单：隐私相册、回收站、QQ / 微信 / 公众号图片</sub>
    </td>
    <td align="center" width="33%">
      <img src="screenshots/2.jpg" width="100%" alt="混淆图识别与解混淆" /><br />
      <sub>混淆图自动识别与一键解混淆</sub>
    </td>
    <td align="center" width="33%">
      <img src="screenshots/3.jpg" width="100%" alt="本地离线分类" /><br />
      <sub>本地离线分类，展示模型判断依据</sub>
    </td>
  </tr>
  <tr>
    <td align="center" width="33%">
      <img src="screenshots/4.jpg" width="100%" alt="微信公众号图片" /><br />
      <sub>微信公众号文章图片提取（需 ROOT）</sub>
    </td>
    <td align="center" width="33%">
      <img src="screenshots/5.jpg" width="100%" alt="中移云盘备份" /><br />
      <sub>中移云盘备份与双向同步</sub>
    </td>
    <td align="center" width="33%">
      <img src="screenshots/6.jpg" width="100%" alt="隐私相册筛选" /><br />
      <sub>隐私相册：本地 / 云端状态筛选</sub>
    </td>
  </tr>
</table>

## 功能

### 本地分类
- 离线模型 + 规则自动分组：**全部 / 证件照 / 动漫 / 人物 / 截图 / 其它**
  - 视觉零样本分类：MobileCLIP-S0（ONNX Runtime）
  - 证件照：ML Kit 中文 OCR + 关键词校验
  - 动漫 / 实拍冲突裁决：轻量二分类模型（ONNX Runtime）
- 网格自适应列数、横屏多列、长按多选、横向滑动框选
- 照片详情：横滑切换上一张 / 下一张、人工校正分类、设为壁纸、分享、删除（确认后自动切下一张）、完整路径展示
- 「精准匹配 / 更严格的分组」：按已有分析结果把匹配度不足 100% 的照片归入「其它」（不重新分析）；手动自定义过分组的照片始终保留在自定义分组里，不受匹配度限制
- 回收站：查看 / 恢复 / 彻底删除被系统移入回收站的图片

### 隐私相册
- 隐藏照片到 `Pictures/.PrivateAlbum/<分类>/`，带 `.nomedia`，系统相册和其它 App 选图器不可见
- 恢复（回到原路径）、永久删除（可同时删除云端备份），操作前均有确认弹窗
- 详情弹窗支持横滑切换、显示原图与分辨率、设为壁纸、恢复、删除；关闭后网格自动定位到刚看的照片
- 已备份到云端的照片右下角显示淡蓝色云朵角标
- 多选工具栏与滑动框选（首页 / 隐私相册 / 回收站统一交互）
- 在 vivo / iQOO 等会改写 `.PrivateAlbum` 目录名的系统上，强制绕过媒体服务直接移动文件（需要 root 或 Shizuku）

### 139 云盘备份（可选，需用户自行登录）
- App 内网页登录 139 云盘，自动捕获登录票据（授权由用户自己的账号产生，仅保存在本机 App 私有存储中）
- 面板实时读取云端「藏图备份」文件列表，分两组显示：
  - 本地照片数 / 已备份数
  - 云端照片数 / 已下载数
  - `X 张只存在云端，Y 张只存在本地`
- **上传到云端 / 从云端下载** 双向增量同步；4 个文件并发；支持停止、后台进行、再次点击右上角云图标恢复进度
- 隐藏照片完成后自动后台上传（已连接且授权有效时）
- 删除 / 恢复照片时可勾选「同时删除云端备份」（移入 139 云盘回收站）
- 登录票据剩余不足 15 天时自动续期；启动 App 时自动检查授权状态

## 权限与数据说明

| 权限 | 用途 |
| --- | --- |
| `READ_MEDIA_IMAGES` / `READ_MEDIA_VISUAL_USER_SELECTED` / `READ_EXTERNAL_STORAGE`(≤32) | 读取相册照片做本地分类与隐私相册管理 |
| `INTERNET` / `ACCESS_NETWORK_STATE` | 仅用于连接**你自己登录的** 139 云盘进行备份 / 恢复 |
| `WAKE_LOCK` | 云同步期间保持 CPU 运行（后台进行 / 锁屏继续上传） |

- 照片分类、OCR、预览图生成全部在设备本地完成，不上传到任何第三方服务器。
- 只有当你主动连接 139 云盘后，照片才会通过 139 云盘接口上传到你自己的云盘账号；登录票据存储在本机 App 私有目录（`SharedPreferences("cloud_139")`），不随仓库分发。
- root / Shizuku 为可选能力：用于直接移动 / 删除隐藏目录文件、读取隐藏原图以恢复或备份；未授权时部分功能会提示需要授权或回退到 SAF / MediaStore 方式。
- 应用关闭了系统自动备份（`allowBackup=false`）。

### 免责声明
- 139 云盘部分使用非官方接口（参考开源项目 AList/OpenList 的 `drivers/139` 思路实现），接口可能随官方调整而失效，仅供个人学习与自用；请自行评估账号与数据风险。
- 隐藏 / 删除 / root 文件操作存在数据丢失风险，重要照片请自行做好多重备份。

## 构建

环境：Android Studio / JDK 17，compileSdk 35，minSdk 28，仅打包 `arm64-v8a`。

```bash
./gradlew assembleRelease
```

- `release` 默认使用本机 debug 签名（方便直接覆盖安装已有版本）。正式发布请配置自己的 release keystore，并通过未提交到仓库的 `key.properties` 读取；`.gitignore` 已忽略 `*.jks`、`*.keystore`、`key.properties` 等签名文件。
- `local.properties`（本机 SDK 路径）不纳入版本控制。

## 目录结构

```
app/src/main/java/com/cangtu/app/
  analysis/   本地识别：CLIP 零样本、OCR 证件照规则、动漫/实拍裁决
  data/       媒体库扫描、隐私相册、Room 数据库、139 云盘客户端与备份管理、root/Shizuku 辅助
  ui/         Compose 界面：首页、详情、隐私相册、回收站、139 云盘登录与备份面板
  assets/models/  内置 ONNX 模型
tools/        PC 端模型原型 / 量化 / 测试数据脚本
```

## 第三方资源与许可

- **MobileCLIP-S0** 视觉编码器（`clip_vision_mobileclip_s0_fp16.onnx`，源于 MobileCLIP / `Xenova/mobileclip_s0`）
- **deepghs/anime_real_cls** 动漫/实拍二分类模型（`anime_real_mobilenetv3.onnx`）
- AndroidX / Compose / Room、Coil、OkHttp、ONNX Runtime、ML Kit、libsu、Shizuku

> 内置模型权重的原许可请以对应上游仓库为准，再分发前请自行确认并补充相应许可声明。

本项目代码采用 [MIT License](LICENSE) 开源（第三方依赖与模型资源除外）。
