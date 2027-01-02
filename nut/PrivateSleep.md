# Crucible Nut 1.9 private dimension suspension

The default is off. This feature intentionally stops production in an empty, severely thrashing private world. Do not count suspension as an equal-work throughput improvement. It does not repair the underlying network boundary or intervene while people are present.

## Configuration

Use JVM properties before the server JAR. Restart to change configuration.

| Property | Values | Meaning |
| --- | --- | --- |
| nut.privateSleep | off (default), observe, auto, recover | off disables hooks. observe reports sustained churn without writing recovery hints. auto enables checked unload and visit recovery. recover processes outstanding hints on entry without scheduling new suspensions. |
| nut.privateSleepScope | listed (default), all-private | Match an explicit set or all eligible PersonalSpace worlds. |
| nut.privateSleepIds | empty (default) | Comma-separated decimal IDs greater than one. In listed mode an empty list selects nothing. |
| nut.privateSleepExcludeIds | empty (default) | Veto new suspensions. Recovery of selected worlds stays available. |
| nut.privateSleepCooldownSeconds | 30 (default) | 30–3600 seconds between completed attempts and the next unload, server-wide. |

Start with observe. A configuration error empties the selection. Automatic suspension and recovery require PersonalSpace 1.0.42, Railcraft 9.17.39, ServerUtilities 2.5.12, Hodgepodge 2.7.229 and the SU admission hook in the RFB startup path. A positive ID alone is insufficient. Both the exact provider and its PERSONAL_DIM_ save directory must match. Revalidate all bindings on upgrades.

## Evidence and action

The main thread samples the original Forge chunk load/unload sites without registering a mod. After a 30-tick warmup, the same leading coordinate must recur in three consecutive 60-tick windows. Each window requires eight or more reloads within six ticks of unload, at least six expensive associated ticks, 900 ms of associated cost and 2,400 ms of total world cost. Single samples are capped at 250 ms. Counts are bounded to 4,096 distinct unloaded positions per window. Nonempty worlds and overflow reset the evidence. Association with a costly world tick is a heuristic. There is no last-login, owner-online or region timestamp criterion.

When several candidates qualify, the highest current correlated cost wins. The guard rechecks at the end of world processing. Busy worlds and pending SU updates require fresh evidence after 60 to 480 ticks of backoff. The eligibility checks cover occupancy, world identity, spawn rules, pending IO, world events and prior save failures. Only a consistent set of ordinary Railcraft world anchors, passive anchors and SU tickets is eligible. Each anchor must have exact 3 by 3 coverage and match its device and ticket type. At most 512 anchors can be recorded. SU-only worlds are supported. Unknown or stale ticket sources prevent suspension.

The 1ae5f67 build also checks the enabled eBackup plugin's atomic backup state on the main thread before any new detach. An active backup causes deferral and requires fresh churn evidence. An installed plugin with unrecognized state disarms the candidate. This prevents the guard from invalidating a pending eBackup world snapshot. Entry recovery is never blocked. This check does not turn a live ZIP into a transaction across dimensions or external services.

The normal Bukkit save and Forge unload events still run. Loaded chunks are marked for a full save. After the normal drain the guard requires Hodgepodge WorldDataSaver.flush and full ticket NBT equality with this save attempt. A rejected final check leaves the world attached. Permanent failures disarm further attempts for the process lifetime. Look for [NutSleep] in the normal log.

The nut-private-sleep.v1 sidecar now uses a V2 payload with a checksum, world ID, anchor positions and types, SU presence and a SHA-256 fingerprint of forcedchunks.dat. Existing V1 hints remain readable for entry but cannot establish cold suspension. Always back up the matching world and globals together. Never edit tickets or move the marker between worlds.

Only after detach does the guard retire stale SU runtime associations. It preserves the claim and its configured load flag. During suspension a narrowly scoped in-memory SU hook defers force requests for this world. A background provider initialization with an intact V2 record defers Forge ticket replay and an empty ticket save. This is not a general ban on chunk reads. Other services may still access the world.

PlayerManager admission checks existing anchor chunks. On the next world tick the recorded positions get one opportunity to run their normal device logic. Railcraft decides whether to issue tickets. SU recalculates live eligibility. The guard checks coverage after three world ticks, then up to twice more at 20-tick intervals. Only confirmed coverage consumes the marker. A missing device, damaged proof, failed refresh or partial recovery requires operator review. Never interpret a disarmed warning as successful restoration.

## Rollback and limitations

Preserve a consistent stopped-server backup before testing, including global files and recovery markers. To withdraw auto, use recover with the same scope and IDs and supported versions, then verify each outstanding world by actual entry, ticket coverage, production and a clean save. Investigate any leftover marker before switching to off or reverting to the previous JAR and matching startup pins. Earlier builds cannot interpret pending hints. For inconsistent assets restore the entire matching snapshot. Never merge a prior dimension with newer global energy data.

A plugin requiring an already resident world may fail to initiate entry. Validate actual login and transfer routes, cold startup, cancellation, real user permissions, remote cross-world services, and end-to-end production on each deployment. Simulated admission does not certify a client connection. Save and world teardown may themselves be expensive. Use all-private observation first. Validate actual recovery and operational dependencies before authorizing automatic suspension.