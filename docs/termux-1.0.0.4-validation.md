# Termux 1.0.0.4 修复与验证范围

更新日期：2026-12-07。源码版本为 **1.0.0.4 / versionCode 102**，后端为 Termux 社区 Codex CLI 0.174.0。当前是测试版源码；本页不表示已完成正式发布或全机型验收。

## 本轮修复

- 保留命令软链接的调用名称，修复 `ls`、`mktemp` 等 coreutils applet 启动失败。规范目标路径仍用于程序分类和 self-exe 标识。
- 补齐 Android linker 启动 ELF、脚本解释器及清空环境后的子进程所需运行时变量，让 CLI 能定位同目录 helper。兼容层不解析工具协议或审批。
- 在已有共享存储权限时，通过运行时进程环境为项目树提供有限 Git 信任，不修改全局 Git 配置。
- 补齐桌面 socket、资源和工作目录在 Debian 与 Android 之间的路径映射。
- 在本机桌面线程/轮次请求准备阶段，把主存储别名转换为 Android 提供的物理路径，并对应转换可写根。不会改写提示词、补丁正文、审批、历史会话文件或远端请求；用户符号链接和含 `..` 的路径仍由原生检查处理。
- 遵循 Termux 原生方案，移除失效的内置 GNU `node_repl` 自动注册，保留用户自定义的同名 MCP。

源码入口：[linker 兼容层](../tools/termux/linker_compat.c)、[桌面请求准备](../tools/runtime/codex-workspace-provider.cjs)、[Git 环境](../android/app/src/main/java/com/ai/codex/termux/SharedGitEnvironment.java)。

## 已完成验证

自动化记录包括 23 组 Linux 宿主测试、20 项 Node 测试、2360 项 Android 单元测试，以及由真实旧桌面资源重建的 1.0.0.2/1.0.0.3 适配升级检查。APK 的版本、签名、对齐、资源绑定及生产兼容库检查通过；临时跟踪代码未进入主应用。

安装后的四组设备测试逐项核对了工具退出码和文件状态：

| 范围 | 结果 |
| --- | --- |
| 基础命令、中文/空格临时目录、错误退出后的继续执行 | 通过 |
| 相对路径新增、修改、嵌套目录、重命名与内容读回 | 通过 |
| 原生补丁 Delete File | 失败，目标文件保留；见下节 |
| Python/Node 中文输出、共享项目 Git、非零退出码恢复 | 通过 |
| 升级前旧聊天恢复、物理 cwd 与相对文件新增 | 通过 |

宿主回归入口为 `python3 -B tools/ci/run-host-tests.py`；Node 测试入口为 `node --test tests/*.test.cjs`，浏览器相关测试还需相应 Playwright/Chromium 依赖。详细命令与依赖见 [测试指南](../tests/README.md)。真机原始会话、设备地址及本地诊断档案未随源码公开。

## 上游 Delete 限制

使用认证 Termux 包中的未修改、未重定位 CLI、原配 preload、独立临时配置、本地模型替身和合成文件，得到以下对照。原始 CLI 在本应用上下文运行，**尚未在真正的 `com.termux` 应用内复测**。

| 条件 | 原生补丁 Delete 结果 |
| --- | --- |
| `workspace-write`，普通目录名 | 退出 1，文件保留 |
| 同配置，父目录名增加 `-sandbox` | 退出 0，文件移除 |
| 独立临时 `danger-full-access`，普通目录名 | 退出 0，文件移除 |

三项对照中的 Add、Move 均成功；两个 workspace 对照的审批数量相同。同一原始二进制的 standalone apply-patch 删除也成功。

匹配版本源码中，Delete 写入工具 stderr 的文案隐藏底层原因，而沙箱拒绝识别依赖输出关键词，包含 `failed to write file` 和 `sandbox`，缺少 `failed to delete file`。这与路径关键词改变恢复结果的实测相符。首次 Android 平台文件沙箱错误的具体调用链属于源码推导，未在真机直接捕获完整错误链。

同类症状的上游报告：[openai/codex #18534](https://github.com/openai/codex/issues/18534)。其他平台的同症状不自动意味着同一内部原因。本项目尚未修改上游 CLI 来修复此问题；不应把改目录名或放宽主权限作为产品修复。

## 发布与使用边界

- 打包脚本调用 `assembleDebug`，候选 APK 的实际清单包含 `application-debuggable`。项目按用户决定，后续测试和面向用户发布的 APK 均保留调试能力，用于 ADB 排查和私有数据备份；这不再作为发布阻碍。首次安装、覆盖升级及完整功能仍需验收，覆盖升级应保持现有签名身份。
- 当前设备覆盖主要是已有环境上的安装升级与四组回归。干净首次安装、初始化桌面和 CLI 的完整链路仍需验证；不能把宿主资源迁移测试当成首次安装验收。
- 真机结果限于已测 Android 17 ARM64 设备，不代表所有 ROM、折叠屏或高权限手机操控通道已验收。
- Android 应用 UID 权限不能当成桌面 Linux 的文件沙箱隔离。策略名称本身不证明相应文件隔离已经生效。
- Python `input()` 下 Ctrl+C 可能延迟到补入换行后生效；普通命令退出和错误恢复另有成功验证。
- 显式把 `/sdcard/...` 写入补丁正文仍可能被原生 no-follow 检查拒绝，应使用规范 cwd 下的相对路径或对应物理路径。

[架构](architecture.md) · [兼容性](compatibility.md) · [构建](build.md)
