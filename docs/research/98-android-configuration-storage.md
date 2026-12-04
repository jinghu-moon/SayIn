# 98 Android 统一配置存储验收

阶段 0 的旧包、假凭据和验证入口见 [配置重构基线](98-android-configuration-baseline.md)。本阶段将手机设置、云服务账号和词库收口到 Application 持有的单一配置仓库。文件由 Android Keystore 加密，已提交快照完成原子替换并读回后发布。

## 覆盖安装

Redmi K40（Android 13/API 33）使用 `seeyuer.sayin.imagetest`。在阶段 0 APK 的产品入口写入非默认设置和五组假凭据，通过保留型通信测试留下原配对和发送账本，再覆盖安装新版。

~~~powershell
./scripts/verify_android_transport.ps1 -DeviceSerial <序列号> -TransportOnly -KeepUpgradeFixture -SkipBuild -SkipInstall
./scripts/verify_v3_upgrade.ps1 -DeviceSerial <序列号> -V2Fixture <保留的夹具目录> -ConfigurationUpgrade
~~~

| 项目 | 旧包保存的状态 | 覆盖安装复核 |
| --- | --- | --- |
| 应用设置、服务密钥、词库 | 非默认输入设置和五个独立加密文件 | 首次读取统一默认配置，旧文件、残片和精确的旧 Keystore 别名已清除 |
| 配对与原路由身份 | 一组证书和设备令牌 | 保留配对并经原证书和令牌认证。仅替换夹具的临时 loopback 端口 |
| 历史和 Outbox | 三条回执，状态为已提交输入、已过期、待核对 | 每条回执查询均收到完成消息，原修订号、顺序、执行元数据和解密正文一致，设备与 Windows 账本均保留 |
| 草稿 | 关联原请求的持久草稿 | 正文、选区和请求身份按原快照解密 |
| 输入动作 | 旧包产生两次夹具输入尝试 | 新包查询产生零次模拟输入、零次原生输入 |

设备测试两项通过。证据目录为 `desktop/target/v3-upgrade-58fe56e957384b8aabec983b4f837517/`。SQL 对比使用只读不可变模式打开已关闭的账本，schema 7 前后相同，原列逐项一致，完整性检查为 `ok`。本次配置升级夹具使用文本回执。

## 验证入口

~~~powershell
python scripts/check_i18n.py
./scripts/gradle.ps1 :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
./scripts/gradle.ps1 :app:assembleImageTest :app:assembleImageTestAndroidTest '-Psayin.instrumentationBuildType=imageTest'
./scripts/verify_android_transport.ps1 -DeviceSerial <序列号> -FullSuite -SkipBuild
~~~

配置故障验证覆盖已受理写入顺序、等待者退出、读回结果不明、旧件清理重试、Keystore 密钥丢失、认证失败与原子文件残片。配置重置更新快照身份。编辑器改变账号授权范围时，原密钥留空，需重新配置。

云协议回归使用现有受控 HTTP、WebSocket 与签名夹具，以及统一账号读回后的业务参数对照。网络回归使用 ADB reverse、loopback WSS 和模拟输入适配器。

- JVM 316 项通过，失败和跳过均为 0。双语资源检查、Lint、普通与隔离 Debug 构建通过。
- Redmi K40 文本及界面套件 196 项通过，另有 10 项因前置条件跳过。模拟输入两次且无重放。证据目录为 `desktop/target/image-android-fixture-ea8eef30-fe6e-4cbc-bbdc-2b92e81b1c1c/`。
- 独立图片套件 5 项通过，另有 2 项因前置条件跳过。模拟输入一次且无重放。证据目录为 `desktop/target/image-android-fixture-8535118f-1a7f-4ca8-b607-9476c666d35f/`。
- 跳过项与阶段 0 一致，包含外部模型、专项协议条件及付费服务凭据。回归未使用生产密钥，未覆盖安装日常包。本阶段的设备用例确认了 Keystore 与原子文件恢复，完整便携文件恢复和跨设备测量归入阶段 2。
