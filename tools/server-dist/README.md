# Arcana 服务端 $version

- Minecraft Java **$minecraft**、Fabric Loader **$loader**、Fabric API **$api**、**Java 25**。
- 本包已含 Fabric 服务端启动器和双端共用的 Arcana、Fabric API。Java、Minecraft 服务端和其运行库不在包里；首次运行需联网下载 Minecraft/Fabric 依赖。本包不含地图或旧服存档，默认生成新世界。

## 首次启动

1. 将 ZIP 完整解包到独立目录。安装 Java 25，用 `java -version` 确认版本；如系统同时安装多个 Java，可将 `JAVA_HOME` 指到 Java 25 安装目录。脚本优先使用 `JAVA_HOME`，没有设置时使用 PATH 中的 Java。
2. Windows 在命令行运行 `start.bat`（PowerShell 用 `./start.bat`）；Linux/macOS 执行 `sh start.sh`。首次启动会生成 `eula.txt` 并停止；阅读 [Minecraft EULA](https://aka.ms/MinecraftEULA)，同意后才将 `eula=false` 改为 `eula=true`，再运行同一脚本。
3. 控制台出现 `Done` 后，用同一 Release 的 `arcana-client-$version.mrpack` 安装客户端。在服务端控制台输入 `whitelist add 玩家名`，再在客户端「多人游戏」连接。控制台命令不用前导 `/`；如需管理员权限，用 `op 玩家名`，不要给普通玩家 OP。

## 配置

停止服务端、修改同目录的 `server.properties`，再重启。

| 设置 | 默认值与用途 |
|---|---|
| `server-ip` | 默认 `127.0.0.1`，只有本机能连。要让其他设备连接，可留空监听可用接口，再按计划配置系统防火墙和端口转发；LAN 玩家使用服务器的局域网地址，不用 `127.0.0.1`。 |
| `server-port` | 默认 `25565`。改端口后客户端使用 `地址:端口`；防火墙也要同步。 |
| `online-mode` | 默认 `true`，验证 Minecraft 账号，保持启用。 |
| `white-list` / `enforce-whitelist` | 默认 `true`。控制台用 `whitelist add 玩家名` 添加；用 `whitelist remove 玩家名` 移除。 |
| `level-name` | 默认 `world`，决定世界目录。换名会选择另一个世界，并非给现有世界改名。 |
| `motd` | 默认 `Arcana`，显示在客户端服务器列表。 |

Java 堆默认起始 `2G`、最大 `4G`。在启动前设置环境变量 `ARCANA_XMS`、`ARCANA_XMX` 可调整。示例：Linux/macOS 用 `ARCANA_XMS=1G ARCANA_XMX=3G sh start.sh`；Windows CMD 先执行 `set ARCANA_XMS=1G` 和 `set ARCANA_XMX=3G`，再执行 `start.bat`。

默认玩法与数值随 Arcana Mod 提供，不要复制旧 Paper 的 YAML、权限配置或资源包。玩法见 [Arcana 操作说明](https://github.com/4o4E/arcana/blob/v$version/arcana-fabric/README.md)，预览见 [场景故事书](https://4o4e.github.io/arcana/)。

停服请在控制台输入 `stop`。升级前备份整个服务端目录，尤其是世界、玩家数据、白名单与配置；在副本上试运行。让服务端和所有客户端使用同一个发布版本。
