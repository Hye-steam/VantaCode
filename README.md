<p align="center">
  <img src="docs/icon.png" width="112" alt="VantaCode" />
  <h1 align="center">VantaCode</h1>
  <p align="center">
    Android 上的通用 AI Coding Agent · Linux 开发环境 · 插件与技能市场
    <br />
    <a href="README.md">中文</a> · <a href="README.en.md">English</a>
  </p>
</p>

<p align="center">
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-GPL--3.0-blue.svg" alt="License GPL-3.0" /></a>
  <img src="https://img.shields.io/badge/Platform-Android-green.svg" alt="Android Platform" />
  <a href="https://github.com/Hye-steam/VantaCode/releases"><img src="https://img.shields.io/github/v/release/Hye-steam/VantaCode?display_name=tag&include_prereleases" alt="Latest Release" /></a>
</p>

> **本项目是 [AiCode](https://github.com/jieapi/AiCode) 的修改分支**，遵循 GPL-3.0 协议分发。
> 主要改动：更名为 VantaCode 并将包名改为 `com.vantacode`，可与原版共存；内置 VantaCode 供应商，开箱有免费模型可用；新增插件系统与插件市场、在线技能市场、多代理团队协作、定时任务、手机控制、桌宠与动态壁纸等扩展能力。
> 原始版权归 jieapi 与 AiCode 贡献者所有。

## 开源协议合规声明

我们发现某闭源商业应用大量使用了 VantaCode 的代码与静态资源，甚至保留了本项目的类名等标识，却未遵守开源协议；其开发者同时声称从未听说过 VantaCode。

**VantaCode 允许在 [GPL-3.0](LICENSE) 条款下商用。** 我们反对的不是商业化，而是以闭源形式分发衍生作品、却不履行保留版权与协议声明、以 GPL-3.0 授权衍生作品、提供对应源代码等义务。开源不等于放弃版权，请尊重协议与开源开发者的劳动。

<p align="center">
  <table>
    <tr>
      <td align="center"><img src="docs/screenshots/chat-light.jpg" alt="VantaCode 浅色主题对话页 - 新会话、模型选择与语音输入" width="270"/></td>
      <td align="center"><img src="docs/screenshots/chat-dark.jpg" alt="VantaCode 深色主题对话页 - 动态背景" width="270"/></td>
    </tr>
    <tr>
      <td align="center">对话 · 浅色</td>
      <td align="center">对话 · 深色</td>
    </tr>
    <tr>
      <td align="center"><img src="docs/screenshots/plugins.jpg" alt="VantaCode 插件管理页 - 已安装插件与官方/非官方标识" width="270"/></td>
      <td align="center"><img src="docs/screenshots/skill-market.jpg" alt="VantaCode 技能市场 - 可搜索的技能列表，按星数排序" width="270"/></td>
    </tr>
    <tr>
      <td align="center">插件 · 管理器</td>
      <td align="center">技能市场</td>
    </tr>
    <tr>
      <td align="center"><img src="docs/screenshots/teams.jpg" alt="VantaCode 团队页 - 把多个子代理编成一个团队，多视角群聊" width="270"/></td>
      <td align="center"><img src="docs/screenshots/scheduled-tasks.jpg" alt="VantaCode 定时任务 - 让 AI 在后台按周期自主执行" width="270"/></td>
    </tr>
    <tr>
      <td align="center">团队 · 多代理</td>
      <td align="center">定时任务</td>
    </tr>
  </table>
</p>

---

## 概览

VantaCode 是运行在 Android 上的通用 AI 编程 Agent，把完整的 Linux 开发环境装进口袋：内置 Alpine Linux 容器与终端，AI 可以读写文件、执行 shell 命令、跑构建工具，写代码、调试、构建全在手机上完成；也可以把远程 SSH 服务器作为执行后端，让手机变成远程项目的移动工作站。

无需预先折腾环境：装好 App 就能开始写代码，不用电脑、不用自己搭环境。VantaCode 内置 VantaCode 供应商（vanta.loc.cc），开箱有免费模型可用；同时不绑定任何厂商，支持 OpenAI / Anthropic / Gemini 协议与自定义供应商，想换自己的模型、Key、接口地址随时在「AI 供应商」里配置。

## 与原版 AiCode 的区别

核心的 Agent、终端容器、编辑器、Git、MCP 等能力与原版同源。在此基础上，VantaCode 增加了这些扩展（对比双方当前最新版，原版 v1.14.1-rc3 / VantaCode v5.9.85）：

- **开箱有免费模型可用**：原版不内置模型，必须自己配供应商和 Key 才能用；VantaCode 内置 VantaCode 供应商（vanta.loc.cc），打开就有免费模型可以直接使用，先用起来再说，想换自己的供应商随时换
- **更成熟的插件生态**：原版插件系统尚在预览阶段；VantaCode 有自有插件商店（60+ 插件，每小时同步上游商店），插件可注册成 AI 供应商、提供原生面板与工具、挂载 hooks，网关、桌宠、工具类插件装完即用
- **在线技能市场**：搜索安装社区技能（SKILL.md），三级容错拉取，装完 agent 按需加载
- **多代理团队**：原版只有子代理并行；VantaCode 可把多个子代理编成团队群聊协作，任务分派与执行委托
- **定时任务**：让 agent 按周期在后台自主执行提示词，并记录每次结果
- **手机控制**：AI 驱动的点击、滑动、输入、截图自动化
- **开放 Root 权限**：原版没有 Root 权限；VantaCode 在 Root 过的设备上，AI 可获得 Root 权限执行系统级操作，不止于应用沙盒内
- **Responses 协议支持**：供应商可切换 Responses 协议直连只提供该协议的中转站
- **语音输入**：系统语音识别口述输入，无网络往返、无额外费用
- **桌宠与动态壁纸**：可交互的桌面伙伴、GIF/MP4 动态背景
- 包名独立（`com.vantacode`），可与原版 AiCode 同时安装

## 功能

### AI Agent

- **AI Agent**：内置文件读写编辑、shell 执行、后台终端、代码与网页搜索、图片识别、待办清单等工具；流式输出、Markdown 实时渲染、上下文自动压缩
- **内置浏览器**：多标签 WebView 浏览器，AI 可驱动导航、点击、填表、截图完成网页任务；支持夜间模式与本地文件预览
- **并行子代理**：派生独立上下文的子代理在后台调研、审查、对比方案，不阻塞当前对话；内置只读 Explore 子代理，也可自定义模型、工具集与提示词
- **三种运行模式**：BUILD 正常开发、PLAN 只读规划（工具层拦截写入）、AUTO 全部自动批准，按你信任的范围选
- **检查点与撤销**：agent 改代码前自动快照，一键回滚代码、对话或两者
- **技能与长期记忆**：全局/项目级技能与长期记忆，跨会话复用经验与项目约定
- **MCP 协议**：连接本地（stdio）或远程（HTTP）MCP 服务器，动态扩展 AI 工具能力
- **插件系统**：从插件商店或本地 zip 安装插件，一次带来技能、子代理、AI 工具、MCP 服务器、OpenAI 兼容供应商、设置页与侧栏/顶栏入口、运行 hooks 等能力，统一启停与卸载；插件在容器子进程中运行，不进入 App 主进程
- **工具权限与自定义提示词**：逐工具授权规则；系统提示词可覆盖且升级不丢失

### 模型与供应商

- **内置供应商、不锁厂商**：内置 VantaCode 供应商（vanta.loc.cc）开箱可用；也可自配模型、Key 与接口，不绑定任何厂商
- **协议支持**：兼容 OpenAI / Anthropic / Gemini 协议，含 Responses，预置多家官方供应商并支持自定义；模型列表与价格可自定义
- **多 Key 轮换**：同一供应商可配多个 Key，顺序或轮询切换；推理强度可调
- **模型测试按模态选端点**：测试模型时按对话 / 图片 / 视频 / 语音模态选择对应端点，并解析模型声明的 `supported_endpoint_types`

### 开发环境

- **内置终端与容器**：基于 Termux 与 PRoot 的本地 Linux 容器，内置 Alpine 镜像；支持自定义 rootfs 镜像与宿主目录挂载；多标签终端可后台保活
- **远程 SSH 模式**：以远程 SSH 服务器为执行后端，命令、文件、终端都作用于远程项目
- **Shizuku 后端**：配合 Shizuku，AI 可在宿主 Android 系统执行 shell 与 adb 命令，调试或操作其他设备（每次需批准）
- **文件树与代码编辑器**：缩进文件树打开全屏编辑器，主流语言语法高亮与 Markdown 预览；AI 回复中的 `file:line` 链接直达对应行，本地与远程 SSH 工作区均可
- **Git 集成**：可视化管理状态、分支、提交历史、diff 与标签，支持暂存/丢弃改动、sign-off 与凭据
- **工作区同步**：SFTP / FTP 同步，内置 FTP 服务器方便桌面端管理文件

### 体验

- **平板与大屏**：布局随窗口宽度自适应，宽屏常驻侧边栏、代码或终端与对话并排，窄屏自动单栏
- **Token 统计**：按供应商、模型、会话统计用量与费用估算，可下钻到单次调用
- **定时任务**：给 agent 一段提示词和周期，它在后台无人值守运行并记录结果
- **语音输入**：用系统语音识别口述输入，无网络往返、无额外费用，实时显示识别结果
- **外观与语言**：浅色/深色主题、预设配色、Material You 取色、自定义背景图，中英文双语界面
- **网络代理**：全局代理与单供应商代理可分别配置
- **备份与恢复**：加密导出/导入供应商配置、凭据、对话历史与工作区文件

## 快速开始

| 项目 | 说明 |
|------|------|
| 系统要求 | Android 8.0+（API 26），arm64-v8a / x86_64 |
| 下载 | [GitHub Releases](https://github.com/Hye-steam/VantaCode/releases/latest) 或[官网下载中心](https://hye-steam.github.io/VantaCode/) |
| 上手 | 内置 VantaCode 供应商开箱可用（想换自己的模型：设置 → AI 供应商添加）→ 容器与镜像选择本地或 SSH → 新建会话开始对话 |
| 更新日志 | [Releases](https://github.com/Hye-steam/VantaCode/releases)（全部版本与说明） |

## Star

如果 VantaCode 对你有帮助，欢迎点一个 [Star](https://github.com/Hye-steam/VantaCode)，让更多开发者发现这个项目。

## Star History

<a href="https://www.star-history.com/?repos=Hye-steam%2FVantaCode&type=date&legend=top-left">
 <picture>
   <source media="(prefers-color-scheme: dark)" srcset="https://api.star-history.com/chart?repos=Hye-steam/VantaCode&type=date&theme=dark&legend=top-left" />
   <source media="(prefers-color-scheme: light)" srcset="https://api.star-history.com/chart?repos=Hye-steam/VantaCode&type=date&legend=top-left" />
   <img alt="Star History Chart" src="https://api.star-history.com/chart?repos=Hye-steam/VantaCode&type=date&legend=top-left" />
 </picture>
</a>

## 反馈与贡献

- **QQ 群**：1094669183，交流使用技巧与反馈问题
- **Bug 反馈**：在 [Issues](https://github.com/Hye-steam/VantaCode/issues) 提交，附复现步骤、设备型号与系统版本
- **功能建议**：在 [Issues](https://github.com/Hye-steam/VantaCode/issues) 讨论你的想法
- **参与贡献**：提交 [Pull Request](https://github.com/Hye-steam/VantaCode/pulls)

## 社区

本项目在 [LINUX DO](https://linux.do) 社区分享推广，感谢社区佬友的支持与反馈。

## 致谢

- [AiCode](https://github.com/jieapi/AiCode)：本项目的上游原版，核心能力来自于此
- [OpenCode](https://github.com/anomalyco/opencode)：终端 AI 编程工具，本项目的核心灵感来源
- [Termux](https://github.com/termux/termux-app)：Android 终端模拟器，提供终端组件与 PRoot 方案
- [Kelivo](https://github.com/Chevey339/kelivo)：跨平台 LLM 聊天客户端，AI 对话 UI 设计参考

## 免责声明

VantaCode 按「现状」提供，仅供学习、研究与合法软件开发使用。严禁将其用于任何违法或侵权目的，包括但不限于未授权访问、破解或逆向他人软件与系统、规避技术保护措施、窃取或泄露他人数据、传播恶意代码。

使用本软件的风险与责任由使用者自行承担。作者与贡献者不对因使用或无法使用本软件造成的任何损失、以及你使用本软件实施的任何行为及其后果负责。

如不同意本声明，请立即停止使用并卸载本软件。

## License

本项目遵循 [GPL-3.0](LICENSE) 协议。
