# 贡献指南

感谢你愿意参与 **格式工厂 · Format Factory (Android)**。

## 分支约定
- `main`：只存放**已验证通过**的代码
- `dev`：所有日常开发都在这里进行
- 合并到 `main` 前必须通过：`./gradlew :app:testDebugUnitTest`（涉及原生改动另需真机冒烟）

## 开发环境
- Android Studio（或 JDK 17 + Android SDK 36）
- Gradle Wrapper 已入库（Gradle 9.3.1）
- 常用命令（在 `android/` 目录执行）：

```bash
./gradlew :app:testDebugUnitTest     # JVM 单元测试（脱壳算法 + 领域逻辑）
./gradlew :app:assembleDebug         # 调试包
./gradlew :app:assembleRelease       # 三 ABI 发布包（输出在 app/build/outputs/apk/release/）
```

- 需要 **minSdk 24**（FFmpeg 底层库要求，不可调低）
- 正式签名读取 `android/key.properties`，缺失时自动回退 debug 签名
- 版本号唯一事实源：`android/app/build.gradle.kts` 的 `baseVersionCode` / `appVersionName`（`+N` 是 versionCode，每次发版必须递增；ABI 分包额外叠加 `1000 × ABI 序号`）
- 图标由脚本生成：`python3 tool/generate_icons.py`（仓库根目录执行，覆盖 `res/mipmap-*` 与自适应图标 XML；**不得手改 PNG**）

## 项目结构
```
android/app/src/main/kotlin/com/starksky16/formatfactory/
├── domain/     领域模型、格式预设表（formats_*_data）、FFmpeg 命令拼装、B站缓存扫描、压缩/分段计算
├── data/       SQLite 历史库、SharedPreferences 设置、FileStore 输出策略、存储/权限/脱壳/媒体探测
├── service/    任务队列（StateFlow）、前台保活服务与通知
├── di/         Koin 依赖图
├── ui/         Jetpack Compose Material3 页面
└── unlock/     脱壳算法（Ncm/Qmc/Kgm/Kwm，纯 Kotlin）
android/app/src/test/java/.../      JVM 单元测试（含真实 .ncm 样本与往返样本）
```

## 想加一种格式？
- **转码格式**：改 `android/app/src/main/kotlin/.../domain/Formats*Data.kt`——复制一条 `FormatPreset` 改三处：`name/extension`（显示名与扩展名）、`fields`（设置页参数下拉框）、`buildArgs`（FFmpeg 参数，均有中文注释）
- **脱壳格式**：`unlock/` 包，照 Ncm/Qmc/Kgm 的实现加 JVM 单元测试，并在 `data/UnlockRepository.kt` 与 `domain/UnlockExtensions.kt` 登记路由

## 发版
1. 在 `android/app/build.gradle.kts` 递增 `baseVersionCode` 与 `appVersionName`
2. 合入 `main` 并打 annotated tag `vX.Y.Z`，推送 tag 触发 `release-apk.yml` 构建三 ABI APK 并创建 GitHub Release
3. dev 预发布：推送到 `dev` 且 commit message 含 `[build]` 时触发 `dev-build.yml`，产物发布到固定 tag `dev-build` 的 pre-release（debug 签名 + `.dev` 包名后缀，可与正式版并存）
