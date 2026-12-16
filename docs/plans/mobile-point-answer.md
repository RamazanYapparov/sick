# Submit a Point Answer on a phone

**Implemented for regular and final rounds.** See
[ADR 0008](../adr/0008-phone-point-answers.md) and the
[phone protocol](../phone-protocol.md). The two-phone check below remains
a release task.

## Player and host experience

- In regular rounds, a Buzz or Host Pick gives the Answering Player access to
  the unmarked image. Keep the existing spoken fallback if a phone is unavailable.
- In finals, each finalist marks the same image independently during answer
  collection. Keep all points private until the host reveals each answer.
- A tap places a marker. Another tap moves it. Allow zoom and pan for precise
  placement, with a separate Submit button. Preserve the draft through rotation,
  timer updates and pause. Show pending and submitted states.
- Show the host the submitted point and the Pack's target and radius with
  distinct markers. Suggest a verdict and let the host decide. During final
  review, the Shared Display reveals only the current player's point. Show
  the target publicly when the correct answer is shown. A reopened regular
  Buzz Window must give the next player a clean image.

## Implementation

1. **Use the same image as the desktop.** `Answer.Point.image` refers to the
   first question image. Check `SiqPack.open` fixtures for multiple images,
   local and remote sources, missing images and optional aspect ratios.
   Share the image orientation and aspect ratio used by the desktop renderer.
   Keep an unmarked image separate from the desktop overlays.
2. **Limit image delivery.** Extend the eligible player's `PhoneView` with a
   short-lived, opaque reference to that image for this session and attempt.
   Serve the bytes through a bounded HTTP route. Resolve only references issued
   by the host. Never accept a client-supplied path or remote URL. Invalidate
   access on attempt end, player removal, reset and Pack replacement. Disable
   persistent caching. Keep lookup, decoding and resizing outside the engine
   lock. Avoid sending image bytes in WebSocket snapshots. Keep `server`
   independent of Compose and respect the lifetime of `OpenedPack`.
3. **Map a tap to image coordinates.** Undo pan and zoom and subtract the
   fitted image's offsets. Ignore taps in the margins. Divide by the rendered
   image width and height to obtain fractions from the top left. Store the
   draft in those units so resizing preserves its position. Send only the
   current attempt and normalized coordinates in the answer command.
4. **Validate and judge.** Reuse the final answer submission path and any
   existing regular submission support. In `GameEngine.process`, check the
   player, phase, question, attempt, pause state and answer kind. Require
   finite coordinates in [0, 1]. Accept at most one submission per player
   per attempt. Keep the target and radius on the host. For image dimensions
   `w` and `h`, compare `hypot((x - targetX) * w, (y - targetY) * h)`
   with `deviation * min(w, h)`. Include the boundary. Use the same geometry
   for the desktop overlay and suggested verdict.
5. **Integrate timing and reveal.** Stop the regular answer timer on accepted
   submission while awaiting judgment. In finals, leave the timer running
   for other players. Reconnect from authoritative submission status without
   resending. Clear stale drafts and image references. Use `audienceViews`
   for visibility and `QuestionPlayback` for timing. Reuse host scoring,
   final stake settlement and existing Reaction Time rules.
6. **Document image access.** Update [the protocol](../phone-protocol.md),
   [CONTEXT.md](../../CONTEXT.md) and README. Record the narrow exception to
   [ADR 0005](../adr/0005-reactive-phone-websocket.md) and the limits of
   name-based identification. Check image decoding against
   [ADR 0004](../adr/0004-avif-decoded-by-imageio-reader.md).

## Verification

- Test portrait, landscape and square images, letterboxing, zoom, pan,
  rotation, corners, radius boundaries, zero deviation and malformed points.
  Confirm that the same point aligns on phone, host and Shared Display.
- Test stale references, player removal, Pack replacement, failed image
  delivery and reconnects. Inspect phone responses for target coordinates,
  radius, answer overlays, other players' points and local paths.
- Exercise a regular rejection followed by another Buzz, Host Pick, pause,
  timeout races and host override. Play a final with two different points
  and one missing answer. Verify private collection, ordered reveal, and
  exactly one score update per judged answer.
- Run the module and phone JavaScript tests. Verify touch interaction,
  image loading and rotation on two physical phones before release.

## Decisions

- A finalist can retry an image load while the timer continues. An unsubmitted
  point counts as missing. There is no written fallback in a final.
- Use the displayed bitmap's proportions. Without a positive radius the host
  judges without a suggestion.
