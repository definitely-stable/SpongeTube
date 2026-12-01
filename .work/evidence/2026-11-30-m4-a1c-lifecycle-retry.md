# M4-A1c lifecycle retry checkpoint (not final acceptance)

PR #195 head 9cfe159c0c893f7c754340458b3285745786c870, workflow
45987394461 attempt 2, job 141138927150, artifact 15283667992.
Downloaded artifact source SHA matches the head. N0 independent oracle
PASS: 4 physical requests, 9941333 us persisted reserve, 0 repeat keys.
Host tests 21/21 passed. Lifecycle testcase failed in its first gate
command, before cancellation: Cleartext HTTP traffic to 127.0.0.1 not permitted.

Use localhost for Android control via adb reverse, retain N0 Android results
before the second Gradle invocation, require exactly one executed lifecycle
testcase before the independent origin oracle. No network policy relaxation.

Infrastructure #200 accepted separately: source fe8b3df67735cad7b1532b455aca7e37f0c9780e,
clean-home workflow 46196617498 artifact 15283418390; 25 active checks passed,
one skipped. Marker SHA differs between Central and Plugin Portal; pinned
Central implementation metadata matches. Main squash 027f6526d498f550903eae5bfe25da3abf308598.
Residual repository availability risk remains. No checksum changes.

Status: PENDING exact-head M4 CI. Prior N0 PASS is not new-head acceptance.
