# Arcana Fabric

Arcana 魔杖、法术、对波、扫帚和装饰模组。当前主线为 **Minecraft Java 26.3 / Fabric / Java 25**，不依赖 Paper 或旧资源包。客户端与服务端安装同一份 Arcana Jar 和 **Fabric API 0.167.0+26.3**；构建所用的 Loader 为 **0.20.1**，版本由 [`gradle.properties`](arcana-fabric/gradle.properties) 统一定义。

在 [GitHub Releases](https://github.com/4o4E/arcana/releases) 按同一版本下载：

- **客户端 `.mrpack`**：用 HMCL、Modrinth App 等支持 Modrinth 格式的启动器导入，选择 Java 25。
- **服务端 ZIP**：解包后从 `README.md` 开始，按系统运行 `start.bat` 或 `sh start.sh`。首次启动需要联网和自行确认 EULA。

- [游戏操作、安装和开发说明](arcana-fabric/README.md)
- [GitHub Actions：构建与检查](https://github.com/4o4E/arcana/actions)
- [场景故事书](https://4o4e.github.io/arcana/) · [录像规则与保留策略](storybook/README.md)
- [Paper 原插件行为基线](BEHAVIOR.md)：仅作旧行为对照，不覆盖 Fabric 版玩法。

## 自然学与魂魄出窍

- [动植物图鉴](https://4o4e.github.io/arcana/#nature) 收录 40 种动物、20 种植物。生存模式用书、小麦种子和羽毛合成实地图鉴；潜行右击记录见闻，完成实际课程后再打开书查看个人星标。
- [魂魄出窍实录](https://4o4e.github.io/arcana/#imperio)：命中后接管玩家或生物，持续消耗魔力，按 G 主动退出。聊天带有附身标记，命令权限不转移。
- 页面实录标有拍摄版本。主线源码和已发布下载包可能处于不同版本，联机时请确认两端版本一致。

## 构建

进入 `arcana-fabric`，使用 Java 25：

```powershell
.\gradlew.bat build -PskipClientInstall
```

Linux / macOS 用 `bash ./gradlew build -PskipClientInstall`。成品在 `arcana-fabric/build/libs/`，构建不需要旧地图、Paper 服务器或本地客户端。不指定 `clientModsDir` 时不会安装至本机实例。

本地导出双端包可在仓库根目录运行 `python tools/package_release.py`，输出到 `arcana-fabric/build/release/`。推送与 `gradle.properties` 版本一致的 `vX.Y.Z` 标签后，CI 验证再创建公开 Release。

旧版 1.21.1 NeoForge 原型保留在 Git 历史，不是当前客户端或服务端的依赖。运行服、玩家存档、迁移输入、原始录像与发行构建输出留在源码仓库之外。
