# 随声

> 说一句话，手机就照做。

离线中文语音控制的 Android 应用（兼容鸿蒙 4.x）。全程本地识别，不联网、不上传语音。
说「返回」「下一页」「点赞」「搜索车厘子」「打开哔哩哔哩」之类的话，App 用无障碍服务替你点、滑、打字。

## 特性

- **离线识别**：SenseVoiceSmall（228MB int8）+ sherpa-onnx，识别和命令解析都在手机本地完成
- **连续聆听**：打开监听就一直听，关掉即停；用能量 VAD 自动切句
- **无障碍执行**：返回 / 回桌面 / 最近任务、上下滑动翻页、点击按钮、输入文字
- **B 站 / 飞书常用操作**：播放控制、点赞投币收藏、底部 Tab、搜索等
- **省电模式**：熄屏且未充电时自动关闭麦克风，亮屏或充电自动恢复（可关）
- **无云端 LLM**：规则解析，不依赖任何服务

## 构建

需要 JDK 17、Gradle 8.9、Android SDK 34（platforms;android-34、build-tools;34.0.0）。

```bash
./gradlew assembleDebug
# 产物：app/build/outputs/apk/debug/app-debug.apk
```

模型文件（`model.int8.onnx` + `tokens.txt`，共约 229MB）**不放进 Git 仓库**。
两种获取方式：

1. 首次启动 App 时自动从 [hf-mirror](https://hf-mirror.com/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17) 下载（支持断点续传）；
2. 想打成「内置模型」的 APK：把两个文件放到 `app/src/main/assets/sensevoice/` 再编译。

## 安装与权限

1. 安装 APK（允许未知来源）；
2. 打开 App → 点 2 申请**麦克风 / 通知**权限；
3. 点 1 去系统设置 → 无障碍 → 已安装的服务 → **随声** → 开启（必须手动开）；
4. 回到 App → 点 3 启动监听；
5. 鸿蒙后台保活：设置 → 应用 → 应用启动管理 → 随声 → 手动管理，勾选「自启动」「后台活动」。

联网只用于首次下载模型（内置模型的版本首次启动无需联网）。

## 指令

| 说 | 做什么 |
| --- | --- |
| 返回 / 后退 | 全局返回 |
| 回桌面 | 系统桌面 |
| 最近任务 | 多任务 |
| 首页 / 回首页 / 去首页 | 当前 App 首页（B 站→底部“首页”，飞书→“消息”，否则回桌面） |
| 下一页 / 往下 / 翻页 / 下一个视频 | 向上滑（刷下一个视频） |
| 上一页 / 往上 / 上一个视频 | 向下滑 |
| 暂停 / 播放 | 媒体播放暂停 |
| 下一集 / 下一首 | 媒体下一首 |
| 上一集 / 上一首 | 媒体上一首 |
| 重播 / 重新播放 | 点播放器“重播” |
| 大声 / 小声 | 媒体音量 |
| 打开B站 / 打开哔哩哔哩 | 启动 B 站（`tv.danmaku.bili`） |
| 打开飞书 | 启动飞书（`com.ss.android.lark`） |
| 搜索车厘子 / 搜车厘子 | B 站搜索深链（在飞书里则用页内搜索） |
| 输入你好 | 往当前输入框写字 |
| 点搜索 / 点击搜索 | 找屏幕上对应文字/描述的控件并点击 |
| 点赞 / 投币 / 收藏 / 分享 / 关注 / 弹幕 / 全屏 / 倍速 / 评论 | 点对应按钮 |
| 消息 / 文档 / 日历 / 日程 / 通讯录 / 工作台 / 邮箱 / 发送 / 刷新 | 飞书底部 Tab 等按钮 |

## 已知限制

- 依赖无障碍按文字找按钮；App 改版或按钮只有图标时会失效（日志显示“没找到按钮”）
- 只适配了 B 站和飞书，其它 App 需自行加映射
- B 站外放时视频台词可能误触发（可加唤醒词缓解）
- Google Play 对无障碍 API 的非辅助用途有限制；各应用商店需声明无障碍用途
- 与哔哩哔哩、飞书官方无关，仅为个人辅助操作工具

## 许可与署名

- 本仓库代码：MIT（见 [LICENSE](LICENSE)）
- [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx)：Apache License 2.0
- **SenseVoiceSmall** 模型权重：FunAudioLLM / Alibaba，遵循 [FunASR 模型开源许可协议](https://github.com/modelscope/FunASR/blob/main/MODEL_LICENSE)；
  ONNX 版本由 [csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17](https://hf-mirror.com/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17) 提供
- 详见 [NOTICE](NOTICE)
