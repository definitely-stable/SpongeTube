# Compose plugin resolution incident (#199)

## Observed
At PR #195 head 9cfe159c0c893f7c754340458b3285745786c870, all eight failed
jobs across six workflows reported inability to resolve the Compose
plugin marker 2.2.10. The M4 UI job ran 21 host oracle tests successfully,
then failed before Android execution. Earlier jobs reported strict marker
POM verification failure. Exact cause of the differing responses is unknown.

## Candidate
The published Maven Central marker declares a single implementation dependency
on org.jetbrains.kotlin:compose-compiler-gradle-plugin:2.2.10:
https://central.sonatype.com/artifact/org.jetbrains.kotlin.plugin.compose/org.jetbrains.kotlin.plugin.compose.gradle.plugin/2.2.10

Gradle supports mapping a plugin ID directly to its implementation module:
https://docs.gradle.org/current/userguide/plugins_intermediate.html

Use the requested catalog version and the existing pinned implementation
module/JAR, without changing versions, repositories or verification metadata.
The marker is no longer a required resolution hop. This is a candidate
mitigation, not evidence of upstream corruption or a proven root cause.

The new GitHub-hosted clean-home workflow observes both official marker
endpoints and Central module metadata (bounded read-only hashes, no response
bodies retained), then builds the real Android test target twice under strict
verification. Negative marker observations do not qualify or disqualify the
implementation; actual build and configuration-cache reuse are required.
Linux/Windows Verify and integration regressions remain required. Revert the
settings resolution rule if the direct path fails or changes implementation
identity. No change to application code or M4 acceptance definitions.

## Status
PENDING_CI. Do not claim successful clean-cache resolution until exact-head
artifacts and build outcomes have been reviewed.
