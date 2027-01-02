# 第三方组件与素材声明（NOTICE）

本仓库自身代码以 MIT 许可发布（见 `LICENSE`）。运行时/构建时用到的第三方组件归属如下，
均为可再分发的开源许可，未包含任何闭源二进制。

| 组件 | 版本/来源 | 许可 | 用途 |
|---|---|---|---|
| ONNX Runtime Android | `com.microsoft.onnxruntime:onnxruntime-android` 1.17.1（`app/libs/onnxruntime-android-1.17.1.aar` 或 Maven 同名依赖） | MIT | 本机跑 OCR 推理 |
| PaddleOCR PP-OCRv4 mobile 检测模型 | `app/src/main/assets/ocr/det.onnx` | Apache-2.0 | 文字检测 |
| PaddleOCR PP-OCRv4 mobile 识别模型 | `app/src/main/assets/ocr/rec.onnx` | Apache-2.0 | 文字识别 |
| PaddleOCR 字典 | `app/src/main/assets/ocr/keys.txt` | Apache-2.0 | 识别字符表 |
| `mine_icon_ref.png` | 本项目自建于真机截图 | MIT | 底栏「我的」图标形状对照 |

说明：

- PaddleOCR 模型从其官方仓库导出后在**手机本机**离线推理，不上传任何图片或识别结果。
- 本项目不包含、也不调用任何第三方 App 的私有 SDK 或反编译产物；对被操作的目标 App（滴滴出行）
  只通过系统无障碍服务读取界面文本/节点并点击，不修改、不注入、不重打包目标 App。
- 若你二次分发，请保留本文件。
