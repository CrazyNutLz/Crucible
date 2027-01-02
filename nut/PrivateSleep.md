# Crucible Nut 1.9 private dimension suspension

The default is off. This feature intentionally stops production in an empty, severely thrashing private world. Do not count suspension as an equal-work throughput improvement. It does not repair the underlying network boundary or intervene while people are present.

## Configuration

Use JVM properties before the server JAR. Restart to change configuration.

| Property | Values | Meaning |
| --- | --- | --- |
| nut.privateSleep | off (default), observe, auto, recover | off disables hooks. observe reports sustained churn without writing recovery hints. auto enables checked unload and visit recovery. recover processes outstanding hints on entry without scheduling new suspensions. |
| nut.privateSleepIds | empty (default) | Explicit comma-separated list of positive decimal dimension IDs greater than one. Up to 128 entries. An empty set scopes nothing. |

Start with observe. The ID list alone cannot qualify a public dimension. The auto and recovery paths require PersonalSpace 1.0.42, Railcraft 9.17.39 ServerUtilities 2.5.12 and Hodgepodge 2.7.229. Revalidate version, provider, save folder and admission hooks on upgrades. Unsupported or mixed effective tickets, including SU tickets, are excluded. Unknown versions and these tickets must never motivate removing checks.

## Evidence and action

The main thread samples the original Forge chunk load/unload sites without registering a mod. After a 30-tick warmup, the same leading coordinate must recur in three consecutive 60-tick windows. Each window requires eight or more reloads within six ticks of unload, at least six expensive associated ticks, 900 ms of associated cost and 2,400 ms of total world cost. Single samples are capped at 250 ms. Counts are bounded to 4,096 distinct unloaded positions per window. Nonempty worlds and overflow reset the evidence. Association with a costly world tick is a heuristic. There is no last-login, owner-online or region timestamp criterion.

Only a complete set of 1 to 64 loaded passive anchors with player tickets and 3 by 3 coverage qualifies. A candidate must survive main-thread occupancy, identity, spawn, queued work, write failure, ticket and post-save checks. The normal Bukkit save and Forge unload events still run. Loaded chunks are marked for a full save. After the normal drain the guard requires Hodgepodge WorldDataSaver.flush and full NBT equality with this save attempt. Identical bytes can legitimately retain their old modification time. A failed final check leaves the instance attached. Failed states can disarm further attempts for the process lifetime. Look for [NutSleep] in the normal log.

A versioned, checksummed nut-private-sleep.v1 beside forcedchunks.dat retains only dimension and anchor positions. Back it up and restore it together with its matching world. Do not transfer it between worlds, replace forcedchunks.dat, clear claims or synthesize tickets. At real player admission the existing anchor chunks are checked and loaded. At the next world tick, a pending watcher removal is reconciled once. Only the recorded passive anchor positions are eligible for a single admission through the ordinary device update path. Railcraft decides whether to issue tickets. The marker is consumed only after checking coverage. A cold provider can exist without reactivating the devices. An arbitrary background lookup does not call the admission hook.

## Rollback and limitations

Preserve a consistent stopped-server backup before testing, including global files and recovery markers. To withdraw auto, use recover with the same IDs and supported versions, then verify each outstanding world by actual entry, ticket coverage, production and a clean save. Investigate any leftover marker before switching to off or reverting to the previous JAR and matching startup pins. Earlier builds cannot interpret pending hints. For inconsistent assets restore the entire matching snapshot. Never merge a prior dimension with newer global energy data.

A plugin requiring an already resident world may fail to initiate entry. Validate actual login and transfer routes, cold startup, cancellation, real user permissions, remote cross-world services, and end-to-end production on each deployment. Simulated admission does not certify a client connection. Save and world teardown may themselves be expensive. This is a scoped mitigation. Do not enable globally.