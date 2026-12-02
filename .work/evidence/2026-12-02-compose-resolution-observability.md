# Residual Compose resolution diagnostic candidate (#204)

Previous mitigation #200 bypasses the inconsistent plugin marker, but
implementation module resolution still fails intermittently. At #203
8a51025181569af2b677dc77bcf6b19c36f8a7f2, jobs 142921710886 (M1 Recovery)
and 142921710378 (M4-A1b F1) failed before scenario execution. Other same-head
jobs succeeded. Failed-job retries requested on the unchanged revision.

The existing diagnostic checked marker POM and Central .module only. New
schema v2 also observes implementation POM and .module at the configured
Google/Central/Portal endpoints and hashes pinned implementation variant
JARs from Central. An unpinned POM is explicitly UNPINNED, not trusted.
A 404 at Google can be expected, and all probe observations remain separate
from actual strict Gradle resolution. Response size, Content-Length consistency, cooperative read deadline checks,
network socket timeout, redirect allowlist and workflow timeout bound the
diagnostic. No new checksum, dependency version, repository configuration,
cache bypass, retry or test weakening. Clean-home build retains --info
diagnostics and configuration-cache reuse verification.

Twelve offline tests cover classification and exact checked-in pin selection.
PENDING_CI. This is diagnostic work, not a fix for upstream availability,
and a successful run does not disprove intermittent failures.

## Prior-head diagnostic result

77fc180edc63d4a052a724f0a61bc791f68e62dd: 23 active checks successful,
1 expected skip, all six active workflows successful after retries.
Dedicated run 46726994365 artifact 15532846946: 12/12 offline tests,
nine upstream observations; Central marker MATCH, Portal marker MISMATCH,
Google implementation POM/module 404, Central/Portal implementation POM
UNPINNED and .module MATCH, Central pinned variant JAR MATCH. Strict clean
build and cache reuse passed. Residual implementation failure not reproduced.

Reconciled with accepted #201 main 408d4f0644609fe29870917061b3a9fd4794a0e9.
No code overlap or diagnostic behavior changes; fresh exact-head checks
required before merge. PENDING_CI on new base.
