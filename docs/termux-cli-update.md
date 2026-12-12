# 在 1.0.0.5 单独更新 Termux CLI

已有 1.0.0.5 的用户可以保留 APK 和桌面版本，单独把内嵌 CLI 从 `0.175.0` 升到 `0.177.1`，也可从手机已安装的 APK 恢复原版。模型列表还取决于账号和服务端，更新工具不会切换模型。

## 使用

适用范围为主用户、ARM64、已完成初始化且支持 `run-as` 的 `com.ai.codex`。电脑需要 Python 3.12 或以上及 Android Platform Tools。用 USB 连接手机并授权 ADB，手机建议预留 1 GB 空间。在仓库根目录执行命令，Windows 可将 `python3` 换为 `python`。连接多台设备时，加上 `-s 设备序列号`。也可用 `ADB` 环境变量指定 adb 可执行文件。

1. 先检查。默认仅核对安装清单、两个程序和软件包记录，运行中的应用也能检查。

   ```bash
   python3 -B tools/termux/update_cli.py
   ```

2. 等任务结束，保存工作，在 Android 应用信息页停止 Codex。升级或回退期间保持 USB 连接，暂时别打开应用。工具发现该应用仍有进程会停止操作，不会代为强行关闭。

   ```bash
   python3 -B tools/termux/update_cli.py --apply
   ```

   默认从 Termux 主仓库下载约 88 MB。若旧版已下架，可用 `--apply --deb /path/to/codex_0.177.1_aarch64.deb` 传入已保存的同一包。两种方式都校验固定大小和 SHA-256。重复升级到相同版本会直接返回。

3. 重新打开应用，从「视图 → 打开终端」运行 `codex --version`，确认显示 `0.177.1`。检查原对话和新任务是否正常。如果需要恢复，先按第 2 步停止应用，再执行以下命令。回退无需联网。

   ```bash
   python3 -B tools/termux/update_cli.py --rollback
   ```

## 改动范围和故障处理

工具仅替换 `usr/bin/codex`、`usr/bin/codex-code-mode-host` 和 `usr/var/lib/dpkg/status` 中 codex 记录的版本与安装大小。其他软件包记录按原字节保留。工具不访问对话和登录配置，不改变 APK 安装回执。以后 APK 更换内嵌环境时可能覆盖该更新。

写入前，工具会在应用私有临时目录校验两个程序、运行新版的 `--version` 并备份原文件。逐文件替换出现异常时会尝试恢复。三个文件无法同时原子替换。若断电或进程被终止，先保持应用关闭，再运行只读检查。若提示 `mixed`，用 `--rollback` 恢复。未知哈希、其他运行环境及异常的包记录均拒绝覆盖。异常终止可能留下临时文件。

## 版本核验

- 1.0.0.5 的内嵌清单对应上游 `TermuxCliUpdate` 已知的 0.175.0 目标。仅支持 `/data/data/com.ai.codex/env` 这一等长迁移前缀。
- [Termux aarch64 包](https://packages.termux.dev/apt/termux-main/pool/main/c/codex/codex_0.177.1_aarch64.deb)的 SHA-256 为 `07666586bfd459d47c120bf3bd8def3e19968da2a2c397f8fab6f3acb2ba29b0`。固定摘要取自 2026-12-12 经 Termux 发行密钥核验的 InRelease 与 aarch64 Packages.gz。工具执行时按固定摘要校验，不跟踪滚动仓库的最新版。
- 后续版本需重新核对签名索引、依赖、包内文件和控制记录。本次依赖及其他文件未变。对两个版本的程序均在等长前缀迁移后校验。
- 运行回归测试可执行 `python3 -B tools/ci/run-host-tests.py --suite tools/termux/test_update_cli.py`。测试用合成数据，不连接手机。
