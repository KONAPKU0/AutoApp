# AutoApp 第三方声明 · Third-party notices

AutoApp adapts the virtual display, touch mapping, native capture, EGL preview and related tests from [MAA-Meow](https://github.com/Aliothmoon/MAA-Meow) under [AGPL-3.0](LICENSE). Adaptations include a standalone Shizuku user service, a new frame transport and restrictions on touch targets. The OCR model licenses and checksums are included in [assets/ocr](app/src/main/assets/ocr).

## 当前版本的组件

The optional offline retrieval path uses the [timm MobileNetV3 Small 100 LAMB](https://huggingface.co/timm/mobilenetv3_small_100.lamb_in1k) model by Ross Wightman and contributors ([Apache 2.0](app/src/main/assets/ocr/LICENSE-PaddleOCR)), from the [ONNX Community conversion](https://huggingface.co/onnx-community/mobilenetv3_small_100.lamb_in1k/tree/b1a19675d33130739e56503b5bfd6534a0f9e01d). AutoApp removed the classification head and retained the pooled feature tensor. The network contains no user training samples. The extraction and comparison procedure is in `tools/compare_icons.py`.

离线相似模板检索使用上述 MobileNetV3 的特征网络。AutoApp 移除了分类头，只保留全局池化特征，使用同一份 Apache 2.0 许可。

AutoApp 5.1 adapts the scheduled PIN wake sequence, polling, prompt waiting and dismissal callback from MAA-Meow's `remote/internal/WakeUnlockController.kt`, `Polling.kt` and `WakeKeyguardSupport.kt` under the same AGPL-3.0 license. AutoApp uses its own local credential store, one-shot schedule authorization and System UI recipient checks.

AutoApp 5.1 复用了 MAA-Meow 的定时唤醒、锁屏回调及等待逻辑。适配部分包括本机凭据存储、一次性定时授权和系统界面接收方检查。许可同上。

AutoApp 从 [Aliothmoon/MAA-Meow](https://github.com/Aliothmoon/MAA-Meow) 适配了虚拟屏、触控规划、指针映射、原生采集、EGL 预览及相关测试。修改包括拆分独立的 Shizuku 用户服务、替换跨进程画面传递方式、去除 MaaCore 工作进程依赖并限制触控目标。上游授权采用 [GNU AGPL-3.0](LICENSE)。

主要依赖与版本见 [app/build.gradle](app/build.gradle)。下表列出直接使用的主要组件，第三方组件保留各自的版权和许可证。

| 组件 | 用途 | 许可 |
| --- | --- | --- |
| [Shizuku API / Provider](https://github.com/RikkaApps/Shizuku-API) | 用户授权、设备服务 | [MIT](https://github.com/RikkaApps/Shizuku-API/blob/master/LICENSE) |
| [PaddleOCR](https://github.com/PaddlePaddle/PaddleOCR) | PP-OCRv5 Mobile 检测与识别模型 | [Apache-2.0](app/src/main/assets/ocr/LICENSE-PaddleOCR) |
| [MaaCommonAssets](https://github.com/MaaXYZ/MaaCommonAssets/tree/main/OCR/ppocr_v5/zh_cn) | ONNX 模型转换与字典，见[素材校验值](app/src/main/assets/ocr/NOTICE.txt) | [MIT](app/src/main/assets/ocr/LICENSE-MaaCommonAssets) |
| [ONNX Runtime Android](https://github.com/microsoft/onnxruntime) | 本地推理 | [MIT](https://github.com/microsoft/onnxruntime/blob/v1.21.1/LICENSE) |
| [OpenCV Android](https://github.com/opencv/opencv) | 图像处理、模板匹配 | [Apache-2.0](https://github.com/opencv/opencv/blob/4.12.0/LICENSE) |
| [OkHttp](https://github.com/square/okhttp) | 可选的 DeepSeek HTTPS 请求 | [Apache-2.0](https://github.com/square/okhttp/blob/parent-4.12.0/LICENSE.txt) |
| [AndroidX](https://github.com/androidx/androidx) 的 Core、Activity、Compose UI、Material 3 和 Material Icons | Android 应用与界面 | [Apache-2.0](LICENSE-Apache-2.0) |
| [Kotlin](https://github.com/JetBrains/kotlin)、[协程](https://github.com/Kotlin/kotlinx.coroutines)、[序列化](https://github.com/Kotlin/kotlinx.serialization) | 运行时、异步任务与脚本数据 | [Apache-2.0](LICENSE-Apache-2.0) |
| [Gradle Wrapper](https://github.com/gradle/gradle/tree/v8.13.0) | 下载和启动指定版本的构建工具 | [Apache-2.0](LICENSE-Apache-2.0) |

### MIT License

Shizuku API / Provider — Copyright (c) 2021 RikkaW<br>
ONNX Runtime — Copyright (c) Microsoft Corporation<br>
MaaCommonAssets — Copyright (c) 2023 MAA

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
