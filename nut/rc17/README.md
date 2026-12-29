# Crucible Nut 1.7 联合开发

从 1.6 RC.1 的运行代码出发。持续兼容原存档、监控及停用方式。独立补丁见 [AENut](https://github.com/CrazyNutLz/AENut) 和 [GTNut](https://github.com/CrazyNutLz/GTNut)。

## 重复的区块查询

Hodgepodge 对部分实体更新中的 provideChunk 调用预先检查存在性。检查与取块之间可发生重入、卸载或替换。保留两次独立查询和全部加载保护。试过在每次取块时复核已有的 64 位键，普通成对读取反而慢约 9%，已撤销。

在已有 chunkWindow、directPresence 同时打开且 chunkSlots 未接管时，新增可选 -Dnut.chunkAliases=true。默认关闭。首次出现相隔 16 的同槽坐标时创建一组次级引用，约 1 KiB 加对象头和计数，每个小窗口最多一组。主格、次格都按实际对象坐标确认命中。只有次格数量覆盖所有未进入主格的区块时，才可直接判为缺失。多余的坐标始终允许回查主表。扩大索引时放弃次格。保留所有权判断、原始数组暴露、查询诊断和外部线程写入后的退出路径，不持有卸载的区块。

- 回退时删掉新参数或设为 false 并重启。无需修改世界、加载票或 MOD。单组区块没有稳定收益。
- unit.py 覆盖启用和关闭，含 10 万次窗口变动、20 万次替换或移除、极端坐标、同槽冲突、扩展、保留的原始数组、线程切换，以及检查到取值间的换块。另在 tools/GuardBench.java 用同一批合成区块做方法级交替对照。用 a02533f 的 thermos/wrapper/ChunkBlockHashMap.java 仅把类名替换为 PreviousIndex，和当前源、GuardBench、同版开发 cauldron.jar 及 unit.py 对应依赖一起编译至独立目录，类路径先放该目录。使用 Java 21，compactChunkIndex、chunkWindow、directPresence、chunkAliases 均为 true。每次测 24 × 65536 个位置。0 表示 128 个 3×3 小世界，1 含四分之一未命中，2 为相隔 16 个区块的两组，3 为 18×18。记录整组纳秒，不能折算整服 MSPT。
- 首次冲突组成对读取中位数 21.69 → 13.49 ms，直接取值 15.93 → 10.94 ms。无冲突成对读取 4.26 → 4.25 ms。含未命中的单独取值约慢 2.4%。合成冲突刻意密集，要单独看联合负载。
- 完成空引用防守后复测，冲突组 24.57 → 13.20 ms，11 对均较快。无冲突 4.22 → 4.26 ms，含未命中的单独读取约慢 4.3%。
