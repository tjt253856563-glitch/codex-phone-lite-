# Buddy Android 操作对照

审查对象为 Buddy 默认分支提交 `df177d666c49cd1e508b36ac35655420db878870`。核对了 `Tools.java` 的读屏、控件选择和滚动，`Guard.java` 的授权规则，以及 `Background.java` 的隐藏屏幕启动。场景是荣耀 GT Pro 上的单目标手机任务。

| 能力 | Buddy 的实现 | Phone Lite 的选择 |
|---|---|---|
| 简洁读屏 | `readScreen` 和 `walk` 保留文字及有用动作，为节点加编号，并报告遮挡 | 0.1.11 在任务开头用简洁结构化读屏。工具按当前画面编号选中具体控件。 |
| 点同名控件 | `tap` 能查上次读屏缓存节点，也支持坐标。批准后重新核对目标 | Lite 绑定最近读取的窗口、权限世代、页面内容和节点身份。变化后重新读屏。 |
| 滚动指定列表 | `scroll` 按列表位置计算手势，也能按屏幕中部滚动 | Lite 指定有原生滚动能力的控件，由 Android 执行单次纵向滚动，避免横向划到消息或卡片。 |
| 一次寻找或收集多屏内容 | `find` 和 `collect` 连续滚动，匹配目标或收集新的文字 | 可借鉴有上限、可中止的逐屏查找，用于长列表。目前由 Codex 每次滚动后读取并判断。 |
| 重复动作止损 | 运行计数记录同类重复操作，达到限制时给模型反馈 | Lite 具备操作限流和明确的列表边界错误。按画面变化识别空转仍有改进空间。 |
| 边用手机边让 Agent 操作其他屏幕 | `Background` 通过无线调试让 shell 权限的助手创建隐藏屏幕 | Lite 的使用约束是免无线调试。实际操作仍在手机前台授权窗口进行。 |
| 批量操作及例程 | Buddy 在工具层可运行多步任务并记录可重用流程 | 当前优先确保单步定位、审批和断连续做可靠。多步执行可在相同单步校验机制上评估。 |

[Buddy Tools.java](https://github.com/ghorbelhamdi/buddy-android/blob/df177d666c49cd1e508b36ac35655420db878870/app/src/main/java/app/buddy/assistant/Tools.java) · [Buddy Guard.java](https://github.com/ghorbelhamdi/buddy-android/blob/df177d666c49cd1e508b36ac35655420db878870/app/src/main/java/app/buddy/assistant/Guard.java) · [Buddy Background.java](https://github.com/ghorbelhamdi/buddy-android/blob/df177d666c49cd1e508b36ac35655420db878870/app/src/main/java/app/buddy/assistant/Background.java)
