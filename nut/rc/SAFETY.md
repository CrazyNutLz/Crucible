# Crucible Nut 1.3.0 RC.1 运行代码安全审查

**范围**  核心提交 `d88cd04ed7e5477b479d953a40de0f0a69fdd216`，上游冻结 `a023bc8`。RC 分支从 `4e78721` 切出。冻结点之后到分支起点的差异仅涉及说明和验证工具。保留之前的版本。此报告用于候选审查，不能单独作为部署批准。

## 如何确定基准

旧制品的清单版本为 `1.7.10-codex-autosave-nut-1.0.0-cd1de3d`。该制品已经含有 `WorldSaveBatch` 和原来的配置合并、保存计时入口。仅看清单中的 Git 哈希会把旧版已有的行为算作新增。源码审查以收录该逻辑的 `6694aa8` 为起点，另与清单提交核对文件范围。以已封存的 JAR 和实际服务器二进制补丁为最终比对依据。无法仅靠清单断言旧工作树在构建时完全干净。

- 从 1.0 的实际代码基线到冻结版，`src`、`forge`、`patches` 范围共 71 个文件。到 RC 为 72 个文件，另审查了构建脚本的分支命名。RC 增量没有改 Forge 依赖、主类、清单 classpath 或存档版本。
- 比较外层非目录条目，旧版 5,083，冻结版 5,161，RC 5,164。旧版到 RC 新增 83，删除 2，内容变化 38。冻结版到 RC 新增 3，变化 13。仅数外层类会漏掉 Minecraft 的二进制补丁。
- 解出两版各 1,470 个客户端和服务端补丁，逐项比较。旧版到 RC 的 735 个服务端补丁中有 31 个不同，冻结版到 RC 有 11 个不同，集中在 MinecraftServer、AnvilChunkLoader、ChunkProviderServer、RegionFile 及内部类。用原版 Minecraft 服务端副本核对每版 600 个有前置字节的校验和，应用全部 735 个服务端差分成功。
- 合并外层与应用补丁后的 class，旧版 5,767，RC 5,848。变化 67，增加 83，删除的两个是 HashedArrayList 的旧内部迭代器。对共同类逐项检查可见成员，新增 30 个公开或受保护的签名，原本类中声明的 `iterator()` 现在由 ArrayList 继承，S26 的 `compress()` 新增同步标记。普通虚方法解析仍可用，反射要求旧声明或依赖字节码形状的插件需要实测。
- 构建目录的非 server 接口 JAR 含桩方法。源码、测试和真实补丁分别检查，不能将桩当作运行代码。实际历史数据对读使用了从两份服务器补丁复原的 19 个 NBT 类。没有用重打包的服务器投放，也没有把原版或第三方代码放进仓库。

## 按风险划分的结果

1. **世界线程与退出**　不并行执行世界、TileEntity、Forge/Bukkit 回调、能量或物流。原文件线程仍排空，锁内维护队列及计数，锁外调用写回调。保留条件等待。Hodgepodge 在对照环境会把退回的 sleep 重定向为 yield。通知关闭不代表关闭重提交保护。原始写任务内部吞错、系统 I/O 无进展、外部插件自行持锁仍可导致保存不完整或停顿。
2. **NBT、区域与注册表**　生产候选关闭跨世界复用、异步压缩、重绑定和暂存扇区算法。保留普通原地写入，独立使用每流压缩器。开文件时检查头及分配边界，遇到显式错误记录目录，失败句柄拒绝重复写。会话锁失败不继续提交。拒绝带保存卸载不能撤回已经改写的数据，也不能自动恢复已从内存卸下的区块。常规保存仍可能按 Forge 原路径跳过写 NBT 抛异常的实体，底层异常必须当作故障处理。
3. **AE2**　已观察到有限电池电量变化不一定把区块标脏。推荐参数显式开启补写，JAR 裸启仍关闭。只对全量保存、本世界、仍加载、仍在当前索引中的精确 Chunk，且常规判定不需保存、含两个精确类型之一时生效。不触碰网络、不结算、不装载新区块。补写不清监听器新增的脏位，实体或方块实体编码出错时不以残缺数据覆盖上次干净的区块。额外写入会触发原保存回调，不覆盖第三方派生电池或所有 AE 持久化。关掉后旧错可复现。
4. **机制与调度**　保留原活动判定、间隔、强加载、队列及时间预算。原服务器或插件自己的策略照旧。紧凑索引关时也保护实例替换。默认关延迟卸载，放弃该实验对长停顿的改善，保留原版同步等待。遇到资源紧张和大量维度切换时仍需看最大刻、排空与 GC，不能只看分位数。
5. **插件和 Mixin**　检查了 Forge 变换、MobiusCore 注入点、PDP 就绪、同步任务计时和实际启停。字节码常量扫描只能发现静态引用。动态反射、热加载插件、原认证链、在线代理、跨服和真人会话不在上述证据内。不要试运行时同时升级 MOD、插件或 Java。
6. **观测**　新增窗口只传递数值。单写者、有限队列、固定卷数及独立异常处理。未完成的最后一个窗口和进程崩溃时在途统计可能丢失。若探针开销、磁盘或记录异常，先停止详细采样。详细日志可能含坐标，应仅管理员本机使用。

## 文件逐项记录

编号用于核对改动覆盖率，不代表执行顺序。开关状态以[参数表](参数说明.md)为准。

|序号|源码或整合补丁|审查结论及剩余风险|
|---|---|---|
|1|`forge/fml/src/main/java/cpw/mods/fml/common/FMLCommonHandler.java`|FML 写世界元数据前后进入和退出作用域。try-with-resources 在异常时也结束作用域。列表打包关闭时保持遍历和调用顺序。|
|2|`forge/fml/src/main/java/cpw/mods/fml/common/FMLContainer.java`|MOD、方块与物品 ID 的列表复用有改变序列化实现的风险。禁用打包后每个世界仍重新建快照，替换表、别名仍由 Forge 写。|
|3|`forge/fml/src/main/java/cpw/mods/fml/common/asm/transformers/deobf/FMLDeobfuscatingRemapper.java`|按字段签名把原版 Set 类型卸载队列映射到实时视图，保留 Bukkit LongHashSet。字段映射会影响字节码变换，需用实际 MOD 启动核对。|
|4|`forge/fml/src/main/java/cpw/mods/fml/common/registry/FMLControlledNamespacedRegistry.java`|新增注册表鉴别符与顺序校验接口。仅直接核验路径调用，不修改注册状态。|
|5|`forge/src/main/java/net/minecraftforge/common/ForgeChunkManager.java`|单次取票和空票复用分别关。保留原强加载票据查找、序列化和写盘，非空票据不做复用。|
|6|`forge/src/main/java/net/minecraftforge/common/util/AsynchronousExecutor.java`|新增待处理异步读查询。遍历主线程持有的任务表，覆盖完成但尚未回调的项。不可从工作线程调用。|
|7|`forge/src/main/java/net/minecraftforge/fluids/FluidRegistry.java`|流体列表打包关，保留 Forge 原迭代，避免跨 MOD 对代用列表的假设。|
|8|`patches/cpw/mods/fml/common/eventhandler/ASMEventHandler.java.patch`|两个构造器按需取方法名。仅对实际分派的精确世界/服务器事件计时，finally 结束计时，原取消和 receiveCanceled 规则保留。|
|9|`patches/cpw/mods/fml/common/eventhandler/EventBus.java.patch`|服务器已启动且明确开启世界监听器时才改分派路径。默认仍按原数组顺序调用，保持异常索引。|
|10|`patches/net/minecraft/nbt/CompressedStreamTools.java.patch`|GZIP 入口仅在允许的输出流、启用工作线程等条件下分流。候选配置不启用 Nut 并发压缩，原 MOD 自身的线程策略仍在。|
|11|`patches/net/minecraft/nbt/NBTTagCompound.java.patch`|GT 空标签扩容、按 Entry 直接写均关。避免标签顺序、迭代期间修改及 MOD 自定义 Map 兼容性问题。|
|12|`patches/net/minecraft/nbt/NBTTagList.java.patch`|仅内部打包列表用特化写法。关打包时仍用普通 NBT 列表，逐项调用写方法。|
|13|`patches/net/minecraft/network/play/server/S21PacketChunkData.java.patch`|S21 保留 volatile 发布完整压缩结果，先写长度，异常也释放信号量。单块异步压缩关，未测试所有客户端和 ProtocolLib 改包。|
|14|`patches/net/minecraft/network/play/server/S26PacketMapChunkBulk.java.patch`|S26 同步压缩入口，校验完成后发布数组。持锁期间不等压缩线程。保持串行结果，插件持锁重入和真实网络仍需核查。|
|15|`patches/net/minecraft/server/MinecraftServer.java.patch`|增加主线程计时、票据作用域和关闭钩子。自动保存判定仍由 autosavePeriod 和 tickCounter 控制。计时不能改变调用次数或吞掉原异常。|
|16|`patches/net/minecraft/tileentity/TileEntityHopper.java.patch`|漏斗先取一次 Owner，关复用时沿用原第二次查询和事件库存。插件可能包装或替换库存，不启用复用。|
|17|`patches/net/minecraft/world/World.java.patch`|Bukkit 构造经五参入口转交，仍解包原 handler。准入包装返回原布尔值，保留短路、时限、顺序及两次查待加入列表。查询统计、跨维追踪、容器和范围快路默认关。需另查 ASM 注入点。|
|18|`patches/net/minecraft/world/WorldServer.java.patch`|计时包围原保存动作。延迟卸载仅查询待执行方块刻、实体、事件队列，未取消任务。|
|19|`patches/net/minecraft/world/biome/BiomeDecorator.java.patch`|仅在同一 Thaumcraft 大魔法树生成器递归时隔离对象，finally 恢复外层现场。1.1 特定种子已复现卡死。反射依赖构造器，可能影响该异常生成路径，保留独立开关。|
|20|`patches/net/minecraft/world/chunk/Chunk.java.patch`|实体查询集合扩容只有试验开关且当前线程持有对应列表才延后，原顺序和实体筛选条件保留。|
|21|`patches/net/minecraft/world/chunk/storage/AnvilChunkLoader.java.patch`|GT 标签预留关。RC 失去会话锁即退出，准备或后台写出异常登记失败。仅补写 AE 时拒绝发布缺实体的半份 NBT。常规保存仍可能按 Forge 原策略跳过抛错对象。|
|22|`patches/net/minecraft/world/chunk/storage/AnvilSaveHandler.java.patch`|等待 I/O 被中断后先重试，排空后才清区域缓存，最后还原中断状态。写线程永久失去进展时仍可能等待，不能强行关闭文件。|
|23|`patches/net/minecraft/world/chunk/storage/RegionFile.java.patch`|非空短头拒开，部分尾扇区首次写入才补齐，读用 readFully。RC 对齐头也查保留扇区、重叠、零长度、扩展和越界。写错淘汰句柄并记失败。原地写仍非事务。|
|24|`patches/net/minecraft/world/chunk/storage/RegionFileCache.java.patch`|打开统一归口，缓存代际和淘汰后重绑定可选。守卫以缓存锁覆盖最终写入，可能与插件路径争锁，生产关闭。|
|25|`patches/net/minecraft/world/gen/ChunkProviderServer.java.patch`|原版字段视图、错误文本拆分、空维度请求入口、精确 AE 电池全量保存补写。仍先执行 needsSaving。RC 补写前核对当前索引和实例，保留监听器新标脏与常规同步保存失败的脏位。|
|26|`patches/net/minecraft/world/storage/ThreadedFileIOBase.java.patch`|同一队列监视器保护入队、退出、计数及等待。写回调在锁外，活动任务再次提交会续跑，线程异常唤醒等待者。保留条件等待，避免 MOD 把休眠改成持续 yield。回调内部吞掉的异常不等同于线程死亡。|
|27|`patches/net/minecraftforge/common/DimensionManager.java.patch`|自动卸载延迟、合并、分批均只作用于可选路径。延迟为零走原显式队列。手动/插件卸载、停服仍可能同步等待全局 I/O。|
|28|`patches/net/minecraftforge/common/chunkio/ChunkIOExecutor.java.patch`|按 World 对象身份查待处理区块读，调用方限定主线程。没有把 Forge 回调并行化。|
|29|`src/main/java/io/github/crucible/nut/ActiveChunkMap.java`|稀疏活跃表使用 Trove 内部槽和 BitSet，具体实现和序列化存在兼容性依赖。RC 退回原表。|
|30|`src/main/java/io/github/crucible/nut/BukkitWorldInit.java`|为原版构造器注入提供临时参数包装。方法委托给原保存处理器，核心在构造时解包。第三方构造器 Mixin 仍可能看到临时对象。|
|31|`src/main/java/io/github/crucible/nut/ChunkDeflater.java`|串行默认走原 DeflaterOutputStream。并行按大小分流，只有所有切片成功回收才归还缓冲。取消不是所有权屏障，生产不借用。|
|32|`src/main/java/io/github/crucible/nut/CompressionActivity.java`|压缩任务时间用同一把小锁做累计，关闭时不采集。没有用统计结果决定跳过保存。|
|33|`src/main/java/io/github/crucible/nut/EmptyTicketFiles.java`|只可能跳过内容逐字节相同的空票文件写入，仍有读写间窗口。RC 关闭。|
|34|`src/main/java/io/github/crucible/nut/EmptyWorldUnloads.java`|空维度计时按世界实例、玩家、票据、异步读取和事件复核，过期可取消。可能增加驻留/事件时序变化，生产关闭延迟。|
|35|`src/main/java/io/github/crucible/nut/EnergyCellSave.java`|只识别标准及致密能源元件两个精确类名。不调用能源接口，不跨刻缓存。补写的 ThreadLocal 按对象身份嵌套恢复。额外扫描及保存事件有成本，不覆盖其它储能实现。|
|36|`src/main/java/io/github/crucible/nut/EntityQueryLists.java`|选择器和碰撞盒匹配时才减少预分配，ThreadLocal 还原前一个列表。生产禁用，避免嵌套查询干扰。|
|37|`src/main/java/io/github/crucible/nut/PacketCompression.java`|网络线程池仅在 1 至 2 工作者时建立。有限信用量、快照比对和结果槽，未命中走原压缩。有客户端并发或改包风险，关。停服不把异步结果作为存档依赖。|
|38|`src/main/java/io/github/crucible/nut/PacketInputs.java`|私有输入槽以 CAS 交接和回收，关闭标志防复用。仅配合包压缩启用，生产无缓冲池。|
|39|`src/main/java/io/github/crucible/nut/ParallelEstimate.java`|只累计基于耗时的理论下界，不创建并行世界任务。生产关闭。|
|40|`src/main/java/io/github/crucible/nut/ParallelGzip.java`|GZIP 池至多四个 daemon，队列两倍线程数，单段等待两秒后可退回串行。CRC、字典和异常回收复杂，闲置超时不能代替写屏障。生产工作者置零。|
|41|`src/main/java/io/github/crucible/nut/ProfileWindow.java`|有限容量的维度、类别、坐标、监听器表，容量满时计漏样。详细诊断会产生坐标信息，默认关，禁止外传。|
|42|`src/main/java/io/github/crucible/nut/RegionCommit.java`|暂存和重绑定均关。RC 独立于两种开关记录普通打开和写入失败，按规范目录阻止带保存卸载，本进程内不自动清除。无法确定归属或记录超限时保守阻止，需维护排障。|
|43|`src/main/java/io/github/crucible/nut/RegionHeader.java`|4096 字节扇区、8192 字节头。非对齐尾检查载荷边界和重叠。批量头关仍拒绝不完整头，普通对齐文件并未逐块全量解压。旧读路径中坏编码或 I/O 异常可能返回空，后续可能重生成。须离线验证所有压缩载荷。|
|44|`src/main/java/io/github/crucible/nut/RegistryBatch.java`|核对实际注册顺序、名称和反查 ID，改变即失效。跨世界复用与第三方变换并用仍有代用对象风险，关闭。|
|45|`src/main/java/io/github/crucible/nut/RegistryHandoff.java`|弱线程引用、单槽交接、15 分钟和最多八轮边界。当前不跨轮复用。保存间隔长于该阈值时不会获益。|
|46|`src/main/java/io/github/crucible/nut/SaveLists.java`|MOD/流体名称与版本表按值核对，失配恢复普通编码，依赖原迭代次序。关闭打包与流式比较。|
|47|`src/main/java/io/github/crucible/nut/ServerEvents.java`|只对主线程整服事件累计分段及处理器热点。全量计时会扰动短回调，按需短开。|
|48|`src/main/java/io/github/crucible/nut/SharedChecksum.java`|CRC32 拼接用 volatile 发布、按字节矩阵移位。未就绪按原字节算。该路径不在生产推荐参数内。|
|49|`src/main/java/io/github/crucible/nut/TickPacing.java`|仅实验逐刻时钟校准，依赖原始序列。生产不用。|
|50|`src/main/java/io/github/crucible/nut/TickPeaks.java`|保留普通和自动保存慢刻的阶段明细，包含采样位置、方法和同步任务类名。只用于短时本地诊断。|
|51|`src/main/java/io/github/crucible/nut/TickProfile.java`|主线程采样，双缓冲交给一个守护线程。无空缓冲丢窗，不阻塞世界。精确 GT 类才尝试读编号。报告可能滞后或在异常退出时不完整。|
|52|`src/main/java/io/github/crucible/nut/TickSeries.java`|原始序列记录会加大日志量，仅隔离实验。|
|53|`src/main/java/io/github/crucible/nut/TickTrial.java`|同进程分组试验要求专用目录、标记和监听条件，允许切换行为。交付脚本禁用全部 lab 参数。|
|54|`src/main/java/io/github/crucible/nut/TickWindow.java`|原普通刻 P95/P99 排除自动保存。RC 可选向独立写者提交所有完成刻的数字快照。旧日志口径保持，不拿 MSPT 反推 TPS。|
|55|`src/main/java/io/github/crucible/nut/TileChecks.java`|仅观察方块实体准入结果与用时，不参与布尔判定。按需启用。|
|56|`src/main/java/io/github/crucible/nut/TileQueries.java`|采样查询分类型累加，归属按当前主线程采样边界处理，不把查询迁入后台。|
|57|`src/main/java/io/github/crucible/nut/TrialAllocations.java`|分配对照依赖 ThreadMXBean，缺计数器可能异常。隔离试验专用，生产关闭。|
|58|`src/main/java/io/github/crucible/nut/UnloadQueueView.java`|Set 视图在原版与 Bukkit 坐标编码间转换，映射至原集合，保留迭代删除。对内部哨兵值有条件限制。|
|59|`src/main/java/io/github/crucible/nut/WorldLinks.java`|最多 256 对维度依赖样本。仅测读取，不能据此认定维度可并发，默认关闭。|
|60|`src/main/java/io/github/crucible/nut/WorldListeners.java`|分派优化未有稳定收益，关闭。仍按 Forge 原优先级调用。|
|61|`src/main/java/io/github/crucible/util/HashedArrayList.java`|修复 clone、迭代器、索引和子列表的集合一致性。保留混合批量插入语义，普通 iterator 由 ArrayList 继承。反射查本类声明或旧私有内部类仍有兼容风险。不是并发集合。|
|62|`src/main/java/net/minecraft/nbt/NutItemData.java`|写时分离的列表和不可变编码仅在复用时出现。第三方对具体 List 类型和访问的假设难穷举，禁用入口。|
|63|`src/main/java/net/minecraft/util/NutRegistryCheck.java`|只对预期精确集合类型逐槽查验。依赖 Forge 内部结构，未启用。|
|64|`src/main/java/net/minecraftforge/cauldron/CauldronHooks.java`|拆分配置首次初始化、强加载和卸载判定，保留原活动、时间余数、票据与最近访问条件。间隔快路关，不改配置或更新频率。|
|65|`src/main/java/net/minecraftforge/cauldron/configuration/WorldSaveBatch.java`|保留原有自动保存合并同一配置对象写入。新增线程本地范围、嵌套恢复和分段计时。关闭跨轮、跨世界元数据复用及票据比较，不改变保存频率。|
|66|`src/main/java/org/bukkit/craftbukkit/v1_7_R4/CraftServer.java`|保留取消语义，自动路径复核异步读，锁失败或已登记该世界的 Anvil 错误时拒绝带保存卸载。不能阻止其他插件主动不保存卸载、掉电或子任务自行吞错。|
|67|`src/main/java/org/bukkit/craftbukkit/v1_7_R4/block/CraftChest.java`|新增箱子包装身份核对，只在漏斗复用开启时被调用。|
|68|`src/main/java/org/bukkit/craftbukkit/v1_7_R4/block/HopperOwners.java`|只接受主线程、同一世界和实体的精确原版箱子，生产不复用。实验观察计数关闭。|
|69|`src/main/java/org/bukkit/craftbukkit/v1_7_R4/scheduler/CraftScheduler.java`|只给已进入的同步调度任务加可选计时和 finally 收尾，仍调用一次 task.run()。|
|70|`src/main/java/org/bukkit/craftbukkit/v1_7_R4/scheduler/CraftTask.java`|仅以实际任务类名称归因，不读取任务业务数据，详诊关。|
|71|`src/main/java/thermos/wrapper/ChunkBlockHashMap.java`|RC 将替换与延迟移除的实例身份校验从 compact 分离。两种模式都保护大小和缓存一致性，仅紧凑模式可回收未暴露空桶。槽缓存关。|
|72|`src/main/java/io/github/crucible/nut/TickMetrics.java`|RC 新增。数字窗口由独立守护线程写入 8 个最多 2 MiB 的 CSV，最多等待 4 窗。检查目录、文件类型、表头和结尾，锁失败尝试其他卷。I/O 失败不会进入游戏或存档队列。|
