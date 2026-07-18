# 屏问 / ScreenAsk

`屏问` 是一个 Android 屏幕 AI 助手。

它会在手机本地完成截图和 OCR，再直接从手机连接你配置的 OpenAI-compatible 模型服务，返回提问、翻译、总结和题目解析结果。

## 当前架构

- 不需要 `screenask-server`
- 不需要本地后端中转
- 模型请求直接从 Android 设备发出

## 项目结构

```text
screenask/
├── android-app/
└── docs/
```

## 目录说明

- `android-app/`: Android 客户端
- `docs/`: 使用说明与联调文档

## 产品信息

- 应用名：`屏问`
- 英文名：`ScreenAsk`
- 包名：`com.screenask.assistant`

## 当前能力

- 悬浮球、悬浮面板和快捷设置磁贴
- 高清截图、区域选取、无障碍文字快速通道与 OCR 回退
- 提问、翻译、总结、简化、关键点和题目解析
- 流式结果、停止、重试、分享、继续生成和同屏连续追问
- 多个模型直连配置、按操作分配和连接测试
- Android 选中文字/分享文本入口，无需截图或 OCR
- 翻译目标语言、敏感应用拦截和仅内存会话

## 快速开始

1. 打开 [`android-app/README.md`](/C:/Users/zzz/Desktop/screenask/android-app/README.md)
2. 按说明配置模型服务地址、API Key 和模型名
3. 在 App 里先点一次“测试配置”
4. 通过后再开始使用悬浮窗或截图分析

## 补充文档

- 直连模型配置说明：[`docs/direct-provider-setup.md`](/C:/Users/zzz/Desktop/screenask/docs/direct-provider-setup.md)
