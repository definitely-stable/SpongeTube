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
