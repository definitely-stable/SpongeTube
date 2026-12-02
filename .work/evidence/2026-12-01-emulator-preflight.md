# CI emulator preflight reliability — candidate

Observed on #195 head 16b1328083f85b651c43d3a8c4aa83e7b34185b1:
VPN Continuity 46512800518 / job 142180326151 failed installing emulator
with "Error on ZipFile unknown archive". Main 027f6526d498f550903eae5bfe25da3abf308598
scheduled Network Fault Harness 46453425619 / job 141971070587 failed with the
same SDK error downloading the API 36 Google APIs image. Earlier #195
Android Smoke 46302399219 / job 141470035784 failed APK installation because
the settings system provider was not ready.

Candidate: at most three sdkmanager attempts per missing/incomplete package,
180s timeout per attempt (10s kill grace), 5s/10s backoff, per-attempt logs.
Never download from another source, delete SDK directories, change pins,
or retry actual scenario tests. Require image payload and source.properties
instead of existence of an image directory. Require three consecutive
boot/package-manager/settings readiness observations within existing boot
deadline; retain readiness log. This is a startup guard, not proof that
services cannot later crash. Fake SDK/ADB host tests verify retry bounds,
missing files, provider errors and stability reset; real API23/34/36
regression jobs remain mandatory. No change to acceptance thresholds.

Status: PENDING_CI. Compose implementation lookup availability remains a
separate problem; no Gradle changes in this PR.
