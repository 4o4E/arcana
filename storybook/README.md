# Arcana 玩法实录

左侧目录按法术施放方式与关键场景分组，可折叠、搜索，并能直接分享任意条目的链接。第一、第三人称各占一列，不同版本从新到旧上下对照。右侧只展示当前条目和实际结算，未录制的版本标为缺失。点击动图可放大并切到原始尺寸；已发行的旧版高清 MP4 直接在表格播放，无需展开。保留所有里程碑与最近三个普通版本。

在 `catalog.json` 的 `changes` 中登记版本变化，目录中的「版本变化」页面会展示摘要和相邻版本的源码差异。布局用固定版本的 Bootstrap CDN 样式，导航不依赖 CDN JavaScript。

```sh
python storybook/site.py --output storybook/build/catalog
```

打开 `index.html` 浏览。`main` 的场景、法术目录、录像索引或成功发版触发 [Publish scene catalog](../.github/workflows/storybook.yml)。Pages 发布网页，从对应 GitHub Release 加载媒体，不打包原始帧、录像或游戏包。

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

新版本只发布 `spell-<id>-<视角>.webp`（960×540、18 fps），不用再上传同一实录的 MP4。把附件公共目录写到 [`catalog.json`](catalog.json) 的 `spellAssets`；`spells` 以法术 ID 为键，说明该版本实录展示的行为。已发行且有高清 MP4 的旧版用 `spellMedia: "mp4"`，历史附件不改。关键场景由 `scenes` 登记，各视角为 `preview`（WebP）；旧版附有 `mp4` 时直接播放它。按 [`scenes.json`](scenes.json) 维护复现步骤及场景修订号。Git 只保留代码、说明和实录索引，不保存媒体；普通 Actions Artifact 不用作媒体托管。
