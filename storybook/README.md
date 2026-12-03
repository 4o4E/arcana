# Arcana 场景故事书

场景对照表以 [`scenes.json`](scenes.json) 为准。每行记录 Paper 的规则与已有证据，以及 Fabric 的复现步骤和各次录制的实际结算。两种视角在同一格直接展示，缺片标注缺失。修改起始条件、关键动作或机位时增加场景版本；旧录制继续显示，并标注与当前场景版本不同。

```sh
python storybook/site.py --output storybook/build/catalog
```

打开输出的 `index.html` 浏览。法术对照表从 [Paper 行为基线](../BEHAVIOR.md) 和 [Fabric 法术目录](../arcana-fabric/src/main/resources/arcana/spells.json) 读取。Paper 图标来自 Arcana Resources 1.13.3，Fabric 图标直接取当前法术书资源；图标不是施法实录。`main` 的场景、基线和法术资源变更，或成功发版，会触发 [Publish scene catalog](../.github/workflows/storybook.yml)，也可手动重建。Pages 发布包只含静态页面和图标，不含录像或游戏包。

## 录像与保留

- 正式项目为 Minecraft 26.3 / Fabric。录制需要图形运行机；第一人称保留实际 HUD，第三人称用同局独立机位，或使用实测能还原 Arcana 光束和 QTE 结算的 Replay。录像由本地实际运行采集；Pages 的 CI 只发布页面，不录制游戏。
- 审核过的 MP4 和循环 WebP 作为对应版本的 GitHub Release 附件发布，页面从 [`catalog.json`](catalog.json) 中的公开 HTTPS 地址加载。原始帧、录像和存档不进 Git；录像不用普通 Actions Artifact。
- Paper 0.3.13 基线一直展示。Fabric 中，大版本用 `milestone: true` 保留，普通版本只列最近 3 个；可勾选任意已保留版本同时对比。超出范围的版本不进入页面，但 GitHub Release 附件不会自动删除。

索引每条记录含 `version`、`commit`（完整 SHA）、`milestone` 和 `scenes`。`scenes` 以场景 ID 为键，记录 `revision`、`result`、`thirdPerson`（`observer` 或 `replay`），以及 `first-person`、`third-person` 两个对象各自的 `mp4` 和 `preview` 地址。短循环推荐 WebP；两个视角取同一局，剪到同一事件窗口。没录过的版本不拿其他版本代替。

## 容量预算

按 4 张场景 × 双视角，每条保留 6 秒、960×540 / 24 fps H.264（2–4 Mbit/s 预算）加一份 480 px 的循环 WebP：**约 13–26 MB / 版本**。最近 3 个小版本约 **39–78 MB**，每增加一个大版本另加 **13–26 MB**。旧实拍样本转码测得单条 1.4–2.7 秒 MP4 为 141–186 KiB、WebP 为 37–125 KiB；这不是 Fabric 原片大小，预算留有余量。如果双视角对波从 6 秒片段改为 30 秒整局，每个版本再预留约 **12–24 MB**。原始 Replay 和无损帧不计入此预算。
