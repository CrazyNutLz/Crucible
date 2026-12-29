# Crucible Nut 1.6

[RC.1 联合验证](rc16/README.md) · [1.5 试运行归档](rc15/README.md) · [1.4 RC.3](rc14c/README.md)

# Crucible Nut 1.4.0 RC.1

先读[RC.1 交付说明](rc14/README.md)、[实测与限制](rc14/验证记录.md)、[推荐参数](rc14/参数与启停.md)和[停服与回退](rc14/升级与回退.md)。运行核心固定为 `be5ea55`，Git 标签 `nut-1.4.0-rc.1`。隔离验收支持人工值守下小范围试运行，尚未部署。推荐开自适应区块表、区域批量读头和慢排空诊断，关闭直接范围查询及两个旧兼容开关。切换前必须另做同一停服点的私人资产与全局状态副本，在线包存在昼夜时间差。

## 1.4 开发阶段资料

先看[第二批阶段报告](1.4第二批阶段报告.md)、[多维度实测](1.4第二批实测明细.md)与[分段诊断](1.4第二批分段诊断.md)。研发过程见[第一批](1.4研发记录.md)与[第二批](1.4第二批研发.md)。保留 1.3.0-rc.1 Pilot.1 基线和原有 1.4 开发归档。第二批开发默认启用区域批量读头和标准区块表直接范围检查。稀疏表与慢 flush 分段诊断仍需显式开启。历史参数表、探针与压力脚本不可直接用于运营实例。

## 1.3 RC 历史资料

见 [RC 交付说明](rc/README.md)、[代码审查](rc/SAFETY.md)、[参数说明](rc/参数说明.md) 和 [验证记录](rc/验证记录.md)。

## 历史研发基线

1.3.0-dev 用于 GTNH 2.9.0 隔离测试。核心内的 Forge、FML、Bukkit 适配和 Minecraft 补丁随核心一起构建，整合包的 MOD 文件保持不变。

- [1.3 阶段报告与回退](1.3阶段报告.md) 对照归档 1.2 与定版核心 `a023bc8`。1.3 本阶段已结束，仅供隔离复核。
- [1.3 实测参数](isolated-1.3.jvmargs) 基于 1.2 的保存选项，另开普通和致密 AE2 能源元件的完整保存保护。核心内此项默认关闭。旧版能读取新保存的电量，旧版后续写入仍可能滞后。
- [1.2 阶段报告与回退](1.2阶段报告.md) 给出通过验证的核心提交、制品摘要、实测范围和剩余限制。
- [1.2 隔离参数](isolated-1.2.jvmargs) 对应 `e166db1` 的 6000 刻整包试验。仅设置核心选项，需要另行建立独立回环环境。
- [1.2 研发记录](1.2研发记录.md) 按时间记录实验、失败与取舍。
- [1.2 验证记录](1.2验证记录.md) 汇总隔离服数据、开关和回退方法。
- [开发进度和后续计划](开发进度.md) 记录兼容问题、试验结果和下一步工作。
- [1.1.1 卸载验证](1.1.1验证记录.md) 记录末地卸载、私人世界重载、存档检查和并行压缩。
- [1.1 验证记录](1.1验证记录.md) 列出测试环境、实际数据、开关对照和复现方式。
- [1.1.1 隔离测试 JVM 参数](isolated.jvmargs) 开启两个压缩工作线程、FML 映射复用、区块并行压缩、空维度卸载调度和重复 Forge 请求合并。参数文件自身不会创建隔离目录。
- [1.0.0 验证记录](验证记录.md) 保留此前的 YAML 写入对照。

## 1.3 普通刻分析

日常性能开发见 [1.3 研发记录](1.3研发记录.md) 与 [1.3 验证记录](1.3验证记录.md)。1.2 基线的构建和参数继续单独保存。

反复建立一次性实验目录时可选 `--lab-kit series13`。首次从经过摘要校验的底包及实验依赖源复制一套 JAR 和库，只允许一个新实例独占。每轮新建世界副本、配置、插件、核心、日志等。JVM 正常退出并通过 MOD 校验后再逐文件检查 SHA-256，原样移回当前实验套件。已归还的目录可用于离线核验和作为后续实验的世界来源，缺少整套运行依赖，不可原地重启。遇到占用、链接、摘要不符或中断会停用该套件，保留现场。默认仍独立复制整套文件。

在 `pack_lab.py` 的独立整包实验中加 `--cpu-report --watch-io --record-ticks`，使用同一 JDK 21 的 java、javac 和 jcmd。在新创建的子进程就绪后开启 JFR，控制文件和录制只存入本机该次实验目录。录制可能包含 JVM 启动参数和系统信息，请勿上传。传给 `$lab` 的必须是已经正常停止并通过脚本校验的本机实验目录。保持与记录时相同的时区。

```powershell
python -B nut/tests/report_hotspots.py $lab "$lab/ordinary.jfr" --skip 2
python -B nut/tests/report_hotspots.py $lab "$lab/ordinary.jfr" --skip 2 --method emitEnergyToNetwork
python -B nut/tests/report_hotspots.py $lab "$lab/ordinary.jfr" --skip 2 --allocated 'java.util.HashMap$Node'
```

- 对照实际运行的 JAR、录制中的隔离目录、JVM 入口参数和控制台时间，排除预热结束所在的残秒。分析截止于最终检查点，录制可能只覆盖其中一段。缺少栈、被截断、预热、就绪前与采样结束后都不能记作零开销。
- Java 执行样本、原生调用样本和按权重估计的分配字节分开列出。总表按优先级给每个调用栈只选一个分类。明细排除可以从栈辨认的保存、卸载、探针和未匹配游戏刻入口的样本，不能由此排除同一刻里的所有间接开销。方法筛选只作用于明细。用 `--allocated` 按 JFR 类型全名精确匹配分配明细，数组使用 `[I` 或 `[Ljava.lang.Object;` 等描述符。也可同时限制栈里的方法。总表仍是未筛选的对照。字节码位置与帧类型来自运行时变换后的方法。采样点可能偏向邻近可停顿位置，同一行的样本数不能直接代表单条指令的耗时。分配明细还列出被分配的类型及采样到的叶帧。包含子调用的统计会相互重叠，不能相加或当作实测 MSPT。
- 正式的性能对照需关闭 JFR 和细分诊断。`compare_series.py` 会拒绝带上述录制标志的实验。

在不带细粒度诊断、相同底包和负载的两组独立进程上，运行 `python -B nut/tests/report_daily.py --control $a1 $a2 --candidate $b1 $b2 --skip 2`。每列两次进程，按对应顺序成对。每次普通刻均值按普通刻数量加权，含保存均值按整个窗口刻数加权。各窗口的 P99 只能汇总为窗口 P99 中位数。峰值用最大值，超时和多出的毫秒数不过滤。跨进程汇总同时保留每次实测与成对差值。额外进行存档比对后，再决定是否采纳开关。

比较时按文件名和未压缩内容校验探针 JAR，忽略 ZIP 时间戳和条目顺序。可用 `--skip 2 --until 12` 选取第 3 至 12 个窗口。整轮负载、产物、窗口数量与时钟仍须对齐。此选项只截取刻统计，分配量、GC、首次保存和末次排空仍按整个进程报告。

要在同一进程内排查微小差异，可在相同的隔离服命令中加入 `--tick-trial worldListeners --trial-seed 71`，或选择 `chunkSlots`、`smallEntityQueries` 及不改变实现的 `control`。保留 `--cpu-report --watch-io`，关闭固定的同名开关、细粒度剖析与录制。每 80 刻中某一偏移和其后第 40 刻分属两侧，反向组用负种子复测。自动保存按原计划执行，仅统计时排除保存刻。

`python -B nut/tests/report_trial.py $lab --skip 2` 会验证两侧的样本数、总用时和峰值。A 为关闭侧，B 为实验侧。独立进程中所有新开关默认关闭。请按[1.3 验证记录](1.3验证记录.md)区分有无收益的路径。

要定位区块访问，在有 `--profile-stride 16 --profile-phases` 的诊断实验中加 `--profile-queries`，用 `python -B nut/tests/report_profile.py $lab --skip 2` 查看。主线程在世界开始和结束标记之间只记录已经发生的调用。区块索引的五种返回路径依次为首位命中、后面三位命中、桶内命中、桶内空槽、无对应桶。另计 World 方块、元数据和有效高度内的方块实体读取。一次 World 调用可以触发一次或多次区块查询，两列不能相加当作总调用数。

机器明细仅覆盖抽中的更新及其内部调用，并且只合并进入各窗口耗时榜的类型。跨区块指被查的区块坐标与当前样本机器的区块坐标不同，不能由此推出目标维度或是否加载了新区块。非主线程和被中断的样本不归到任何机器。

### 跨维度调用和可并行范围

在 `--profile-stride 32 --profile-phases --profile-queries --profile-parallel` 的基础上追加 `--profile-links`。只记录原世界循环里主线程已经发起的 DimensionManager 查询、方块、元数据和方块实体三类读取。没有为诊断再查一次世界。保留访问方向、四个计数和所有维度每窗累计耗时。每窗最多 256 对有向关系，超出时只累计溢出次数，未知目标另计。核心开关为 `-Dnut.profileLinks=true`，默认关闭。

对已停服并校验通过的隔离样本运行 `python -B nut/tests/report_links.py $lab --skip 2`。程序核对核心和控制台摘要、逐维成本与原有合计、查询计数和有向关系。加 `--show-ids` 可在本机查看最常用的维度对。记录不全时不给出按依赖分组的数值。

- 每条观察到的关系把两端归为同一组，假定整个观察区间内同组世界必须串行。先看三类直接读取，再计入维度查询。无线能源试验另外比较同一对设备、以及全部共享账本的维度归入同一组的约束。按窗口取最大组的累计耗时与原逐刻四线程下界二者的较大值。世界、世界 Tick、方块实体是三种独立假设，不能相加。
- 一次查询未必意味着写入，查询的目标维度也可能未加载。不同世界还能通过 MOD 静态对象、全服事件、Bukkit 回调以及未覆盖的接口共享状态。不能按此结果把世界放到工作线程。报告不会改变实际的派发、线程、事件或机器更新次序。

### 慢刻与 GC

按慢刻查原因时，在阶段计时、CPU 计数和写入者观察上追加 `--profile-server-events --profile-peaks`。可再加 `--listener-stride 64` 采样世界事件。对应的核心开关为 `-Dnut.profilePeaks=true`，只在 `nut.profilePhases` 已开启、`nut.profileTicks` 与 `nut.tickReport` 周期相等时启用。每窗最多留四个普通峰值和一个保存峰值。使用 `python -B nut/tests/report_peaks.py $lab --skip 2` 在本机读取已停服的合格实验，校验核心、控制台、GC 记录和普通刻峰值。可选 `--include-coordinates`。原始控制台含位置与绝对时间，禁止上传。

- 自 `acc2a68` 起，慢刻报告另列 Bukkit 调度器、主线程任务队列、Forge 区块 I/O 回调和网络轮询。调度器时间内再列同步任务的总时间、执行次数和最慢一次的时间与任务类名。同步任务时间已包含在调度器内。只记录同步执行路径，不会调用插件的命名方法。老版本报告仍可读取，缺失项不视为零。
- 维度时间包含其内部的方块实体和世界事件。表中的机器只是**已采样**机器里单次最慢的一台，回调同理。该机器、最慢回调、最慢维度可能属于不同位置。整服 START、END 与世界循环分列。
- GC 列按本机带时区的暂停结束时间、暂停时长和刻的时间区间估算交集。时间点约有毫秒级误差。取时跨度大于 1 ms，墙钟回拨，或墙钟间隔与单调时钟相差超过 2 ms 时返回 `?`。同一暂停与多层调用可能重叠，不能简单相加，也不能据此断定因果。标有 Concurrent 的非暂停时段不会计入。

### AE2 电量与物品传输

在不含机器、已停服并校验通过的 16 维种子副本上，向 `pack_lab.py` 的常规参数追加 `--compact --dimensions 16 --base $seed --seed-ae --ae-lines 1 --ae-items 16384 --period 175 --rounds 5 --cpu-report --watch-io`。启用保护要另加 `--save-energy-cells`，对应核心选项 `-Dnut.saveEnergyCells=true`。再次读回使用通过检查的副本作为 `--base`，移除 `--seed-ae`，其余布局和批量相同。所有实验都使用底包中原有的 AE2，探针只存在于隔离服插件。

每网一块致密能源元件、一个驱动器和一个 I/O 端口。端口输入和驱动器各一张 256k 存储元件。输入数量从指定值逐网递减。每个保存窗口检查独立网路、供电、已转移及剩余物品，最后一次自动保存事件还读取每块电池的精确值。等待原文件线程排空后单独复制目标区块文件，再执行手动保存和停服。离线检查磁盘真实方块、物品和元件槽位、重复编码的数量、区块时钟及电量。

保护开关默认关闭。它会在完整保存时额外写入含 `TileEnergyCell` 或 `TileDenseEnergyCell` 的已加载普通区块，可能增加保存时长与写入量。对未识别的类型、自定义 Chunk、未加载区块和禁止保存的世界没有这种保证。兼容性与已知问题见[验证记录](1.3验证记录.md)。

要测多个端口争用同一驱动器，另选 `--ae-ports 4`。每个网格西侧是一个有限致密能源元件，东、北、南、上分别是石头、圆石、泥土和玻璃的 I/O 端口。驱动器中只有一张空白 256k 存储元件。装料一次，每个端口从 `--ae-items` 指定值按全局次序减一。四个端口必须全部加入所对应的活跃网络。每轮分别核对四种物品，终点和重启均要求各端口只剩一张已排空的返回元件，驱动器的逐项记录、计数和总数一致。四端口模式上限为 128 个网格、512 个端口、每个端口 300000 件和 10000 刻。回读须保留同样的模式。

普通有限能源元件使用 `--ae-standard`。此底包的 `UsageMultiplier` 为 10，计入该倍率后上限为 2000000 AE。默认使用上限为 16000000 AE 的致密能源元件。两者需要不同的注册表项、方块、实体类型、容量和重启来源。短测可用 `--ae-standard --ae-items 4096`，回读时保留同样的选项。没有使用创造元件，后续消耗由 AE2 自己完成。

### 跨区块工业线与整服事件

- 为至少三条一组的蒸汽供电线开启 `--span-industry` 可使其中两条分别越过东、西区块边界。与 `--seed-ae` 组合可同时观察供电、漏斗、在制品和真实网格转移。重启使用相同布局，移除所有 `--seed-*` 参数。含锚点的网格可能先于常规检查点运行。探针在启用时只观察已有区块，逐网检查停服值。
- `--supply-chests` 在 `--ticket-industry --span-industry` 的每条线上加一个装料箱。箱子只在创建时装入指定数量的圆石，随后由普通漏斗取料。回读时保留同样的参数，不再投料。必须同时观察 CPU 和写入者。只有这一模式把 `--industrial-batch` 上限从 128 扩到 1536，允许 100 至 6000 刻一个保存窗口、最多 180 个窗口，总时长不超过 202000 刻。仍须留足全部炉次和运输的时间，混合 ME 负载另受其自身电量与时长限制。
- `--large-industry` 为隔离工具里的扩容试验。在已通过检查的紧凑种子上显式选择 1025 至 1920 条线路，最多 16 个私人世界、每维最多 120 条，要求跨区块布局并观察 CPU 和写入者。默认上限仍为 1024 条。没有更改正式核心或机器的运行参数。
- 在同一种子基础上用 `--span-industry --ticket-industry` 单独测有加载票的工业线。探针先摆放 Railcraft 管理员区块锚，等待正常的 20 刻，再摆机器和投入原料。只有锚在没有玩家时能直接引导。机器、电缆和漏斗均通过活跃区块判定，间隔为 1。每轮验证三种配置、锚票和横跨三个区块的活跃状态。保留机器计时、产物、能量和离线检查。使用同样的参数重启这个试验的独立副本。不要和其他激活规则的运行混合统计。
- `--hopper-owners` 对应 `-Dnut.hopperOwners=true`。默认关闭。漏斗推送或拉取的另一端是精确的原版箱子时，检查刚取得的 CraftChest 是否仍指向同一世界、位置和箱子对象。满足条件时跳过紧邻着的第二次持有者查询。只对主线程、原版世界实现、生效的原版箱子应用。模组库存、子类和大箱子保留原分支。没有缓存到后续事件。事件构造、克隆物品、插件分发与取消回滚仍按原顺序执行。
- 在新建的 `--supply-chests` 布局附加 `--watch-moves`，每线最多 64 件。在 Bukkit 事件的 MONITOR 优先级逐次核对箱子端的搬运、方向、位置、库存对象、物品和各条线路完成数。只观察，不修改事件或物品。该模式不可用作性能对照。正式测量时去掉它。用 `--tick-trial hopperOwners --trial-allocations` 可观察主线程分配的变化。
- `--small-entity-queries` 对应 `-Dnut.smallEntityQueries=true`。只改变恰好一格的两类搜索所返回的 ArrayList 的初始容量。无排除实体的背包筛选使用原来 30 个引用的预留值作为对照，掉落物类和存活筛选为 40。开启后这两类在首次添加结果时才分配内部数组。没有复用或合并结果。密集结果可能出现额外的扩容。默认关闭。
- `--tick-trial smallEntityQueries --trial-seed 6131 --trial-allocations` 可对照上述两种路径。分配计数也可用于其他隔离交错试验，要求本机已提供线程分配计数器。统计每个普通刻的主线程累计分配增量，保存刻、刻间等待和后台线程不计入。模式有测量开销。使用 `python -B nut/tests/report_trial.py $lab --skip 2` 核对和汇总。用反号种子反转分组，并以 `control` 复查空对照，再单独测固定参数。
- 对来自同一核心、同一合格种子和同一探针的两次交错试验，使用 `python -B nut/tests/report_trial.py $positive $negative $control --paired --skip 2` 配对。第三个空对照可省略。程序按相同窗口合并种子相反、分组互补的普通刻，给出按刻数加权的两组均值和每窗差值的中位数。带分配计数时另列字节。进程内交错结果不能替代独立启动的固定开关对照。
- 方块实体列表实验 `tileLookahead` 和 `tileCursor` 已退出当前核心。旧实验可在 `acc2a68` 的代码和工具中复现。原有记录仍可以用 `report_trial.py` 复查。
- `--compact-index --chunk-slots` 使用 4×4 坐标槽，独立默认关闭。若有其他线程修改索引或调用方取得内部映射，该索引永久退回常规路径。启用进程内交错诊断时用 `--compact-index --tick-trial chunkSlots --trial-seed 123` 并关闭固定开关。
- `--profile-stride 32 --profile-phases --profile-server-events` 记录整服刻开头和结尾，在两段各自的真实派发期间计时所有最外层 ASM 监听器。它与 `--listener-stride 64` 启用的世界刻抽样分开。二者可以同时使用。只有维度循环内的 World 和区块查询会计入 `--profile-queries`。
- 使用 `python -B nut/tests/profile_view.py $labA $labB --name comparisons` 可在本地比较通过检查的诊断样本。需要显示合成坐标时另加 `--include-coordinates`。查看器只读取已停止的实验，校验每个核心的摘要和采样边界。名称不可与已有报告重复。查看器中受探针影响的耗时只能用于定位。
- 用 `python -B nut/tests/compare_industry.py $labA $labB` 对照相同工业布局。按区块记录的时钟检查高炉和漏斗，ME 存储在同一自动保存检查点比较，并另外核验停服状态。

### 逐刻时间与收集器复核

在使用 `--cpu-report --watch-io` 的隔离实验中可追加 `--tick-series` 记录时间序列，并用 `--tick-pacing` 记录从本刻开始到下一刻开始的间隔。两项均默认关闭。使用已结束的合格副本执行以下复核。

```powershell
python -B nut/tests/report_series.py $lab --skip 2
python -B nut/tests/report_pacing.py $lab --skip 2
```

第一个工具分别核对普通刻、保存后第一刻、其余普通刻和保存刻。第二个工具需要两项开关，只使用两个端点都在选定范围内的间隔。刻间等待包含正常限速、窗口统计和可能的停顿。若要估算 GC 重合，需有 `--lab-collector g1` 或 `--lab-collector parallel` 产生并通过摘要检查的记录。校准不足时不估算。早期只有 `--tick-series` 的样本无法事后补出起始间隔。

同核心、同探针、同参数的已完成隔离样本可用 `python -B nut/tests/report_collectors.py --g1 $g1a $g1b --parallel $pa $pb --skip 2` 对比。不要将切换收集器的差异归入版本收益。普通服启动参数未改变。

### 单区块和批量区块包

- 开发开关 `nut.packetWorkers=1` 或 `2` 为原 S26 批量包提供后台 zlib。默认 0。单区块 S21 需要额外启用 `nut.packetSingles=true`。两种负载共享有界容量，各有自己的退避。编码时不等待工作线程，按原级别核对输入并在需要时串行编码。
- `--packet-inputs` 对应 `-Dnut.packetInputs=true`，要求已有包压缩线程。输入槽只复用精确长度的独占副本，工作线程正常完成、结果过期、输入改变和关闭都保留退路。验证工具还会做第二轮批量编码并复核第一轮输出。保持默认关闭。
- 仅在有压缩线程时，`nut.packetBuffers=true` 尝试复用线程内的临时输出数组和同一压缩级别的 Deflater。默认为关。数组不作为发布结果返回。工作线程闲置超时或关闭时释放。
- 隔离服从具有足够非空区段的工业线取样，比较 `--packet-workers 0 --packet-single-probe` 和 `--packet-workers 1 --packet-singles --packet-buffers`。插件分别编码原始和刻意调整的第二份内存包，校验原包形状、重复编码、解压和回退。这个探针没有客户端连接，不测真实网络吞吐。

## 1.2 隔离开发

`nut/core-1.2` 的试验功能都保留独立开关。批量保存逐世界核验 FML 数据，后台线程只处理已封存的字节。诊断工作线程只处理采样计数、类名与坐标。GT 机器、世界更新、事件、重载决策和文件提交均保留原执行者和顺序。坐标属于本机诊断信息，勿上传原始控制台输出和存档。

### 小型副本回退

专用的 19 世界缩小样本可同时提供 `--profile-from` 和 `--readback`。此时 `lab.py` 额外核对两份 JAR 清单、世界身份、区域内区块位置、FML 映射、流体和 MOD 顺序。每个副本中的 `Crucible` 版本必须与各自 JAR 完全相同。该项针对缩小样本，在整个 GTNH 的测试中仍使用原有的严格比较。测试启动器只能使用独立准备好的样本和已停止的实验目录。

### 在制电炉读回

用 `--compact --dimensions 8 --machines 512 --period 150 --rounds 6 --in-flight` 建立在制样本。第一批完成后探针只投放一份新原料，在 GT 正在加工第二件时正常停服。在新目录中使用该合格样本作 `--base`，去掉 `--in-flight`，可分别用新旧核心读回。改为 `--period 60 --rounds 10` 可以在第二件完成前多观察两次机器状态。60 刻低于 `NutTick` 的最小窗口，仅用于连续性检查。

- 脚本从上一次停服的真实区块读取每台机器的输出、待产物、剩余 EU 和进度。首次探针的时钟必须为零，之后按同步电炉的 128 刻、4 EU/刻推算每次采样的在制台数、已完成件数和总电量。批次末另从新存档逐台验证。途中不补能、不清空产物。
- 采样点读到的是全组汇总。不能从这些样本证明任意两个采样点之间每台机器的中间状态都相同。规则只适用于本测试布置的满电电炉，不适用于会停料、断电或超频的基地。

### 检查整合包启动差异

在本机用 `python -B nut/tests/report_startup.py $control $candidate` 比较至少两份带通过标记的完整底包实验，第一份为参照。工具依输入顺序报告 FML 加载数、就绪前 ERROR 和 FATAL 行数、相对参照增加与缺少的记录、就绪后至停服结束的两级记录。忽略时间、线程与记录先后，按级别和消息原始字节核对重复次数。输出不含原始消息。

FML 数量变动、同样条数但不同消息、就绪后的错误或不完整的标记均会触发非零退出码。故障注入试验会特意触发错误，不可混入正常启动基线。相同的已知报错仍需人工看来源。此工具不判断 WARN、普通消息内的异常栈或没有记录的故障。

### 区分压缩工作与等待

同一底包、核心和种子，在独立目录只变更 `--workers`。均需 `--worker-timings --watch-io --cpu-report`。完成后可在本机运行 `python -B nut/tests/report_workers.py $one $two $four --skip 2`。不要对同一目录重复计数。

- `worldPass` 统计世界保存阶段，`saveTick` 包含整刻。普通刻分位数排除保存。队列空闲状态由游戏刻探测，时间包含采样延迟。最后一次排空是独立的同步计时。
- 压缩统计从就绪到最后排空，含预热。`multiMs` 为至少两名后台工人同时压缩，`jointMs` 为原调用线程和工人同时压缩，`bothMs` 为两者交集。`overlapPctOfBusy` 以两者并集除以至少一名工人压缩的时间。只说明原始 DEFLATE 调用时段发生重叠，无法从中推断同时占用的物理核数或服务器整体提速。

### 离线定位慢刻

在隔离实验命令中加入 `--cpu-report --watch-io --profile-stride 32 --profile-phases`。还可单独加 `--profile-tile-checks --listener-stride 64 --profile-parallel`。探针有开销，应与无采样基准分开运行。以下 `$lab` 指向本机 `build` 下由 `pack_lab.py` 完整校验的停服目录，命令从仓库根执行。

```powershell
python -B nut/tests/report_cadence.py $lab
python -B nut/tests/report_profile.py $lab --skip 2
python -B nut/tests/profile_view.py $lab --name diagnosis
```

- 第一项分开显示每一窗的普通刻、保存刻、最大值及超时次数。新字段从 `e166db1` 开始，历史数据缺少的项目不会补零。
- 后两项读取主线程已经交给统计线程的聚合结果。最后一项可以在命令中并列多个独立目录。生成的 `build/nut-artifacts/profile-diagnosis.html` 可离线查看，重名时另选 `--name`。只有加 `--include-coordinates` 才收录坐标。文本方式会在本机直接显示入榜坐标。请勿上传生成结果。
- 维度按已统计的世界循环计时，方块实体和监听器只按真正抽到的调用计时。切换窗口与排序后应同时查看样本量和入榜窗口数。榜单未显示的条目不可当作零开销。四线程回放只使用时间数字，不启动并行的世界或机器逻辑。

## 1.1.1 基线的适用范围

优先处理最后一个区块离开时，空维度卸载与全服自动保存重叠引起的主线程停顿。隔离构建 `07413be` 在 24 秒受控文件任务中，开启调度后最长心跳间隔从 24.46 秒降到 0.37 秒，末地在请求后 26.98 秒才释放。无人工延时的正常优先级对照为 556 和 60 毫秒。后续世界保存阶段中位数增加约 35 毫秒。两次都用同一核心和相同压缩配置，只切换卸载相关参数。详见[整包验证记录](1.1.1验证记录.md)。

单独发起的显式卸载、停服和文件持续积压仍可能同步等待。开启调度会推迟内存释放，空世界仍可推进时间。仅在可丢弃的隔离服启用，未验证正式服或真实在线玩家。

## 1.1 系列的边界

主线程继续按原顺序更新维度、区块、实体、GT 机器和其他方块实体，调用 Forge 与 Bukkit 事件。保留现有加载条件、计时限制和随机数调用。压缩线程只处理独立的字节数据。文件的打开、发布、轮换及关闭仍归各自原有的写入者。保留 GTNH 自带的 Hodgepodge 保存流程。

| JVM 属性 | 默认值 | 作用 |
|---|---|---|
| `nut.sparseChunks` | `true` | 为稀疏活跃区块表记录用过的槽位，保留 Trove 的遍历次序和删除标记。 |
| `nut.rangeChecks` | `true` | 按相同的坐标次序直接判断区块是否已加载，不分配中间坐标列表。 |
| `nut.notifyIO` | `true` | 文件线程空闲时等待通知。设为 `false` 恢复原轮询方式。两种模式都保留重提交保护。 |
| `nut.magicTreeGuard` | `true` | 同一个魔法树生成器递归进入时隔离其状态。关闭会重新暴露已复现的生成卡死风险，仅用于诊断。 |
| `nut.gzipWorkers` | `0` | 压缩线程总数限制在 0 至 4。0 关闭并行压缩。建议先在隔离服试 2。 |
| `nut.packItemData` | `false` | 自动保存时按轮次复用逐项验证过的 FML.ItemData。任何映射不一致都会让余下世界走原路径。 |
| `nut.packUnloadItemData` | `false` | 与 `nut.packItemData` 和空维度卸载调度一起启用。仅在同一刻提交的多个自动卸载请求中复用经逐项验证的注册表字节。不同批次各自生成。 |
| `nut.parallelChunks` | `false` | 与非零线程数共同启用。仅对一次提交、原始大小为 64 KiB 至 4 MiB 的区块使用并行 zlib。 |
| `nut.unloadDelayTicks` | `0` | 0 关闭。仅允许最后一个区块离开的空维度在写入繁忙时延后自动卸载，最高 1200 刻。隔离配置使用 900 刻，稳定 20 TPS 时约 45 秒。这是推迟自动卸载的刻数上限，无法限制实际磁盘等待时间。 |
| `nut.joinForgeUnloads` | `false` | 仅当同一空世界的自动请求已等待至少一刻时，允许后来到达的 Forge 卸载请求共用该等待。保留原期限，重激活会取消合并的请求。先到的独立请求仍走原 Forge 队列。 |
| `nut.unloadsPerTick` | `1` | 只在上述调度开启时生效。多个空维度同时就绪时，每刻按请求顺序尝试的数量。0 取消数量限制。到达等待上限时优先执行卸载。 |
| `nut.unloadTimings` | `false` | 输出 `[NutUnload]` 调度、保存、等待和卸载耗时。因达到上限而同步卸载成功时，即使关闭也会记录 `action=limit`。 |
| `nut.tickReport` | `0` | 100 至 12000 时按指定刻数输出普通刻分位数及自动保存刻耗时。其他值关闭。 |
| `nut.mergeWorldConfigs` | `true` | 延续 1.0.0 的三份共享 YAML 合并逻辑。 |
| `nut.saveTimings` | `true` | 输出分阶段的 `[NutSave]` 日志。 |

参数在启动时读取。例子为 `-Dnut.gzipWorkers=2`。Java 21 的隔离实例可把 `@isolated.jvmargs` 放在原启动命令的 `-jar` 前，保留原有 Java 兼容参数。测试插件只由脚本生成，不属于服务端构建。

开启卸载调度后，空世界仍注册在主线程，时间和世界级回调可继续推进。重新加载区块、玩家进入、添加强加载或更换世界实例会使旧请求失效。Forge 正在读取或等待主线程发布区块时保留该世界。如果到达上限仍在读取，就取消旧请求。自 `3121b45` 起，在 Bukkit 卸载或保存事件中重新加载区块或发起异步读也会阻止这次自动移除。保存监听器可能已经收到一次保存事件，随后世界仍然有效。停服、独立的 Forge 请求、Bukkit 同步调用和最终写盘继续使用原有等待。合并开关可能推迟显式请求的卸载事件，不会提前报告成功。遇到持续写入、卸载自身的慢文件或达到等待上限时，主线程仍可能停顿。只回退显式请求合并可将 `nut.joinForgeUnloads` 设为 `false` 并重启。把 `nut.unloadDelayTicks` 设为 0 并重启即可回退整个卸载调度。

首次验证应当使用新世界或已停止的隔离服副本。任何注册表校验失败、自动保存事件缺失、读回异常、长时间卡顿或产物差异都要保留日志和异常副本。停服后撤掉实验参数，必要时使用上一个已验证的核心和测试前的独立备份。切换核心不会自动恢复已经写出的数据。不要让两个进程打开同一份世界。

### 区分等待时长与主线程停顿

隔离参数开启了 `[NutUnload]`。例如实测的一次末地卸载有如下记录。

```text
[NutUnload] dim=1 action=defer ticks=0 elapsedMs=1 unloadMs=0
[NutUnload] dim=1 saveMs=6.235 flushMs=19.583
[NutUnload] dim=1 action=unload ticks=215 elapsedMs=9840 unloadMs=58
```

`elapsedMs` 包含保留空维度时继续运行的 215 刻。`unloadMs` 是实际进入同步卸载到返回的耗时，含保存、等待及事件。查卡顿应同时看 `[NutTick]` 中的 `peakMs`，一次自动保存或多次操作可能落在同一刻。

| 日志动作 | 解读 |
|---|---|
| `defer` / `spread` | 文件线程正忙，或当前刻已用完可推迟的卸载数量。 |
| `joinForge` | 同一世界已有延后的自动请求，本次 Forge 申请沿用其顺序和剩余期限。 |
| `reading` / `cancelRead` | Forge 读任务尚未完成，或读取超过等待上限，旧请求已取消。 |
| `cancel` | 原目标已变化或重新活跃。 |
| `declined` | 卸载未完成。检查监听器取消、回调中的重新激活、新的读请求和保存错误日志。 |
| `limit` | 等待上限触发同步回退，检查文件队列和磁盘延迟。 |
| `unload` | 已完成自动卸载。 |

## 1.0.0 基线

基于 Crucible staging 的 `cd1de3dcd8131c5d813ee86f1a502ed9270daca0`。改动集中在 MinecraftServer.java.patch 和 WorldSaveBatch.java。

### 1.0.0 修改范围

- 在定时保存中按 ConfigBase 对象身份去重。同一轮内多个世界共享的 cauldron.yml、tileentities.yml、entities.yml 各写一次。独立配置仍分别保存，保留第一次遇到各对象的顺序。
- 等最后一个 WorldSaveEvent 返回才同步写出。监听器修改的内存值会进入这次保存。若插件在事件中直接读取磁盘 YAML，要注意同一轮中较早世界的修改还没有落盘。进程被强制结束时，本轮未写出的配置也可能丢失。
- 如果某个世界中途抛异常，会尝试写出此前已排队的配置，并让原来的异常继续向上传递。上游 ConfigBase.save 会自行记录 I/O 错误，写入失败时不会因为其他世界共享这个对象而在本轮自动重试。
- 保留原来的玩家、区块、世界保存调用和 Bukkit 事件顺序，不改 Forge 钩子、存档格式、自动保存周期、手动 save-all 命令或停服的逐世界配置写入。合并仅用于 saveAllWorlds(true) 静默调用，当前专用服由定时保存触发。没有后台存档线程。

### 1.0.0 日志和回退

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

以上为 1.0.0 的计时说明。1.1 的分项、累计计数和实验条件见[验证记录](1.1验证记录.md)。

## 本地构建与验证

使用 JDK 8 启动 Gradle，另需 Gradle 可识别的 JDK 17 编译 buildSrc。分开执行 `gradlew.bat setupCrucible` 和 `gradlew.bat buildPackages`。输出位于 `build/distributions`。修改 patches 后需重新应用补丁并检查生成的 eclipse/cauldron 源码。

### 复建已冻结的 1.3 核心

归档 JAR 对应 `a023bc822c1c6eb19168962729269ba30ea6870f`，树对象为 `18cc9249e0ca3b13274830ddca1148eaf3ab34cd`。当前分支另含回归工具和最终说明。版本号取决于本地分支名。在本地新克隆中使用 `nut/core-1.3`，保留原工作树和后续说明。

```powershell
git clone --no-checkout --no-hardlinks --branch main . ../CrucibleNut-rebuild-a023bc8
if ($LASTEXITCODE) { throw 'clone failed' }
Set-Location ../CrucibleNut-rebuild-a023bc8
git switch -c nut/core-1.3 a023bc822c1c6eb19168962729269ba30ea6870f
if ($LASTEXITCODE) { throw 'checkout failed' }
git rev-parse --abbrev-ref HEAD
git rev-parse 'HEAD^{tree}'
```

再按下方 Gradle 步骤配置独立环境。JAR 的 ZIP 时间戳可能变化，核对已实测字节使用[阶段报告中的摘要和校验方法](1.3阶段报告.md)。实验开关与测量方式见本页上半部分及 [1.3 验证记录](1.3验证记录.md)。

### 复建已冻结的 1.2 核心

`build.gradle.kts` 在 `nut/core-1.2` 上生成 1.2 版本号。直接从标签分离检出时，Gradle 看到的分支名为 `HEAD`，可能生成带 1.1.1 字样的名称。复建 `e166db1` 时，在全新的独立克隆里建立同名本地分支，避免改动任何正在使用的工作树。下面的命令从本仓库根执行，目标目录必须尚不存在。使用其他路径时应保持与测试服目录完全分离。

```powershell
git clone --no-checkout --no-hardlinks --branch main . ../CrucibleNut-rebuild-e166db1
if ($LASTEXITCODE) { throw 'clone failed' }
Set-Location ../CrucibleNut-rebuild-e166db1
git switch -c nut/core-1.2 e166db1709b36e2c0a45822bee68718bd516ab07
if ($LASTEXITCODE) { throw 'checkout failed' }
git rev-parse --abbrev-ref HEAD
git rev-parse 'HEAD^{tree}'
```

对应树对象为 `23eaa25fcc7163be55204e63bad6d63236bbc66f`。冻结后的分析脚本和交付记录仍在开发分支头。独立克隆不带原有 Gradle 缓存和本机 JDK 设置。重新编译可能产生不同 ZIP 时间戳，验证现有制品应直接比较原摘要及清单。

### 本机 Gradle 环境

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

若要在 19 世界小型样本上使用与 1.2 长测完全相同的候选开关，可将最后一行替换为 `python -B nut/tests/lab.py $jar $configDir --profile-from $passedFactory --readback $oldJar`。`$passedFactory` 是带 `--watch-io` 的成功 6000 刻整包候选目录。测试启动前先比较参数和两个 JAR 副本的摘要。`off` 和旧核回读不带这组开关。小型样本的 90 刻自动保存由独立测试配置控制。

单元测试覆盖 261 个世界、同值不同实例、重复轮次、异常中断、关闭合并和实际 YAML 读回。可选的第三个参数启用仅测 YAML 的基准测试。首轮预热后取后三轮的中位数。

集成测试依赖相邻项目 PersonalDimensionProfiler 的 build/lab 隔离样本，包含 19 个世界及 0.3.2 版统计 MOD。测试在 build 下新建独立副本，只绑定 127.0.0.1，禁用推送，将测试周期缩短到 90 tick。每种模式自动保存五次，再执行 save-all 和 stop。对比开关两组的事件数、配置文件哈希和写入次数。耗时取后四次中位数，不代表正式服全量负载。
