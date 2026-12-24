# MCP 工具和接入

应用启动后在 `127.0.0.1` 随机端口提供 `/mcp`。官方 Codex 由监督器获得动态 URL 和 256 位随机令牌。服务器需要 `Authorization: Bearer <token>`。令牌随 APK 服务生命周期失效，监听仅限 IPv4 回环地址。APK 界面和日志不显示令牌。

应用的托管配置使用 Codex 的 `mcp_servers.phone.url` 和 `bearer_token_env_var = "PHONE_MCP_TOKEN"`。开发测试通过隔离的本机测试夹具运行，避免接触真实手机令牌。配置键出处见官方 Codex MCP 文档。 [Codex MCP](https://developers.openai.com/codex/mcp)

## 传输

- MCP 2026-07-28 支持无会话的 `server/discover`、`ping`、`tools/list` 与 `tools/call`。每条请求包含版本、方法、按需包含名称 HTTP 头，以及对应的协议元数据。方法与名称必须和请求体一致。
- 2025-03-26、2025-06-18 与 2025-11-25 用 `initialize` 协商、回传 `Mcp-Session-Id`，再发送 `notifications/initialized`。支持取消通知和 DELETE。
- POST 请求也要求 `Content-Type: application/json`。使用 `Accept: application/json, text/event-stream`。响应为 JSON。不提供长驻 SSE、资源、提示词、第三方 MCP 代理或公网 OAuth。
- 普通工具使用 `structuredContent` 返回对象，并附 JSON 文本。截图成功时，`content` 包含尺寸等 JSON 文本及标准 `type: image`、`mimeType: image/jpeg` 图像块。Codex 0.172.0 遇到 `structuredContent` 会优先使用结构化文本，因此截图成功结果只发这组内容块。
- 主机必须为精确回环地址与当前端口。拒绝携带 Origin 的浏览器请求。JSON 请求体上限 24 KiB，工具配额初始 12 次，此后每秒补 2 次。控件等待上限 5 秒，操作确认窗口 60 秒。

[MCP 2026-07-28 传输规范](https://modelcontextprotocol.io/specification/2026-07-28/basic/transports/streamable-http) · [新版发现](https://modelcontextprotocol.io/specification/2026-07-28/server/discover) · [MCP 2025-11-25 传输规范](https://modelcontextprotocol.io/specification/2025-11-25/basic/transports)

## 工具

点击、输入、滚动和返回等操作在 Android 接受后返回 `android_accepted`、`screen_change`，以及可读取时的 `observation`。其中 `screen_id`、`nodes[].index` 与 `read_screen` 的控件定位格式相同，可直接用于下一步。观察不可用时返回 `observation_error` 分类。读到新页面只表明界面结果可观察，目标是否达成仍需核对。 `open_app` 在验证目标进入前台后也可以返回 `observation`。`calculator_keys` 继续返回原有顶层页面和计算器显示字段。

| 工具 | 参数 | 结果 |
|---|---|---|
| `task_context` | 无 | 刷新本轮可用渠道与读回状态，返回授权标志，不含数据内容 |
| `task_progress` | phase 为 plan、adapt、blocked、verified，summary 最长 96 字 | 对话中的计划、调整与核对，未观察到结果时拒绝完成 |
| `read_agenda` | day_offset 从 −30 到 90，days 为 1–7 | 按手机本地日历日读取可见日程，最多 20 条 |
| `find_contact` | name 必填，最长 48 字 | 本地姓名搜索，仅显示名和是否有号码，最多五条 |
| `read_screen` | 可选 `compact` 布尔值 | 当前允许应用、窗口边界、`screen_id`、含 `index` 的可见节点和截断标记。简洁模式保留有文字或可操作的节点。识别到系统计算器时另附当前可见的 `calculator_display` |
| `screenshot` | 无 | 用户批准后获取允许截取的当前应用窗口，JPEG 长边最多 960 像素。结果附原窗口边界和编码后的图片尺寸 |
| `tap` | `x, y` | 对已验证的原生标签优先使用 Android 控件动作。其他坐标点击按设备权限决定是否请求确认，并返回手势执行及界面观测结果 |
| `tap_element` | `selector`，可选 `intent` | 唯一可见控件或同窗口可点击祖先的 Android ACTION_CLICK 结果 |
| `switch_tab` | 当前可见标签的 `label`，最多 80 字 | 实时核对原生标签栏与唯一标签，返回切换后的观察。无法验证时返回 `TAB_UNAVAILABLE` |
| `swipe` | `x1, y1, x2, y2`，可选 `duration_ms` | 可识别的纵向滚动使用 Android 控件滚动动作。审批后的手势持续时间为 100–700 毫秒 |
| `scroll` | `selector`、`direction` 为 `up` 或 `down` | 通过选定列表的原生动作向指定方向滚动一次，返回 Android 是否接受、画面是否变化。控件未暴露对应动作时返回 `SCROLL_UNAVAILABLE` |
| `calculator_keys` | `expression`，可选 `reset` 布尔值 | 在受支持的系统计算器内按可见的数字和运算键，返回 `keys_applied`、`screen_change` 和简洁页面。能识别显示值时，`calculator_display.result` 包含读到的值。表达式支持最多 32 个规范化字符、四则运算、常规小数和末尾的 `=`。`reset: true` 会先按经过识别的清除键 |
| `long_press` | `x, y` | Android 长按回调与界面变化观测 |
| `type_text` | `text`，可选 `selector` | 通过 Android ACTION_SET_TEXT 替换匹配或当前获得焦点的可编辑字段，最多 1000 字符 |
| `open_app` | `package` | 显式启动已允许的 launcher activity，并核对目标应用实际进入前台 |
| `list_apps` | 无 | 当前任务可用的启动入口和包名。开启本机总授权且未固定目标时，列出该 Android 空间可用的普通应用 |
| `inspect_device` | 必填 `topic`，七选一 | 用户开启共享后查询单项状态，范围见下文 |
| `inspect_storage` | 可选 `sort` 为 `largest`、`cache`、`least_recent`，`limit` 为 1–40 | Android 卷容量和任务范围内的应用安装时间、体积和最近使用。使用情况访问关闭时，受限指标返回 `null` |
| `inspect_folder` | 可选 `sort` 为 `largest`、`oldest` 或 `newest`，可用 `name_contains` 过滤文件名，`limit` 为 1–40 | 所选本机文件夹的相对路径、修改时间和体积。返回截断与不可读目录数量 |
| `search_files` | 可选文件名子串 `name_contains`、扩展名 `extension`、条数 `limit`（默认 25，最多 40）。续查仅传 `cursor` | 当前用户已挂载共享存储的相对路径、卷编号、大小、修改时间、格式与任务内文件引用。单次扫描预算 5.5 秒，检查 `more`、跳过及受保护数量 |
| `read_file` | 必须传当前任务的 `file_id`。可再选一个参数，文本用上次返回的 `next_offset` 作为 `offset`，PDF 用从 1 开始的 `page`，整文件哈希用 `digest=true` | UTF-8 每段最多 12 KiB，图片和 PDF 页以 JPEG 图像块提供。Office 文本预览、ZIP 条目、媒体元数据或 SHA-256。禁止传入任意路径 |
| `press_back` | 可选 `read_only_navigation` 布尔值 | Android 返回动作的受理状态与窗口变化。当前授权窗口无表单、受保护内容或弹窗时，可自动执行已明确标记的只读返回 |
| `press_home` | 可选 `read_only_navigation` 布尔值 | Android 回到桌面的受理状态与窗口变化，自动执行条件同上 |
| `get_current_app` | 无 | 当前已授权应用的包名和窗口 ID |
| `wait_for_element` | `selector`，可选 `timeout_ms` | 等待唯一可见匹配，100–5000 毫秒，默认 3000 毫秒 |

选择器至少包含一项，支持 `text`、`description`、`view_id`、`class_name`。每个字段按原值精确匹配，长度上限 180。同名匹配时加属性缩小范围。坐标使用屏幕物理像素，同时受当前应用窗口、系统边缘和其他窗口遮挡约束。截图经过缩放，需要按返回比例换算坐标。

两个盘点工具只接受关闭 Remote Control 的本机手机任务，并保留任务的应用范围。缓存已包含在应用数据中。30 天内缺少使用记录时，不能据此判断应用未使用。目录扫描通过 Android 的只读 URI 授权，最多检查 4,000 条目、10 层子目录。不会依据大小或同名判定重复，也不读取文件正文。 [Android 容量统计](https://developer.android.com/reference/android/app/usage/StorageStatsManager) · [Android 文件访问](https://developer.android.com/training/data-storage/shared/documents-files)

`tap_element` 使用 Android 原生控件动作。如果控件横跨系统栏边界，校验控件在应用内露出的区域和遮挡状态。坐标手势仍校验完整手势路径。

模型从画面选择 `intent`，可以为 `navigate`、`open_item`、`sort` 或 `change`。Lite 会用当前屏幕、原生控件动作和本机权限核对判断。申报 `change` 会请求确认。发送、删除、付款、改权限或无法核对的动作仍由手机上的人确认。

`tap_element`、`type_text` 和 `scroll` 也接受只含 `screen_id` 与 `index` 的选择器。编号取自最近一次 `read_screen`。简洁输出可能跳过部分序号。新读屏、页面变化或任务权限世代变化后，旧编号返回 `STALE_SCREEN`，重新读屏后再决定下一步。`wait_for_element` 使用原属性匹配，等待后应重新读屏取得可操作的编号。

自动执行成功时，结构化结果带有 `"approval": "automatic"`。此模式只适用于获得授权的本机任务。Android 按可见控件语义判断是否允许自动执行。受支持的系统计算器里，已识别的普通算术键可以自动执行。其他坐标点击、截图、高风险操作和用途不明确的操作由用户现场确认。开启「所有写操作都先确认」时，`calculator_keys` 整批需要一次确认。工具参数中没有跳过确认的选项。

如果计算过程返回 `STALE_SCREEN`、`CALCULATOR_KEY_UNAVAILABLE` 或 `ACTION_REJECTED`，先读取计算器里的现有输入，再决定如何继续。停下前已经执行的按键可能保留在计算器里。

在荣耀计算器中，按等号后答案可能移入算式栏。`calculator_keys` 会读取这个值，并在 `calculator_display.result_source` 标明 `formula_after_equals`。没有执行等号的普通 `read_screen` 仍按栏位返回实际文字。

常见工具错误有 `ACCESS_DISABLED`、`APP_NOT_ALLOWED`、`DEVICE_LOCKED`、`AUTH_IN_PROGRESS`、`STALE_SCREEN`、`OUTSIDE_VIEWPORT`、`OBSCURED`、`AMBIGUOUS_ELEMENT`、`USER_DENIED`、`APPROVAL_TIMEOUT`、`CLIENT_CANCELLED` 和 `RATE_LIMIT`。界面变化观测只能说明页面状态变化，操作成功与否还需对照应用页面。对发送、支付、删除等动作，先核对实际结果再继续。

## 0.2.1 按项读取

`inspect_device` 仅接收一个必填字符串 `topic`。本地手机任务、Remote 已确认关闭、设备解锁、用户已开启共享、授权与任务仍有效时才可取得数据。应用控制、聊天模式和仅查看当前页的边界保持不变。

| topic | Android 来源与 data 范围 |
|---|---|
| network | [ConnectivityManager](https://developer.android.com/develop/connectivity/network-ops/reading-network-state) 的默认网络是否存在，有网络时提供互联网能力、验证、门户与计费标志 |
| battery | [BatteryManager](https://developer.android.com/reference/android/os/BatteryManager) 的电量百分比、充电状态 |
| memory | [ActivityManager.MemoryInfo](https://developer.android.com/reference/android/app/ActivityManager.MemoryInfo) 的可用内存、总内存字节数和低内存标志 |
| storage | [StatFs](https://developer.android.com/reference/android/os/StatFs) 的 Lite 数据卷总字节数、普通应用可用字节数 |
| system | Build.VERSION 的 Android 版本和 API 等级 |
| runtime | Lite 自身的桥接、无障碍连接与暂停标志。暂停或断线时工具本身可能无法调用 |
| foreground | [AccessibilityService](https://developer.android.com/reference/android/accessibilityservice/AccessibilityService) 复用 get_current_app 的授权窗口校验，只返回包名 |

响应包含 topic、source、sampled_at_ms（Unix 毫秒）、valid_for_ms（10000）、availability 和 data。仅 available 时使用数据。permission_required、unsupported、unavailable、restricted、stale 分别表示缺少授权、不支持、暂不可读、范围受限与已过期，data 均为空值。授权在查询期间被撤销或调用越界时直接返回工具策略错误。每次调用实时采样，模型应按需查询，状态改变或过期后再查。这个工具不读取账号、网络标识符、界面文本和屏幕图像。原有其他工具分别受各自的范围和授权限制。
