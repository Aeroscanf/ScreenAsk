# 个人微信自动回复可行性结论

## 结论

ScreenAsk 不实现“个人微信指定联系人无人确认自动回复”。这不是当前应用的合适扩展方向，也不建议为这个目标新建自动化发送项目。

## 原因

- Android 的 `NotificationListenerService` 只能接收系统发布的通知；只有通知自身提供 `RemoteInput` 快捷回复动作时，应用才可能发送回复，微信是否提供该动作并不受 ScreenAsk 控制。
- 用无障碍服务读取微信聊天界面、填写文本并点击发送，容易被微信版本和设备差异打断，也会大幅扩大 ScreenAsk 对聊天内容和发送行为的权限范围。
- 微信软件许可及服务协议第 8.2.1.6 禁止非腾讯授权的第三方软件进行自动化操作，以及访问、读取或控制微信的界面和数据。个人账号无人值守回复与这一限制直接冲突。
- 如果将来上架，Google Play 对无障碍自动化也禁止应用自主发起、规划和执行操作；AI 根据聊天内容决定并发送回复不适合作为普通工具应用功能。

## 可持续替代方案

1. 个人微信：继续使用 ScreenAsk 的截图或分享入口生成回复草稿，由用户复制并确认发送。
2. 企业客服：单独建设企业微信、公众号或客服系统集成，使用官方开放接口实现白名单和规则化自动回复。
3. 如需进一步验证通知能力，只做不发送消息的诊断实验，确认真实设备上的微信通知是否含有 `RemoteInput`；不能以无障碍点击作为兜底发送方案。

## 参考

- Android NotificationListenerService: https://developer.android.com/reference/android/service/notification/NotificationListenerService
- Android RemoteInput: https://developer.android.com/reference/android/app/RemoteInput
- Google Play AccessibilityService policy: https://support.google.com/googleplay/android-developer/answer/10964491
- 微信软件许可及服务协议: https://weixin.qq.com/cgi-bin/readtemplate?head=true&lang=zh_CN&s=default&t=weixin_agreement
