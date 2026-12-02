# M4-A2a.1 follow-up — loader operation ownership

Exact head 8a51025181569af2b677dc77bcf6b19c36f8a7f2:
Android Smoke 46725365671 artifact 15532350067 inspected: exact source,
JUnit 1/1, 13 OPEN/13 CLOSE, zero fetch events, 27/27 seed IDs after reopen,
shutdown complete, reserve 120 -> 90 s at seek 0 -> 30 s. M4-A1c and N4R
regressions passed. Windows Verify 46725365914 job 142921711844 and Linux
M1 Recovery attempt 2 46725366224 job 142925260713 both failed the new
interruptedLoaderDoesNotReleaseDrainBeforeIoCleanup test. Logs only
reported outer runBlocking line 25; full assertion XML was not retained.
No precise root-cause claim for that failure.

Candidate replaces runBlocking(Unconfined) for actual IO with one
session-owned Deferred started UNDISPATCHED (inline until suspension),
resumable on Default. Loader waits on an interruptible completion latch;
on interrupt it cancels the Deferred and closes the session, with actual
cleanup still tracked by the registry. Caller-buffer access is guarded
against closure; lock is held only during synchronous read/copy. Test
keeps the original gated interruption/early loader return requirements,
explicitly checks cancellation at IO return, adds named assertions and
buffer sentinel. Retain Windows and M1 host JUnit reports even on failure.

PENDING_CI. No changes to storage guard, physical fetch ownership,
timeout thresholds or existing scenario acceptance. No claim of
performance improvement; async/latch overhead needs measurement later.
