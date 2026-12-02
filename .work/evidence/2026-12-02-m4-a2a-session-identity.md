# M4-A2a.2 — draft dependent candidate

Base is #203 exact head 23450b7fc1abd4efe286323400e7ee971489cea4.
Linux Verify artifact 15534595905 and Windows artifact 15533915897 show
PlaybackReadDrainTest 4/4 on both, no failures or skips; Windows timeline
tests 6/6. Android on the preceding revision passed. Current-revision
Android and full regression acceptance remain pending at creation.

Separate dependent draft to preserve #203 exact-head CI and isolate
session identity review. No merge or product activation until #203 is
accepted in main and this branch is updated and fully verified.

Managed session creates player and timeline from one runtime and immutable
manifest/requirements; rejects foreign asset, missing inline manifest and
unknown timed representation. Public API does not expose a raw mutable
player. Runtime ownership transfer is a caller contract, not global
exclusivity enforcement. Actual selected tracks require later mapping.
Close is serialized/non-cancellable, binding -> player -> runtime, with
failure propagation and caller-owned store kept open on failure.

Cached-seek test moved to managed session and extended with negative
identity/lifecycle checks while retaining JUnit, physical no-fetch,
coverage rebase, close/drain and persisted ID assertions. No new dependency
or performance claim. PENDING_CI / DEPENDENCY HOLD.

## Prior-head Android checkpoint

Draft head bb7aa79407b389ef780cf891783b1a46be1641f9: Android Smoke
46733354246 artifact 15535162859 inspected. Exact source SHA, JUnit 1/1,
sessionIdentityChecksPassed true, 120s -> 90s reserve at 30s seek,
generation 0 -> 1, 10 OPEN/10 CLOSE, 8 LOCAL_SERVE, no fetch events,
store shutdown/close/reopen true, 27/27 seeded extent identities.
Verify Linux failed Compose resolution; E0 failed during direct-path
instrumentation. Draft is not accepted. Parent #203 reconciled with
accepted #201 main; no overlapping session source edits. Re-run draft
checks on updated parent and retarget only after #203 squash acceptance.
PENDING_CI / DEPENDENCY HOLD.
