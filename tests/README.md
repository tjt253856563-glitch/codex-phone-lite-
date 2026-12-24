# 重跑测试

## 0.5.1 模型与连接

真机验收使用正式 APK 的对话菜单和内置日志，不安装测试 APK。检查项目见 docs/测试报告.md。桌面运行 node tests/check-mcp.cjs。专用可丢弃设备脚本新增 -PickerOnly，包含测试夹具和模型选择流程，不应用于真机。本次该脚本未跑通，测试选择器修订后未复跑。

## 0.4.0 全盘文件直读

仅在名为 Lite040 的可丢弃 API 36 模拟器上使用，Termux 已初始化并签退。按下文构建安装生产与 QA APK。运行 `./tests/android/check-release.ps1 -Sdk $env:ANDROID_SDK_ROOT -Emulator emulator-5686 -FilesOnly`。测试在模拟器上用 appops 启用所有文件访问，在 Download/Lite040QA 和 Documents/Lite040QA 下创建虚构样本，通过真实聊天入口和官方 app-server 验证。结束恢复测试机 appops 默认值。例程不供个人设备使用。


## 0.3.0 自主任务

在可丢弃的 API 36 专用模拟器副本使用下方构建流程。QA APK 另含 SeedData，只在测试机写入虚构联系人与本地日程。测试会调整该模拟器的权限与无障碍状态。先构建并安装两个同签名 APK，准备已初始化并签退的 Termux，执行以下命令。

```powershell
./tests/android/check-release.ps1 -Sdk $env:ANDROID_SDK_ROOT -Emulator emulator-5684 -AutonomousOnly
```

覆盖 model-direct、model-chain、model-risk。生产 APK 没有日历或联系人写权限，测试 APK 不作交付。


## 0.2.1 专项验收

用下方两个构建命令生成同签名 APK 并装入专用、有 Termux 且已签退的 Android 16 测试模拟器副本。仅在可丢弃的测试机运行，会开关测试网络和测试权限。用实际模拟器序号替换示例值。

```powershell
./tests/android/check-release.ps1 -Sdk $env:ANDROID_SDK_ROOT -Emulator emulator-5682 -StateOnly
```

日志写入 build/release-test。模型响应由本地 Node 夹具提供。系统状态在真实模拟器读取，不支持和过期由测试注入。

## 历史回归

发布回归把安装引导、官方 app-server、系统返回、读屏、标签、存储、任务通知、授权、跨应用、附件及断连续做串起来。先按下方说明构建两个同签名 APK，在专用 Android 16 模拟器安装，完成 Termux 初始化并保持退出 ChatGPT 的状态。脚本会调整该模拟器的无障碍服务和通知权限。每个场景输出一份日志。

```powershell
./tests/android/check-release.ps1 -Sdk $env:ANDROID_SDK_ROOT -Emulator emulator-5554
```

设备码签发需要测试网络访问 OpenAI。脚本会保留该项的阻塞记录。干净安装、个人账户登录、MagicOS 后台实测和 Remote 实际配对应另行记录。

桌面 MCP 互操作需要 Node.js 20+、JDK 17+、官方 Codex CLI 和仅用于测试的 org.json JVM 库。指定隔离测试用 Codex 可设置 `PHONE_LITE_CODEX`。启用设备码测试会向 OpenAI 请求一个短时设备码并取消。

```powershell
$env:PHONE_LITE_JSON_JAR = 'C:\deps\json-20250517.jar'
$env:PHONE_LITE_TEST_DEVICE_AUTH = '1'
node tests/check-mcp.cjs
```

Linux 进程监督测试使用 Python 标准库。

```bash
python3 tests/check-bridge.py
bash -n assets/bootstrap.sh
```

Android 16 手势测试使用独立模拟器。先用自己的本地测试签名构建 APK，然后用同一个构建目录签署测试夹具。在测试模拟器内安装两者，经 Android 的系统设置启用 Codex Phone Lite 无障碍服务。打开首页，运行仪器脚本。测试临时设置该模拟器的白名单并在最后让测试中的无障碍服务解除绑定。普通手机使用走项目 README 的安装步骤。

```powershell
./build.ps1 -Sdk $env:ANDROID_SDK_ROOT
./tests/android/build-qa.ps1 -Sdk $env:ANDROID_SDK_ROOT
adb -s <test-emulator> install -r build/Codex-Phone-Lite.apk
adb -s <test-emulator> install -r tests/android/qa.apk
adb -s <test-emulator> shell am start -W -n app.codexphonelite/.MainActivity
adb -s <test-emulator> shell am instrument -w --no-restart app.codexphonelite.qa/app.codexphonelite.EmulatorSmoke
```

仪器测试从同签名的测试包触发生产无障碍实现，并通过测试输入事件操作真实审批控件。设备侧测试结果和桌面 MCP 互操作分别记录。

在已初始化、未登录的 Android 16 模拟器启用无障碍并重新启动测试目标，运行以下命令验证默认审批策略。测试经官方 app-server 调用生产 MCP，核实目标真正进入前台、导航按钮和草稿内容实际变化、滚动移动页面，以及发送和删除仍显示审批。常规手势和完整模型流程夹具继续覆盖「所有写操作都先确认」。

```powershell
adb -s <test-emulator> shell am force-stop app.codexphonelite.qa
adb -s <test-emulator> shell am instrument -w --no-restart -e phone_lite_qa auto-risk app.codexphonelite.qa/app.codexphonelite.EmulatorSmoke
```

将仪器参数 `auto-risk` 换成 `screen-tools` 可验证简洁读屏、同名控件编号、旧编号拒绝、带审批的编号操作和原生滚动。测试输出报告同一页面完整和简洁结果的 UTF-8 字节数，测试指标为 JSON 大小。

可在同一模拟器完成 Termux 初始化并从应用启动 Codex，再在无障碍关闭时运行 `am instrument` 的相同命令，额外加上 `-e phone_lite_qa runtime`。此模式验证生产 Android 服务、Termux 中的官方 app-server 和本地 MCP 的实际往返，并申请和取消一个短时设备码。测试不会登录账户，也不会显示设备码。

在已经初始化 Termux 的测试模拟器上，运行下面的命令复测从 Termux 返回后自动安装、应用搜索与授权、任务草稿、任务启动阶段中止、紧急停止和原生截图。此模式重新启动应用进程、清除其前台任务，并使用测试用的临时码验证 Android 截图保护。测试账户状态仅存在于夹具的进程内，任务会在向模型提交之前中止。

```powershell
adb -s <test-emulator> shell am instrument -w -e phone_lite_qa ui app.codexphonelite.qa/app.codexphonelite.EmulatorSmoke
```

对话回归使用已初始化的 Termux 和签退的测试账号状态。测试会保留真实本地链路至少 70 秒，断开后通过实际 app-server 恢复同一线程。工具事件、回复和模型改用事件由夹具发出，测试不提交模型请求。

```powershell
adb -s <test-emulator> shell am instrument -w -e phone_lite_qa chat app.codexphonelite.qa/app.codexphonelite.EmulatorSmoke
```

会话选择、真实模型列表和设备工具测试使用已初始化但未登录的独立模拟器，开启无障碍。先启动首页，然后运行下面的模式。

```powershell
adb -s <test-emulator> shell am instrument -w --no-restart -e phone_lite_qa work app.codexphonelite.qa/app.codexphonelite.EmulatorSmoke
```

完整任务回归以仅声明 INFO 启动入口的独立测试应用为目标。先在电脑的终端运行脚本化 Responses 夹具。它仅监听回环，测试中不配置真实账号或密钥。使用 Codex 的 `gpt-6.2-sol` 模型元数据与 Responses Lite 格式，核对首个模型请求收到实际读屏及直接可用的手机工具。实际 app-server、MCP、Android 窗口、确认和点击均经过生产路径。回归还覆盖读回结果、模型只回复文字，以及拒绝打开应用后终止任务。

```powershell
node tests/phone-work-model.cjs 43175
```

在另一终端运行以下命令。若上次运行留下「QA clicked」，先结束上一次模拟器测试并重启夹具 App。完成后移除端口映射并停止 Node 脚本。ADB 用于自动化测试，手机安装后从应用界面操作。

```powershell
adb -s <test-emulator> shell am force-stop app.codexphonelite.qa
adb -s <test-emulator> shell am start -W -n app.codexphonelite/.MainActivity
adb -s <test-emulator> reverse tcp:43175 tcp:43175
adb -s <test-emulator> shell am instrument -w --no-restart -e phone_lite_qa model-work -e phone_lite_model_port 43175 app.codexphonelite.qa/app.codexphonelite.EmulatorSmoke
adb -s <test-emulator> reverse --remove tcp:43175
```

要验证模型发起的低风险动作，将 Node 命令改为 `node tests/phone-work-model.cjs 43175 risk`，仪器模式改为 `model-risk`。这组测试会自动打开目标并填写草稿，在发送时弹出确认。拒绝后检查草稿仍在，模型读回实际页面，对话时间线上标明自动执行的工具。

断连续做回归可用 `node tests/phone-work-model.cjs 43175 recovery` 启动同一回环夹具，把仪器参数 `-e phone_lite_qa model-work` 换为 `-e phone_lite_qa model-recovery`。验收会输入测试文字、等待不存在的控件、保持真实连接 65 秒，再主动断开本机套接字。恢复后，夹具验证相同线程、当前输入框和无重复写入。测试不向真实账户发送消息。

荣耀 GT Pro 的真机计算器夹具使用 `-e phone_lite_qa honor-calculator`。安装同签名的测试组件后，保持手机解锁、Lite 已登录且无障碍已经开启，用明确的设备序列号运行仪器命令。夹具在新对话里提交无副作用的计算请求，不更改严格确认选项。它在计算器前台保持同一连接 65 秒，之后在一个单独的计算任务里主动关闭 Lite 的本地套接字，再通过原对话执行继续。`honor-display` 仅在指定系统计算器前台时比较两份无障碍树中指定字段是否可见。真机验证结束后可以卸载测试组件。

`honor-other-apps` 用真实 app-server 的 `mcpServer/tool/call` 验证荣耀系统时钟与当前 Android 空间中的 Muse。为每个可打开入口核对前台包名，在同一个本地连接上每 20 秒读屏一次，共六次。屏幕数据只在测试进程中使用。`honor-clock-navigation` 通过当前可见的准确标签切换时钟页面，并单独通过正式对话执行时钟只读任务。等待只读控件时关闭本地监督套接字，恢复后在原线程中继续。无需启动闹钟或计时器。

`honor-long-task` 在荣耀真机的同一个正式对话里每分钟提交一轮，共七轮。模型每轮用已授权的系统计算器计算并读回不同算式。如果手机已开启所有普通应用授权，模型每轮还会打开时钟并读屏。如果手机仅允许固定目标，时钟部分由本机 QA 通过生产 app-server 和 MCP 执行，模型负责计算器部分。夹具核对真实显示、每轮恰好一次计算、原线程 ID 和原本机连接。运行时应让手机保持解锁，并记录是否接入 USB。

`model-work` 在 Android 16 模拟器中验证完成提示，测试前令模拟器允许 Lite 通知。它点击「留在当前应用」和「返回 Codex」，调用完成通知内的 PendingIntent，并检查只回复文字时没有完成提示。

`model-work` 同时读取模拟器振动服务的记录，检查待确认、完成、重复刷新和关闭轻振开关。`model-recovery` 在断开本机连接后检查中断只触发一次轻振。

0.1.12 的断续回归还需要在测试模拟器上允许 Lite 发送通知。它验证停留在目标应用时查看通知、切到同包的另一个 Activity 后继续读屏、模拟断连后收到提醒。对全新 Lite 服务进程使用 `am instrument -w -e phone_lite_qa notice-restart app.codexphonelite.qa/app.codexphonelite.EmulatorSmoke`，验证进程重启时处理遗留任务标记，无需运行模型夹具。

一次授权回归使用 `node tests/phone-work-model.cjs 43175 all-apps` 及仪器模式 `-e phone_lite_qa model-all`。在没有逐个授权的情况下经真实 UI 完成一次确认，实际模型回合打开测试应用和 AOSP 时钟 `com.android.deskclock`，并验证 Remote、受保护包、撤销待确认操作及恢复逐个授权。

自动连接与返回回归在已初始化、未登录的独立 Android 16 模拟器进行。用 `-e phone_lite_qa auto-nav` 发送真实系统返回键，验证冷启动、页面返回、Activity 重建、后台断开和接通、明确停止、开机预备和暂停状态。启用模拟器的手势导航后换用 `-e phone_lite_qa auto-nav-gesture`，通过系统边缘手势重复同一验收。测试前结束模拟器中的旧版 Lite 进程，保留 Termux 环境和系统授权。
