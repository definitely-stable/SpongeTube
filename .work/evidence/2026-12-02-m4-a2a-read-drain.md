# M4-A2a.1 read-session drain — candidate

Previous head 75a5de56da7e9ab0092eb3d7ae9008710cd3ea5e: standalone
Android Smoke 46712132414 job 142874183906 artifact 15522523825 failed
ExtentStore.close with active operations; cached seek summary already
reported 0 -> 30 s position, 120 -> 90 s reserve, generation 0 -> 1.
Same-head canonical M2 Android smoke job 142877097711 artifact 15522494756
passed the same cached seek. Failure is nondeterministic; the exact active
storage operation was not identified in old evidence.

Runtime previously closed only recovery/broker, without a read-session
drain. A loader interruption can return before asynchronous cancellation
cleanup. Candidate adds atomic session registration/admission closure,
single-operation finalization, unconfined blocking continuation (no extra
dispatch for non-suspending reads), and bounded drain after remote shutdown.
Timeout fails closed with active IDs. No store guard or network policy
changes. Four deterministic JVM tests include gated IO cancellation,
idle close, drain timeout/late close and concurrent shutdown.

Android evidence now retains OPEN/CLOSE and fetch traces, shutdown status,
immediate seek/release, and verifies reopened seeded IDs; cached-seek
success document is emitted only after teardown and reopening. Existing
M1 and N0/N4R regression gates remain. No performance claim, no claim of
precise original root cause or independent full SHA/SQLite verification.

PENDING_CI.
