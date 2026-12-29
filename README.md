![](https://img.shields.io/github/v/release/CrucibleMC/Crucible?color=sucess&style=flat-square)
![](https://img.shields.io/github/actions/workflow/status/CrucibleMC/Crucible/staging-build.yml?style=flat-square)
![](https://img.shields.io/discord/682358465175355393?color=blue&label=Discord&logo=Discord&style=flat-square)
![Crucible](logo.png)

**[1.9 开发分支](nut/1.9研发记录.md)** · 仅供隔离，未证实日常 MSPT 改善。试运行资料见 1.8 RC.2。

**[Crucible Nut 1.8 RC.2](nut/rc18/README.md)** · [隔离结果与回退限制](nut/rc18/验证记录-RC2.md) · [GTNut 1.3 RC.1](https://github.com/CrazyNutLz/GTNut/tree/joint/1.8-rc2) · [AENut 1.2 RC.2](https://github.com/CrazyNutLz/AENut/tree/rc/1.2.0-2) · [首轮候选](nut/rc18/验证记录.md) · [上一个试运行版本](nut/rc17/README.md)

**Crucible Nut 1.3.0-dev** · [日常 MSPT 研发](nut/1.3研发记录.md) · [隔离实测](nut/1.3验证记录.md) · [核心使用与回退](nut/README.md)

**Crucible Nut 1.2.0-dev** · [阶段报告与构建](nut/1.2阶段报告.md) · [隔离参数](nut/isolated-1.2.jvmargs) · [GTNH 隔离测试说明](nut/README.md) · [进度与研发计划](nut/1.2研发记录.md) · [性能和存档验证](nut/1.2验证记录.md) · [1.1.1 基线](nut/1.1.1验证记录.md)

本分支的核心改动包括[维度与机器采样](src/main/java/io/github/crucible/nut/TickProfile.java)、[独立排名缓冲区](src/main/java/io/github/crucible/nut/ProfileWindow.java)、[元数据列表](src/main/java/io/github/crucible/nut/SaveLists.java)、[区块索引](src/main/java/thermos/wrapper/ChunkBlockHashMap.java)、[空维度卸载调度](src/main/java/io/github/crucible/nut/EmptyWorldUnloads.java)、[Forge 维度管理补丁](patches/net/minecraftforge/common/DimensionManager.java.patch)和[并行压缩](src/main/java/io/github/crucible/nut/ParallelGzip.java)。卸载调度和并行压缩默认关闭。

### What's Crucible?

Crucible, a fork of [Thermos](https://github.com/CyberdyneCC/Thermos),
is a CraftBukkit and Forge server implementation for 1.7.10,
providing the ability to load both Forge mods and Bukkit plugins alongside each other.

We aim to close the gaps left by Thermos and extend the support for those still using 1.7.10 by adding support for long
broken mods and plugins and fix serious bugs as they appear.

Advantages over Thermos:
+ Working/stable build across systems
+ Several bugfixes
+ Performance improvements
+ Updated libraries for newer plugin support
* Implemented TimingsV2
* Java 8–21 supported (using an integrated version of [lwjgl3ify](https://github.com/GTNewHorizons/lwjgl3ify))
+ Backported Bukkit APIs (With some APIs requiring the companion mod [NecroTempus](https://github.com/CrucibleMC/NecroTempus))
+ You can see more changes in the [releases](https://github.com/CrucibleMC/Crucible/releases) changelog.

## Build Requirements
* Java 8 JDK
* `JAVA_HOME` defined on your OS

## Setup the Workspace
* Checkout project
  * You can use IDE or clone from console:
  `git clone https://github.com/CrucibleMC/Crucible.git`
* Creating the workspace
  * To create the workspace just run the command: `./gradlew setupCrucible`
  * To create the patches with the changes made just run: `./gradlew genPatches`
* Building
  * Before you can build you must first setup the workspace!
  * To build the distribution packages run the command: `./gradlew buildPackages`
  * The distribution package will be in `build/distributions`
* Updating sources
  * Update sources: `git pull origin master`
  * Recreate the workspace: `./gradlew clean setupCrucible`

## Useful links
+ [Crucible Documentation](https://cruciblemc.github.io/docs/) - Place for everything about crucible.
+ [Discord](https://discord.gg/jWSTJ4d) - Join our support discord if you need help with server setup, or if you just want to hang out.

## Credits
* [Thermos](https://github.com/CyberdyneCC/Thermos) - Original project
* [Spigot](https://hub.spigotmc.org/stash/projects/SPIGOT/repos/spigot/browse) - Several improvements over Bukkit
* [Paper](https://github.com/PaperMC/Paper) - Several improvements over Spigot
* [lwjgl3ify](https://github.com/GTNewHorizons/lwjgl3ify) - Java 9+ support

## Special Thanks To

### JetBrains
[<img src="https://resources.jetbrains.com/storage/products/company/brand/logos/jb_beam.png" alt="JetBrains Logo (Main) logo." width="100">](https://www.jetbrains.com)

For supporting Crucible development with access to their [Open Source License](https://jb.gg/OpenSourceSupport).
