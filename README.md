# Codex Phone Lite

Independent experimental Android AI agent, not an official OpenAI product. Recovered source snapshot: **0.6.0 (versionCode 39)**. This is an early-stage, source-only prototype exploring mobile device state and user-authorized Android capabilities. The recovered application source is complete, but third-party build dependencies are intentionally omitted. Follow [dependency download and rebuild instructions](libs/README.md) before building. Historical build and test evidence is summarized; no fresh end-to-end build was performed for this publication. This is not a claim of complete device compatibility. The historical 0.5.1 text below remains useful for installation, and 0.6.0 adds isolated native Python computation and a restricted task workspace; see the public verification summary. Do not grant broad accessibility or file access unless needed. Never commit real Codex or ChatGPT authentication state (including auth.json, credential/token/session caches and device login responses), API keys, download logs or redirect headers, archived workspaces, personal files, emulator state, signing keystores or passwords. The gitignore helps exclude known risks but is not a substitute for a secret scan before every commit.

Codex Phone Lite 是 Android 原生控制台。Termux 在手机上运行官方 Codex，Android 无障碍服务提供设备操作，本机 MCP 连接两者。使用正式的 ChatGPT 登录流程。正常使用只需要手机和网络。

0.5.1 面向荣耀 GT Pro、Android 16、ARM64。交付 APK 内含官方 Codex 0.177.4 与 Alpine 3.24.2 的 ARM64 压缩包。已有 0.172.0 环境且已授权时，首次进入会尝试一次本机升级。未内置相应架构时从官方地址下载安装。测试覆盖范围和已知限制见 [测试报告](docs/测试报告.md)。

- **对话与附件**。保留会话历史，从 Codex 返回的可用模型中选择，通过 Android 文件选择器附上图片、短 PDF 或 UTF-8 文本。
- **手机操作**。授权后，Codex 可以打开参与任务的应用、读取页面、操作控件和查看结果。对话中显示实际工具进度，发送、删除、付款和用途不明确的操作会要求确认。
- **查看当前页**。在手机操作模式输入要了解的内容，点「查看当前页」。切到目标小程序并点「从此页开始」。Lite 从已打开的窗口读取，不会重开微信。自绘页面需要视觉信息时，Lite 会在手机上请求一次截图确认。
- **断线恢复**。本机桥接短暂断开时会尝试恢复原连接。需要重建 Codex 连接时，点原对话中的续做按钮即可等待连接，由 Codex 先检查现场再继续。

## 0.5.1 模型与重连

点对话顶部的模型名，再点「刷新」重新请求当前账号的可选模型。模型数量、读取时刻和 Codex 版本显示在列表顶部。「跟随默认模型」使用官方列表标记的默认值。点具体名称会在本会话固定该模型，其他会话不受影响。已固定的模型从成功读取的列表消失时，发送前保留草稿并提醒重选。刷新仅重新请求 app-server 的列表，不清空官方缓存。界面单独显示上次上报的模型与下一轮选择。

在 Lite 前台、设备解锁且原 Termux 授权有效时，遇到桥接心跳超时会检查现有进程的锁，每次断开最多一次，两次检查间隔至少 30 秒。只有带认证的通道恢复才能继续原会话。此检查不会重新提交任务。

## 0.4.0 所有文件直读

**首次设置**　打开 Lite 的「设置 → 存储与文件盘点 → 开启所有文件直读」。阅读共享范围后点「允许文件直读」。在 Android 的特殊应用访问页选择 Codex Phone Lite 并允许访问所有文件，再返回 Lite 确认显示「已开启」。若系统重建了应用，返回这里重新确认共享。Android 这项特殊权限包含读写能力。Lite 的新文件工具只提供搜索和读取，没有删除、修改或执行接口。

**开始使用**　点聊天输入框左侧的手机图标，选择「自主任务」，保持「仅直读」和 Remote 关闭。可以说「在所有共享存储里找文件名带项目周报的文件，读最新两份，列出差异和来源」。不需要开启无障碍，也无需先打开文件管理器或逐个选目录。

**权限范围**　扫描当前 Android 用户已挂载的共享卷，包括下载、文档、照片目录与可访问的 Android/media。系统私有数据、其他应用的 Android/data、Android/obb、受保护条目和符号链接排除在外。网络盘上未落地的文件和其他用户空间不在扫描范围。未开放所有文件访问时，旧的单目录元数据授权依旧可以单独使用。

**内容和隐私**　文件名与所读内容可能进入本次 OpenAI 对话。默认不开启，不建立常驻文件索引。敏感文件名和部分明显凭据模式会被拦截，无法识别所有敏感信息，尤其是图片或 PDF 里的内容。存有不愿分享的文件时请关闭此功能。点「关闭所有文件直读」停止 Lite 文件工具访问。还可点「管理 Android 所有文件权限」在系统内撤权。

**可读内容**　文件查找覆盖各种扩展名。UTF-8 文本可分段续读，图片与 PDF 以缩放后的 JPEG 返回，PDF 可指定页。DOCX、XLSX、PPTX 支持有限文本预览，ZIP 可查看条目名，音视频可查媒体信息。普通文件可请求 SHA-256 摘要。旧版 Office 二进制格式、加密文件和未知二进制不承诺解析。搜索被截断或有不可访问目录时，结果应注明范围。

## 自主任务

1. 进入 Lite 的「设置」。按需开启系统状态、直读日程、按姓名查联系人或授权文件夹。日历和联系人各自需要 Android 读取授权，默认关闭。使用情况访问只用于需要应用占用和使用记录的盘点。
2. 关闭 Remote Control。在聊天输入框左侧点手机图标，选择「自主任务」并确认。对话会记住这个模式。即使这个会话曾固定某个应用，进入自主任务也不会自动打开它。
3. 直接说目标，例如「看看今天下午的日程，结合电量和可用空间，帮我列会前准备清单」。默认「仅直读」，可留在聊天页，不用开启无障碍。结果通过已有的 Codex 会话发送给模型。
4. 需要操作界面时点「仅直读」→「允许本次」。下一次发送或续做可使用无障碍和已授权的应用，支持逐个授权的集合。需要实际读回结果才能继续操作。发送、删除、付款等仍需单次确认。下一次新任务恢复仅直读。
5. 授权不足时查看对话里的阻塞步骤。可以开启所需授权后在原会话续做。未选择界面许可时，续做同样受仅直读限制。

**读取范围**　日程仅限当前 Android 日历提供程序中的可见记录，返回时间和标题。联系人按名字搜索，只给显示名和是否有电话号码。单目录文件夹盘点只给文件名、大小、修改时间，支持按名称筛选和按最新排序。其他应用的私有聊天、数据库、凭据或未公开数据无法直接读取。原有「手机操作」仍按选定目标打开应用，「查看当前页」用于已打开的子页面。

## 手机任务的只读状态

在「设置」打开「允许手机任务读取系统状态」，在对话输入框左边选择「手机操作」，沿用已有的应用与无障碍授权。例句为「先看看网络、电量和内存，再判断能不能继续，暂时不要点发送」。关闭共享后，Lite 仍会在本机判断当前网络能否启动任务。手机任务中返回的指标会进入本次 OpenAI 会话。

无默认网络或需网页登录时，输入框保留任务，恢复后手动点发送。只有网络配置但系统尚未验证时，允许用户主动尝试。已排队的续做会等 Android 验证联网。前台等候期间可点提示取消。已有的「查看当前页」保持只查看所选页面的范围，不允许新工具。固定目标任务仍按原流程先打开目标并读屏。

## 安装和开始使用

1. 打开 APK 并按 Android 安装器提示安装。使用提供 `RUN_COMMAND` 的 Termux。应用会检查权限声明和服务是否可用。Google Play 分支缺少该接口，换来源前先备份。 [手机安装与配置](docs/安装与配置.md)
2. 点击首页「配置运行环境」，按提示授权并安装。若 Termux 需要首次配置，点击「复制命令并打开 Termux」，粘贴执行一次，返回应用就会继续安装。安装页会显示依赖、下载量、校验和版本检查。安装成功后，应用会启动服务并显示下一步。若系统已停止弹出 Termux 权限请求，可点「打开 Codex Phone Lite 权限设置」。
3. 首页显示「连接 ChatGPT」时点击进入。需要时在 ChatGPT 安全设置中开启设备码登录。点击应用中的验证页按钮，检查地址为 `https://auth.openai.com/codex/device`，按 OpenAI 页面完成登录。应用的登录状态来自官方 app-server。
4. 环境已配置时，打开应用直接进入对话并连接 Codex。左上角打开会话侧栏，右上角加号开始新会话。顶部模型名称打开可用模型列表，侧栏的「运行与设置」打开运行首页。系统返回跟随已打开页面的顺序，返回到根页面后可按系统方式退出应用界面。
5. 要操作手机，点输入框左侧的手机图标，选「手机操作」并按引导启用无障碍。在「设置」或应用选择页点「允许操控所有普通应用」，一次确认后可直接说要使用哪个 App 或安排跨应用任务。想限制本次任务时，可在输入框上方选定单个应用。逐个授权入口仍可用。发送消息、删除、付款、修改账号或权限、截图以及用途不明确的点击仍需确认。
6. 任务进行时，发送箭头变为停止按钮。手机图标菜单可以暂停操控。对话页右上角的停止图标、运行首页和服务通知均可紧急停止。紧急停止会撤销工具权限和待批准动作并关闭监听，可在需要时再次手动启动。

## 对话恢复与工具状态

- 对话页逐轮显示问答、工具执行进度和待确认提示。模型选择按会话保存，服务端改用另一模型时会更新实际模型状态。
- 在对话顶部点模型名称，从当前账号返回的列表中选择。账号提供「GPT-6.1 Terra」时，可以用它执行手机任务。 [OpenAI 模型文档](https://learn.chatgpt.com/docs/models)
- 打开应用后的模型回合没有调用手机工具时，对话页会明确提示。打开应用被拒绝、超时或无法确认前台时，系统停止本次任务并指出失败步骤。工具执行记录可用来核对模型回复和实际操作。
- 手机任务在本机连接中断时保留原任务和最近的动作状态。在原会话点「检查页面并继续上次任务」，可在连好前登记或取消。Codex 会从新读到的画面判断已完成的步骤。旧线程无法恢复时，可从本地保留的任务和当前画面开始一个新线程。
- 「查看日志」中的 `CODEX_TRANSPORT_END` 记录本机传输结束类型、最后收到数据距断开的毫秒数和系统是否将 Termux 标记为停止。Termux 若提供退出结果，会另记为 `TERMUX_RUN_EXIT`。
- 在「设置」可开启「所有写操作都先确认」。开启官方 Remote 期间，手机写操作和截图也需逐次确认。
- 本机对话任务优先使用简洁读屏和当前画面的控件编号。遇到同名控件时，可按它们在画面中的位置选择。滚动时可指定某个列表。画面变化后刷新编号。具体做法见 [Buddy 操作对照](docs/Buddy操作对照.md)。
- 在 Lite「设置」点「通知与实时进度」。允许通知后，切到目标应用也能从通知栏看到打开应用、读屏、执行和待确认状态。Android 16 支持时会把进度提升到状态栏。中断会有单独提醒，点击回到对话或重连入口。
- 可用的应用来自当前 Android 空间可见的启动入口。同名不同包的应用显示各自包名。系统隔离的分身、工作资料或其他空间中的副本由 Android 管理。 [Android 应用可见性说明](https://developer.android.com/training/package-visibility/declaring)
- 会话列表对应本机 Codex 对话。0.1.4 的已保存历史会出现在列表中。线程持久化到 Termux 私有目录，重启或本地连接恢复后，同一账号可继续原线程。断线时待批准操作立即撤销，发出过的请求不会自动再发。
- 如原线程恢复失败，任务页提供「重试恢复」和「新建会话」。新建后，旧消息仍可供回看。应用内缓存最近最多 240 条消息和工具状态，总文字量上限为 35 万字符。 [官方 app-server 的线程恢复说明](https://learn.chatgpt.com/docs/app-server)

可以用手机系统截图键截取控制台。显示临时登录码、配对码或操作审批面板时，Android 会保护相应画面。

终端配置命令使用系统剪贴板传递，只包含一项设置。它启用 Termux 对已获授权应用的 RUN_COMMAND 支持。结束长期使用时，可撤销 Android 里的运行命令权限，在 Termux 配置中把 `allow-external-apps` 改为 `false` 后执行 `termux-reload-settings`，并关闭 Android 无障碍服务。在应用内执行「退出 ChatGPT」可以移除此运行环境的登录缓存。

## 官方 Remote（实验性）

设备端完成 ChatGPT 登录后，点击首页 Remote Control，启用官方连接。中继连接成功后申请临时配对码，在使用同一账户的官方 ChatGPT 中按 Remote/Connections 界面指引配对。App 分别显示 OpenAI 中继状态和配对码是否已被官方服务领取。Remote 开关默认为关闭，每次 Codex 进程重启都需要主动重新启用。使用「断开 Remote」或「停止服务」可结束当前中继连接。已配对的设备可在官方客户端的 Connections 中取消配对。

OpenAI 的正式教程以 macOS/Windows 主机开始。官方 CLI 另提供实验性 Remote 命令，代码中有前台 app-server 的连接和临时配对接口。本实现接入这些接口，荣耀设备作为主机的注册、移动客户端任务下发和网络恢复尚需实测。Remote 不可用时仍可用本地任务页。 [OpenAI Remote 教程](https://developers.openai.com/training/walkthroughs/working-on-your-phone) · [Codex CLI 命令参考](https://learn.chatgpt.com/docs/cli/reference)

## 后台、重启和更新

- 建议正常使用时允许服务通知，以便随时看到紧急停止入口。MagicOS 若关闭 Termux 或 Codex Phone Lite，在系统应用启动管理里检查它们的自启动和后台运行设置。具体系统界面随版本变化。
- 可在权限页开启开机准备。Android 允许时会重开本机 MCP，解锁并打开应用后自动恢复 Termux 和 Codex。此前主动设置的手机操控暂停会保留。
- 发生网络中断后，Codex 保留其官方重连行为。应用更新运行时 DNS 并刷新登录和 Remote 状态。涉及设备状态的任务不会被自动重放。
- 本地服务掉线后会自动重连。`TERMUX_START_DENIED BACKGROUND_RESTRICTED` 表示 Android 拒绝后台启动，回到应用即自动重试。反复掉线时可在「查看日志」点「复制运行诊断」。`PROCESS_EXIT` 附进程退出码，`BRIDGE_CONTROL_TIMEOUT` 和 `HEARTBEAT_TIMEOUT` 表示本机通信超时，`PEER_EOF` 表示桥接在报告退出原因前关闭。收到 Termux 命令回调时另记退出码和错误码。 [Android 前台服务启动限制](https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start)
- 可在「运行环境 → 版本与诊断」中检测已安装版本或从 GitHub 查询 OpenAI 官方稳定版。APK 固定运行时版本与摘要。升级通过相同签名的新 APK 进行，重新初始化可安装新运行时。旧版本目录会保留，账号数据继续位于 Termux 专用状态目录。

## 构建

发布快照不包含二进制依赖：请先按 [依赖下载与重建说明](libs/README.md) 准备 jsoup.jar 和 liblitepy.so。旧版真实测试及构建记录见公开摘要；此次源码恢复没有重新执行完整构建。需要 JDK 17 或以上、Android SDK API 36 与 Build Tools 36.0.0。构建使用 SDK 自带的 AAPT2、D8、zipalign 和 apksigner。

```powershell
pwsh -File .\build.ps1 -Sdk 'C:\Android\Sdk'
```

```bash
ANDROID_SDK_ROOT=/path/to/android/sdk bash build.sh
```

默认生成一个本地安装签名，重复构建时使用同一个构建目录即可复用签名。自有签名由 `-Keystore` 与 `PHONE_LITE_KEY_PASS` 提供。发布签名密钥应单独保存。APK 能用相同证书覆盖安装。自行生成的其他签名无法覆盖当前交付 APK。Linux 构建脚本与 Windows 使用相同工具版本。

`assets/bootstrap.sh` 是可独立在受信任 Termux 终端运行的初始化脚本，默认执行安装。应用从资源内调用它。在所需文件由可信方式传入 Termux 后，可运行 `bash bootstrap.sh` 完成安装，再回应用点击版本检测。 `assets/bridge.py` 由 APK 在启动时交给 Termux 执行。

## 文档

界面按用户提供的 Work UI 2.0 令牌和对话布局，用项目现有的原生 Android Views 实现。「设置 → 外观」可以选择跟随系统、浅色或深色。

- [MCP 工具与协议](docs/MCP.md)
- [手机安装与配置](docs/安装与配置.md)
- [安全审查与架构选型](docs/安全审查.md)
- [第三方依赖与许可证](docs/依赖和许可证.md)
- [测试报告与已知问题](docs/测试报告.md)
