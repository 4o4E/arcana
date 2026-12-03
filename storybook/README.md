# Arcana 场景故事书

场景以 [`scenes.json`](scenes.json) 为准。每张卡有固定 ID 和版本、起始状态、真实玩家动作与预期结算；更改起始条件、关键动作或机位时增加场景版本。没有实机录像的卡会明确显示「未发布录像」。

```sh
python storybook/site.py --output storybook/build/catalog
```

打开输出的 `index.html` 即可浏览目录。处理录像的机器另需 FFmpeg。

## 录制入口与产物契约

GitHub 的普通 CI 构建客户端／专服并运行对波规则检查。自动**实机录制**需另配可启动 Minecraft 图形客户端的隔离运行机，工具不随正式发行。推荐先验证 `duel-release`：Blockpilot 在玩家端直接录制带 HUD 的第一人称 MP4；同局第三人称从旁观客户端直录或经 NeoReplayMod 导出。Replay 必须实测能保存 Arcana 的光束和追击，不能把纯人物回放标成已通过。未部署自动游戏录制步骤。

录制任务把通过后的双视角 MP4 和结果上传为常规 Actions artifact `storybook-media`。只应使用无真实账号和生产存档的测试环境。上传目录如下：

```text
run.json
duel-release/first-person.mp4
duel-release/third-person.mp4
```

`run.json` 的 `commit` 是本次 Actions run 的完整提交号；`scenes` 以场景 ID 为键，每项包含 `revision`（场景版本）、`passed`（实测结论）、`result`（实际观察结果）及 `thirdPerson`（`observer` 或 `replay`）。两个 MP4 必须来自同一局，剪辑用同一事件窗口开始，单个文件最多 24 MiB。缺视角、未通过或版本不匹配时拒绝发布。`site.py` 从 MP4 的开头生成最多 6 秒的循环 GIF，并附完整 MP4；原始回放、日志和其他录像不跟着发布。

## 发布到 GitHub Pages

在 `main` 手动运行 [Publish scene catalog](../.github/workflows/storybook.yml)。不填 run ID 时发布纯目录；有录像时可分别填已批准基线和本次对照的 run ID。发布前先在 Actions 检查素材；选择意味着允许公开，没有自动批准。发布任务只接受本仓库 `main` 上成功的运行，核对录像提交号和场景版本。每次部署发布一份完整站点：要保留上一次的基线，重新选择该基线，不能只填新的对照。需要长期保留的基线应在 Actions 临时产物到期前另行存档。

普通 Actions artifact 是有访问限制和到期时间的下载包，**不是网页的媒体地址**。Pages 工作流下载选定的录像，生成静态目录并打包为 Pages artifact，再部署；页面相对引用部署目录内的 GIF/MP4，不依赖 Actions 下载链接。Pages 面向公众，不发布未经审阅的 PR 或历史素材。
