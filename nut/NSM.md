# 核心只读摘要 v1

本分支基于 1.8 RC.2，制品标识为 `1.8.1-nsm.1`。仅在隔离环境联合验证，未发布为生产升级。独立运行无需安装桥接。关闭调用或换回 1.8 RC.2 即可取消这项集成。旧核心缺少方法时显示“暂不可用”。

在服务端主线程按需调用 `io.github.crucible.nut.NutDiagnostics.nutSnapshotV1()`。这是公开静态无参方法，返回 JSON 字符串。根字段为 `v=1`、`source=core`、`version`、`sampledAtMs`。时间采用 Unix 毫秒，建议两次普通查询至少间隔 5 秒。对每次进程运行独立计数。读取不会发起保存、刷新、轮询或获取世界对象。

| 字段 | 解释 |
|---|---|
| window、windowAtMs、windowTicks、meanMs、p95Ms、p99Ms、maxMs、tps、over100、saveTicks、droppedWindows | 复用 TickMetrics 后台排序结果，与 ticks CSV 同为全刻，含保存。序号从本次进程开始，droppedWindows 是累计丢窗。TPS 取刻结束间隔，短窗可高于 20。没有有效样本时省略整个窗口 |
| savePhase、saveId | 外层 WorldSaveBatch 状态。首次批次前为 unknown。saveId 是最近启动的批次编号，嵌套和卸载专用作用域不另计 |
| lastSaveId、lastSaveAtMs、lastSaveMs、lastSaveOk、worlds | 最近结束的外层批次，可能早于当前批次。时长对应 worldPassMs，不含玩家和其他保存路径。未完成、配置抛错或 GT 停机回调报告失败时为失败 |
| gtStopFailures、ocSweepRequests、ocSweepFolded | 仅在对应流程可观测时提供。不要将缺失填为零 |
| gzipFallbacksTotal、gzipTimeoutTotal、gzipWorkerFailureTotal | 最近成功计时批次结束时取得的进程累计值。超时、工作线程失败已包含在总回退中 |
| lastFlushAtMs、lastFlushMs、lastFlushOk、lastFlushInterrupted | 最近完成的 IO 屏障。新屏障开始时撤销旧证据。中断后重试完成可能同时报告完成和发生过中断 |

窗口要求原有 `nut.tickHistory` 和有效的 `nut.tickReport`。超过 180 秒的窗口隐藏。关闭 `nut.saveTimings` 时省略批次耗时和压缩快照，关闭 `nut.flushTimings` 时不提供屏障证据。询问状态无需打开详细剖析。没有新增定时器、线程、文件格式或对外服务。结果仅为观测，无法证明所有写入完成、磁盘持久性、重启读回或允许停服。停机末段通常无法查询，结合本次运行的退出码和本地日志复核。

## 隔离验证

对构建后的服务端 JAR 运行 `python nut/tests/unit.py <server.jar> <libraries>`。新增用例覆盖含 2.3 秒保存的全刻窗口、过期与嵌套、异常退出、配置异常原样传播、GT 停机失败和重叠屏障。使用同一批五组件实测，六个可读窗口和三次世界批次逐项对照通过。第七个 CSV 窗口在最后一次查询之后才可用。解开两代 Pack200 后，1,470 个条目内容一致。隔离测试未验证生产负载。

[GTNut](https://github.com/CrazyNutLz/GTNut/blob/nsm/readonly-v1/NSM.md) · [AENut](https://github.com/CrazyNutLz/AENut/blob/nsm/readonly-v1/NSM.md) · [eBackup](https://github.com/CrazyNutLz/eBackup/blob/nsm/readonly-v1/NSM.md)
