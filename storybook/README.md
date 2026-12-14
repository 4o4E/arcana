# Arcana 玩法实录

目录可按中文、英文和资源 ID 搜索。动物及植物条目使用 `#nature-物种ID`，例如 [夜骐](https://4o4e.github.io/arcana/#nature-thestral)。游戏中的领养目录和图鉴分别由 FieldPermits 和 FieldGuide 建立，修改时同步检查 `nature.json`。

`catalog.json` 记录版本变化与对应源码提交。`scenes.json` 中标为 local 的实录注明实际录制版本。1.9.2 的附身录像、1.10.0 的自然学截图和 1.11.0 的课程录像由本站托管。历史双视角仍指向原 Release，默认展示当前条目有录像的最近两个版本。可勾选其他版本对比。

```sh
python -I storybook/site.py --output storybook/build/catalog
python -I tools/verify_pages.py storybook/build/catalog
```

[发布工作流](../.github/workflows/storybook.yml) 在当前 main 的 CI 通过后生成并核验静态站。只发布页面、样式、脚本、图标与清单内的媒体。

## 图鉴截图与附身演示

每条 `nature.json` 记录提供 `intro` 简介。总览与详情共用 `media/field/<id>.png`，点击详情图可查看 1280 × 720 原图。截图在 Fabric 1.11.0 隔离场景拍摄，展示模型外观，生存获取条件见条目正文。落花豆荚展示可投掷的种子。

[魂魄出窍](https://4o4e.github.io/arcana/#spell-imperio) 的嗅嗅演示来自 1.11.0 实机，另保留 1.9.2 的玩家与铁傀儡录像。CI 和 Pages 都会检查图片对应关系、尺寸、重复文件、简介和视频引用。

## 在图形运行机录制

需要 Windows 图形会话、Java 25、Node.js、Python 3.12+ 及 FFmpeg。先取得正式发布的客户端 `.mrpack` 和服务端 ZIP，以及 Release 记录的两个 SHA-256：

```powershell
node arcana-fabric/tools/prepare_spell_runtime.mjs storybook/build/runtime
python arcana-fabric/tools/record_spell_takes.py `
  --runtime storybook/build/runtime --jdk <Java25目录> `
  --client <客户端.mrpack> --client-sha256 <客户端SHA256> `
  --server <服务端.zip> --server-sha256 <服务端SHA256>
python storybook/encode_spells.py <录制输出目录> --out storybook/build/publish
```

录制器在隔离的隐藏客户端中使用双端完全一致的发行 Jar，不连接公开服务器。录制结束会校验施法和代表性结果。只补录某些法术时，用 `--spell-ids` 指定逗号分隔的法术 ID；编码时按时间顺序列出录制目录，同一法术采用最新一次确认成功的双视角，完整覆盖方可导出。录制目录含原始帧和私有游戏实例，不上传。

## 发布录像

新版本只发布 `spell-<id>-<视角>.mp4`（960×540、24 fps）。把附件公共目录填到 [`catalog.json`](catalog.json) 的 `spellAssets`，在 `spells` 中列出已录制的法术 ID。关键场景按 [`scenes.json`](scenes.json) 维护说明，录像在 `scenes` 登记，每个视角直接填写 MP4 地址。 单段多镜头场景在 `scenes.json` 中设置 `"view": "overview"`，并填写 `overview` 的 MP4 地址。只在 `entryChanges` 记录该版本的条目变化：使用场景 ID 或 `spell-<法术ID>`，未变更的条目不填。Git 只保留代码、说明和实录索引，媒体放在 GitHub Release。
