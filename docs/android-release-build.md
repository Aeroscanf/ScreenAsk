# 屏问 Android 打包说明

这份文档用于说明“屏问”的调试包和正式包如何生成。

## 1. 环境要求

- JDK 17
- Android SDK
- 可用的 `JAVA_HOME`

如果你在 Windows 上，可以先验证：

```powershell
java -version
echo $env:JAVA_HOME
```

## 2. 生成 Debug APK

进入 Android 工程目录：

```powershell
cd C:\Users\zzz\Desktop\screenask\android-app
.\gradlew.bat packageDebugApk
```

输出目录：

```text
android-app/app/build/deliverables/pingwen-v1.0.0-debug.apk
```

## 3. 生成 Release APK

如果你还没有正式签名文件，也可以先生成未签名 release 包：

```powershell
cd C:\Users\zzz\Desktop\screenask\android-app
.\gradlew.bat packageReleaseApk
```

输出目录通常是：

```text
android-app/app/build/deliverables/pingwen-v1.0.0-release-unsigned.apk
```

## 4. 配置正式签名

把下面这个示例文件复制为：

```text
android-app/keystore.properties
```

示例文件位置：

```text
android-app/keystore.properties.example
```

内容示例：

```properties
storeFile=C:/path/to/pingwen-release.jks
storePassword=replace-with-your-store-password
keyAlias=pingwen
keyPassword=replace-with-your-key-password
```

配置好后再次执行：

```powershell
cd C:\Users\zzz\Desktop\screenask\android-app
.\gradlew.bat packageReleaseApk
```

如果签名配置有效，输出会变成：

```text
android-app/app/build/deliverables/pingwen-v1.0.0-release.apk
```

## 5. 一次生成全部 APK

```powershell
cd C:\Users\zzz\Desktop\screenask\android-app
.\gradlew.bat packageAllApks
```

## 6. 当前版本信息

- 应用名：`屏问`
- 包名：`com.screenask.assistant`
- versionCode：`2`
- versionName：`1.0.0`
