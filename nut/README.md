# Crucible Nut 1.0.0

基于 Crucible staging 的 `cd1de3dcd8131c5d813ee86f1a502ed9270daca0`。改动集中在 MinecraftServer.java.patch 和 WorldSaveBatch.java。

## 修改范围

- 在定时保存中按 ConfigBase 对象身份去重。同一轮内多个世界共享的 cauldron.yml、tileentities.yml、entities.yml 各写一次。独立配置仍分别保存，保留第一次遇到各对象的顺序。
- 等最后一个 WorldSaveEvent 返回才同步写出。监听器修改的内存值会进入这次保存。若插件在事件中直接读取磁盘 YAML，要注意同一轮中较早世界的修改还没有落盘。进程被强制结束时，本轮未写出的配置也可能丢失。
- 如果某个世界中途抛异常，会尝试写出此前已排队的配置，并让原来的异常继续向上传递。上游 ConfigBase.save 会自行记录 I/O 错误，写入失败时不会因为其他世界共享这个对象而在本轮自动重试。
- 保留原来的玩家、区块、世界保存调用和 Bukkit 事件顺序，不改 Forge 钩子、存档格式、自动保存周期、手动 save-all 命令或停服的逐世界配置写入。合并仅用于 saveAllWorlds(true) 静默调用，当前专用服由定时保存触发。没有后台存档线程。

## 观察与回退

在启动参数的 `-jar` 前加 `-Dnut.mergeWorldConfigs=false` 可以恢复逐世界写入。加 `-Dnut.saveTimings=false` 可以单独关闭诊断。两个参数都需要重新启动，默认均为 true。

每轮自动保存查看相邻的两行 `[NutSave]`。

| 字段 | 含义 |
| --- | --- |
| playersMs | 保存玩家数据耗时 |
| worldPassMs | 整轮世界处理耗时，含配置，不含玩家 |
| chunksMs | 各世界 saveAllChunks 累计，包含调用内部的世界存储和钩子 |
| eventsMs | Bukkit WorldSaveEvent 构造和派发累计 |
| configMs | 执行配置保存方法的累计耗时 |
| requests / attempts | 非空配置请求数和实际调用保存方法的次数。写盘是否成功还需检查 Could not save 等错误 |
| slowestDim / slowestMs | 最慢世界的维度 ID 和该世界保存加事件耗时，不含共享配置 |
| complete / worlds | 世界循环是否走完，以及完成区块和事件阶段的世界数。中断时分项只计已完成的部分 |

首次部署只在停服后切换启动脚本中的 SERVER_JAR，保留 dev-283 原包。沿用原有 JVM、参数文件和 30000 tick 设置。先检查启动、PDP 和保存异常，再对照多轮自动保存。需要整体回退时停服并切回原包。

## 本地构建与验证

使用 JDK 8 启动 Gradle，另需 Gradle 可识别的 JDK 17 编译 buildSrc。分开执行 `gradlew.bat setupCrucible` 和 `gradlew.bat buildPackages`。输出位于 `build/distributions`。修改 patches 后需重新应用补丁并检查生成的 eclipse/cauldron 源码。

本机已在项目的 `.gradle-local` 内配置了 JDK 17。在项目根目录的独立 PowerShell 窗口中执行以下命令，构建结束后关闭窗口即可。正式服启动环境无需修改。

```powershell
$env:JAVA_HOME = 'C:\Program Files\Zulu\zulu8.90.0.19-ca-jdk8.0.472'
$env:PATH = "$env:JAVA_HOME\bin;" + $env:PATH
$env:GRADLE_USER_HOME = Join-Path $PWD '.gradle-local'
$env:GRADLE_OPTS = '-Dorg.gradle.jvmargs=-Xmx2304m -Dorg.gradle.workers.max=2 -Dfile.encoding=UTF-8'
.\gradlew.bat --no-daemon --max-workers=2 setupCrucible
if ($LASTEXITCODE) { throw 'setupCrucible failed' }
.\gradlew.bat --no-daemon --max-workers=2 buildPackages
```

测试使用 Python 3 和 JDK 21。测试用的 libraries 目录需与 dev-283 匹配。最后一个参数指定三份 YAML 所在目录，只从该处读取副本。

```powershell
python nut/tests/unit.py $jar $libraries $configDir
python nut/tests/lab.py $originalJar $configDir stock
python nut/tests/lab.py $jar $configDir
```

单元测试覆盖 261 个世界、同值不同实例、重复轮次、异常中断、关闭合并和实际 YAML 读回。可选的第三个参数启用仅测 YAML 的基准测试。首轮预热后取后三轮的中位数。

集成测试依赖相邻项目 PersonalDimensionProfiler 的 build/lab 隔离样本，包含 19 个世界及 0.3.2 版统计 MOD。测试在 build 下新建独立副本，只绑定 127.0.0.1，禁用推送，将测试周期缩短到 90 tick。每种模式自动保存五次，再执行 save-all 和 stop。对比开关两组的事件数、配置文件哈希和写入次数。耗时取后四次中位数，不代表正式服全量负载。
