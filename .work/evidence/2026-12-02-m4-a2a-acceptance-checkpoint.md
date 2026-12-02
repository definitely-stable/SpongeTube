# M4-A2a.1 exact-head acceptance checkpoint (pre-main reconciliation)

Head 23450b7fc1abd4efe286323400e7ee971489cea4:
- Linux/Windows Verify 46730196552: Read Drain 4/4 on both, previously
  failing interrupted loader case passes; Windows timeline tests 6/6.
  Retained artifacts 15534595905 and 15533915897.
- Android Smoke 46730196755 artifact 15534767740: source SHA verified;
  cached seek JUnit 1/1, 120s -> 90s reserve at 0s -> 30s playhead,
  generation 0 -> 1, 10 OPEN/10 CLOSE, 9 LOCAL_SERVE, 0 fetch events,
  runtime shutdown/store close/reopen true, 27/27 seeded extent identities.
- M1 Recovery attempt 2, M2 Canonical Acceptance, G3, F1, N4R and A1c
  passed. 57 active checks success, 3 failure, 6 expected skips.
- Remaining failures: network job 142945121944 and paired N2/N3 jobs
  142939317605/142939318198 all fail resolving Compose implementation
  before the scenarios. No claim of full prior-head acceptance.

Main now 408d4f0644609fe29870917061b3a9fd4794a0e9 accepts #201 emulator
preflight (37 active checks green, 8/8 host contracts). Reconcile both
Verify hunks: preflight tests and Windows host report retention. Functional
source and scenario criteria unchanged. Fresh exact-head CI required.
PENDING_CI. Session Identity remains dependent draft #206.
