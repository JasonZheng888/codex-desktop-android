# 本地候选包

使用 [构建指南](build.md) 中的 `tools/termux/build_apk.py`。旧的 `build-production-candidate.py`、自建执行器资格包和 GNU 后端补丁流程已经移除。

先准备锁定的 Termux 资源、原生库、干净桌面资源；需要整包时再准备 Debian 镜像。每次使用一个新的输出目录。构建结果包含 APK、签名记录和 `build-report.json`，不要仅凭 Gradle 成功便宣称已在手机上验证。

覆盖安装必须匹配原签名，确认 versionCode 递增。测试应保留原来的账号、对话、项目和 `.codex` 授权；不要通过清数据掩盖升级失败。

[测试清单](../tests/README.md) · [运行架构](architecture.md)
