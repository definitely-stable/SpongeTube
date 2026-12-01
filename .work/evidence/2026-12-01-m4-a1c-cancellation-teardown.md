# M4-A1c cancellation teardown checkpoint (not acceptance)

Source 9f0fdb6645bbfc8295acb32223cd6345fb07ce70; workflow 46302399398,
job 141470036609, downloaded artifact 15326344131 (source SHA confirmed).
N0 JUnit 2/2 pass, independent origin/SQLite oracle 4 requests, 9941333 us.
N4R one REQUEST_BLOCKED (requestId 8) and no gate restore until failure cleanup.
JUnit timeout 60000 ms. Logcat:
- 19:49:09.139 disable requested from FILLING
- 19:49:09.140 Activity STOPPED
- 19:49:09.152 cleanup begins
- 19:49:09.335 recovery and broker closed
- 19:49:09.379 extent store closed
- no cleanup complete log; test times out.

The two sequential NonCancellable+dispatcher context switches allow prompt
cancellation when returning from IO to the already-cancelled session.
Candidate fix: one outer NonCancellable context; nested IO returns to
non-cancellable caller dispatcher; then publish terminal state before mutex
release. Test actual helper with cancellation before/during closure, runtime
and storage exceptions. Keep physical Android test and oracle unchanged.

Other exact-head failures: F1 Android 46302399227 implementation-module
resolution (residual availability risk after #200); Android Smoke
46302399219 system provider settings unavailable during APK install.
These are independent of the observed M4 lifecycle failure. Main scheduled
network harness 46453425619 failed emulator preparation. No speed or VPN claim.

Status PENDING CI. Require actual N4R PASS and all relevant exact-head checks.
