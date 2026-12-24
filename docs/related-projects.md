# Related projects / 相关项目

Research references for Codex Phone Lite (reviewed 2026-12-24). The first three were considered during the original design exploration on 2026-11-26; Skyphone was a later research reference on 2026-12-23.

这些是 Codex Phone Lite 的研究参照，不代表本仓库实现了这些项目的全部功能，也不代表本仓库直接复用了第三方源码。原始源码恢复快照的校验清单保持不变；本页是之后新增的独立研究文档。

| Project / 项目 | Release as of 2026-12-24 / 当时最新版本 | Relevance / 参考价值 |
| --- | --- | --- |
| [Buddy Android](https://github.com/ghorbelhamdi/buddy-android) | [v3.0.0](https://github.com/ghorbelhamdi/buddy-android/releases/tag/v3.0.0), 2026-12-23 | Primary design inspiration: local MCP, accessibility-based device interaction, running agents in an on-device Linux environment, scoped approvals and task progress. Recent releases add multi-agent workflows, optional offline models and alternative Android editions. |
| [Mobile Codex](https://github.com/nokryong/mobile-codex) | [v0.6.6](https://github.com/nokryong/mobile-codex/releases/tag/v0.6.6), 2026-12-22 | Independent Android Codex client with bundled development tools, Live voice, project/file tools, Git review and additional agent collaboration. A useful UX and connection-reliability reference. |
| [codex-termux](https://github.com/wmdhs12138/codex-termux) | [v0.180.0](https://github.com/wmdhs12138/codex-termux/releases/tag/v0.180.0), 2026-12-23 | Native Android/Termux Codex CLI builds without PRoot. Relevant to runtime compatibility and upstream version maintenance; not a complete phone-control agent. |
| [Skyphone](https://github.com/qybaihe/skyphone) | [v0.3.1](https://github.com/qybaihe/skyphone/releases/tag/v0.3.1), 2026-12-23 | Later reference for real-time screen observation, Android input, session reconnection and an independent mobile client. Service access and account compatibility depend on the upstream provider; not a guaranteed substitute for official features. |

## What is worth studying / 值得研究的方向

- **Buddy Android**: the broadest mobile-agent reference, particularly action approval, progress visibility, task coordination and background operation. Its authors also describe on-device model inference in [v2.9.0](https://github.com/ghorbelhamdi/buddy-android/releases/tag/v2.9.0). These are third-party features and author-reported tests, not validation of Codex Phone Lite.
- **Mobile Codex**: conversation continuity, project tools, real-time voice and error reporting. Recent releases explicitly distinguish network and sign-in failures; original device-specific failures were not always reproduced.
- **codex-termux**: reducing the runtime dependency on a Linux compatibility layer. Native CLI builds still have Android-specific limitations, including the absence of the usual desktop filesystem sandbox. Read the upstream project documentation before evaluating it.
- **Skyphone**: a separate approach to responsive device interaction. The v0.3.1 release describes reconnect improvements verified by its project tests and CI, while inviting further real-device feedback.

## Scope / 边界

This repository is an independent, experimental Android agent research prototype; see its [README](../README.md) and existing test documentation for its actual implementation and verification scope. External links are references, not endorsements, security audits or compatibility guarantees. The listed release status is a dated observation. Do not assume upstream capabilities exist here or that their performance transfers to this application.

引用外部项目仅用于研究比较。任何未来的源码复用或依赖新增都需要独立评估兼容性、安全性和相应许可证，并保留必要的版权声明。本页不新增第三方依赖或实现，不改变既有源码的许可状态。
