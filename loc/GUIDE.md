# 汉化约定（Chestnut 桌面端）

目标：把 Rust/egui 桌面端界面的英文文案改为简体中文，保留所有代码标识符、格式化占位符与逻辑。

## 流程

1. 读目标文件，找出用户可见的英文文案（`ui.label`、`RichText::new`、`Button`、`hint_text`、`on_hover_text`、对话框标题/正文、`widgets::section`/`setting_row`/`dialog_buttons` 等）。
2. 写一个映射文件 `loc/maps/1X-<主题>.json`：`{"相对路径": {"英文原文": "中文"}}`。
   - 键必须是源码里**同一行、完整**的字符串字面量内容（不含四周引号）；`apply.py` 只替换整个字面量。
   - 带 `\` 续行的多行字面量、需要改 `format!` 参数、或原文里含 `\u{201c}` 这类转义的，不要放进映射，直接用小的 Python 脚本/`apply_patch` 精确替换。
3. 运行 `python3 loc/apply.py loc/maps/1X-<主题>.json`，看到 `applied cleanly` 才继续；若有 `MISSING` 必须补上或删掉该项。
4. 不要运行 `cargo build/check/fmt`（其他任务正在并行改别的文件，统一由主代理最后验证）。可以用 `grep -n`、`sed -n` 自查。

## 必须保持不动

- 所有标识符、`id_salt`、环境变量名（`LIGHTTOUCH_*`）、配置键、`format!` 的字段名/位置参数数量与顺序、URL、文件路径、bundle id、日志中的技术串。
- `\n`、`{}`、`{:?}`、`{name}` 等占位符必须原样保留且数量一致。
- ASCII 标点转为中文标点时注意：句末用「。」，省略号用「…」，引号用「“”」或「「」」，括号用「（）」。
- 中英文之间保留一个半角空格（如 `iOS 安装完成`、`MCC 为 3 位数字`）。
- 简洁、符合 macOS/iOS 中文用语习惯；不要直译腔（例：`Start the device to install.` → `启动设备后才能安装。`）。

## 术语表

| 英文 | 中文 |
| --- | --- |
| device | 设备 |
| this device | 此设备 |
| the running device | 运行中的设备 |
| iPhone / iPad / model names | 保留原文 |
| Legacy Store | 经典商店 |
| save state | 快照 |
| guest (tools) | 客户机（工具） |
| host | 宿主机 |
| session | 会话 |
| dock | 停靠栏 |
| overlay | 浮层 |
| inspector | 检查器 |
| controller / gamepad | 手柄 |
| preset | 预设 |
| motion sensors | 运动传感器 |
| screen scaling | 屏幕缩放 |
| resolution | 分辨率 |
| frame | 画框 |
| install / uninstall | 安装 / 卸载 |
| boot / shut down | 启动 / 关机 |
| force stop | 强制停止 |
| firmware | 固件 |
| jailbreak | 越狱 |
| carrier | 运营商 |
| SIM | SIM 卡 |
| network | 网络 |
| location | 位置 |
| keyboard | 键盘 |
| licenses | 许可证 |
| checksum | 校验和 |
| snapshot | 快照（存档快照用「快照」） |
| sign in / account | 登录 / 账户 |
| Wi-Fi | Wi-Fi |
| iOS | iOS（版本写法：`iOS 6.1.6`） |

## 风格示例

- `Start the device to see its apps` → `启动设备以查看其应用`
- `Couldn't read this device's apps` → `无法读取此设备上的应用`
- `Remove from device` → `从设备移除`
- `Nothing here runs on this device` → `此设备无法运行任何结果`
- `Why did the last app quit?` → `上一个应用为什么退出？`
- 按钮用动词或短语：`Cancel` → `取消`，`Retry` → `重试`，`Done` → `完成`，`Open` → `打开`。
