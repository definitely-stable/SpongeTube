# M4-A2a: explicit timeline-bound reserve

The accepted M4-A1c lab uses a fixed playhead. This slice adds an opt-in
Media3 bridge binding for a prepared, single-item, fixed-requirement VOD
timeline; it does not change the existing debug Activity or enable a
production reserve scheduler.

- Create the binding on the player's application looper, after the player
  has a known duration. The caller supplies the reviewed requirement set
  matching the runtime asset and the Sponge manifest.
- Each explicit fill samples currentPosition in milliseconds, validates it,
  converts to microseconds and invokes the existing bounded runtime pass.
- The result identifies the plan's generation and sampled position separately
  from the refreshed durable coverage at the current position. Never interpret
  the historical execution report as reserve at a later playhead.
- Position discontinuity invalidates the generation and cancels its child
  coroutine; a caller controlling seek can also invalidate before issuing it.
  No automatic replacement is started. The busy slot remains until the old
  child terminates. The underlying broker retains shared playback ownership
  and already-published bytes under its existing contracts.
- Media item/timeline/tracks changes, player error, IDLE or ENDED invalidate
  the binding itself. Recreate it only with validated requirements; adaptive
  track mapping and multi-item/live/ad timelines are outside this slice.
- Call suspend close on the owner looper before releasing player, shutting
  down runtime and closing store. Close joins the child, not an independent
  worker. No timer, external downloader, automatic policy or new retry path.
- A2a proves explicit snapshot/rebase and local cached seek. The JVM
  coordinator tests cover cancellation and generation fencing; a physical
  in-flight seek/recovery experiment is a separate A2b gate. Cancellation is
  cooperative, not an assertion that an owner already admitted before the
  discontinuity cannot complete. No production YouTube or device speed claim.

## A2a.1 read-session drain

The runtime atomically registers each read session and closes admission
under the same lock at shutdown. A loader thread interrupted while a
suspend operation is returning from IO may leave cleanup still running.
The blocking read API starts a session-owned Deferred undispatched, then
uses its own dispatcher after suspension. The loader only waits for its
completion with an interruptible latch. Interruption cancels the Deferred
and requests close without discarding the cleanup context. Synchronous
caller-buffer access is serialized with close; a delayed continuation must
not write after the loader returns on interruption. Open/read remain
serialized; close requests finalization, and only the active operation's
finally (or idle close) releases the local handle and deregisters the
session. No forced close of a handle used by an active operation.

After recovery and broker shutdown, the runtime waits for the bounded
reserve executor and registered read sessions (10 s local drain budget).
Timeout reports active read IDs and is a failure, not permission to close
the store. Concurrent shutdown callers serialize. Callers must still
close timeline binding and release the player first; independent coverage
refreshes outside runtime passes remain caller-owned.

The cached seek Android case now additionally seeks immediately before
player release, checks balanced OPEN/CLOSE traces, zero fetch events,
successful runtime/store shutdown and reopens the store to check the
seeded extent identities. Success summary is written only after these
checks. The host checks traces and exact JUnit. This is not a full
independent SHA/SQLite coverage oracle or proof of physical in-flight seek.

## A2a.2 candidate: managed session identity

The public reserve entry point is now SpongePlaybackSession.create, which
creates the DASH player from the same runtime it uses for reserve passes.
The internal timeline constructor is not a public pairing API. The caller
supplies one reviewed fixed requirement set; asset, inline manifest and
timed representation presence are validated before player allocation.
No raw mutable Player or arbitrary MediaSource is exposed by this session.
This prevents accidental cross-runtime pairing through the new API; it is
not a security boundary or proof of actual selected Media3 representations.
Existing M1 player factory remains unchanged for existing callers.

The caller exclusively transfers runtime shutdown responsibility after
successful creation and retains store ownership. The session closes the
binding, releases the player and drains runtime on its owner looper in one
non-cancellable serialized close region. All cleanup errors are preserved;
failed close is terminal and never authorizes closing the store. A
creation failure leaves runtime shutdown with the caller. No automatic
reserve passes, ABR mapping, UI, or physical in-flight seek acceptance.

The existing cached seek Android scenario exercises the managed API,
rejects wrong asset, absent manifest and unknown timed representation,
checks use before prepare and after close, idempotent close, existing
reserve arithmetic, balanced read events, zero remote owners and reopened
seed IDs. Host requires the session check in the success summary.
