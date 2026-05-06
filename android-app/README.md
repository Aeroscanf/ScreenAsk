# 屏问 Android 客户端

当前版本已经改为“手机直连模型服务”架构：

- 不需要启动本地后端
- 不需要部署 `screenask-server`
- 截图和 OCR 在手机本地完成
- AI 请求直接从手机发往你填写的 OpenAI-compatible 服务

## 使用前准备

你需要准备 3 项信息：

1. 模型服务地址
2. API Key
3. 模型名称

如果你准备直接用 Google Gemini，推荐先填这组默认值：

```text
模型服务地址 = https://generativelanguage.googleapis.com/v1beta/openai
API Key = 你的 Google AI Studio API Key
模型名称 = gemini-2.5-flash
```

也支持兼容 OpenAI Chat Completions 的其他服务，只要它们提供：

- `/chat/completions`
- Bearer Token 鉴权

## App 内配置流程

1. 打开“屏问”
2. 进入“模型设置”
3. 填写：
   - 模型服务地址
   - API Key
   - 模型名称
4. 点击“测试配置”
5. 测试通过后点击“保存配置”
6. 返回首页或悬浮窗继续使用

## Gemini 默认值

当前 App 设置页已经内置：

- 默认模型服务地址：`https://generativelanguage.googleapis.com/v1beta/openai`
- 默认模型名称：`gemini-2.5-flash`

首次使用时通常只需要补一个 API Key。

## 推荐验证顺序

1. 先验证“测试配置”
2. 再试一次“提问”
3. 再试一次“翻译”
4. 最后验证悬浮窗拖动、关闭、结果复制

## 网络注意事项

- 手机或模拟器本身必须能直接访问你填写的模型域名
- 如果是模拟器，`10.0.2.2` 只表示访问宿主机，不再是默认必填项
- 如果模型服务需要代理，代理必须工作在设备可访问的网络链路上

## 当前主要能力

- 截图分析
- 悬浮窗提问
- 悬浮窗翻译
- OCR 结果复用
- 模型配置测试

## 调试建议

- “测试配置”失败时，先检查模型服务地址是否以 `http://` 或 `https://` 开头
- 如果提示超时或连接失败，优先检查手机网络能否访问该域名
- 如果提示 401/403，优先检查 API Key
- 如果提示模型不存在，优先检查模型名称
