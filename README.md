![](https://img.shields.io/github/v/release/CrucibleMC/Crucible?color=sucess&style=flat-square)
![](https://img.shields.io/github/actions/workflow/status/CrucibleMC/Crucible/staging-build.yml?style=flat-square)
![](https://img.shields.io/discord/682358465175355393?color=blue&label=Discord&logo=Discord&style=flat-square)
![Crucible](logo.png)

## Crucible Nut

[Crucible Nut 1.7 RC.1](https://github.com/CrazyNutLz/Crucible/tree/nut/rc-1.7.0-1/nut/rc17) 是本轮 GTNH 服务端核心分支，保留既有存档路径，新增可选区块冲突索引。查看[联合验证与边界](https://github.com/CrazyNutLz/Crucible/blob/nut/rc-1.7.0-1/nut/rc17/验证记录.md)和[上一组 1.6 RC.1](https://github.com/CrazyNutLz/Crucible/tree/nut/rc-1.6.0-1/nut/rc16)。这里的 `main` 保留通用核心说明。

- [GTNut 1.2 RC.1](https://github.com/CrazyNutLz/GTNut/tree/rc/1.2.0-1) 处理大型标准库存整理和 TST 0.8.3 的特定空槽读档异常。
- [AENut 1.1 RC.1](https://github.com/CrazyNutLz/AENut/tree/rc/1.1.0-1) 处理单网络库存快照、样板分组和 ME IO 端口优先级枚举。

服务端核心和补丁分别构建。联更前核对原件、其他转换器、停服恢复点与独立回退方式。换版应先核对上游实现，再决定是否保留对应补丁。仓库不提供运营数据或 GTNH 原件。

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