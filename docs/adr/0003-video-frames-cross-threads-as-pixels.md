# A video frame reaches the display as pixels, never as a bitmap

libVLC decodes on its own video output thread and Compose paints on the UI thread, so the two must not share mutable pixels. The render callback copies the decoded frame into an array borrowed from a small pool and publishes it; the draw phase is the only place that writes the `org.jetbrains.skia.Bitmap` Compose paints, installing the newest frame there and returning its array to the pool.

The constraint is that Compose's `SkiaBackedCanvas.drawImageRect` copies the whole bitmap on every draw (`Image.makeFromBitmap`). A bitmap owned by the video thread is therefore read while that thread may have just re-installed or freed its pixels — `installPixels` allocates new pixel memory and releases the old — and the JVM dies in `_nMakeFromBitmap` with EXCEPTION_ACCESS_VIOLATION and no Java stack. That was the crash on every video question before this decision.

The published frame is read in the draw phase rather than in composition, so a new frame repaints the video node instead of recomposing the panel 30–60 times a second to change one image. Composition only tracks whether any frame has arrived, for the placeholder text.

## Considered Options

- **Hand Compose the video thread's bitmap** (`Bitmap.asImageBitmap()` while the callback re-installs it): the first implementation, and what crashed.
- **A fresh bitmap or image per frame**: safe, but a 1280×960 clip allocates ~5 MB per frame — hundreds of MB/s at 30 fps — that only the GC reclaims, and Skia memory is invisible to JVM heap pressure.
- **A lock around the bitmap, written by the video thread and read while drawing**: also works, but it stalls the video output thread for the length of a draw, and the draw phase gives us no hook to hold a lock.
- **Reuse one array with no hand-off**: avoided, because the video thread would overwrite pixels the renderer is still copying, which shows torn frames.

## Consequences

The display lags the decoder by at most one frame; frames the draw phase never sees are dropped instead of queued, so playback keeps up rather than falling behind. A frame costs two copies (decode buffer to pooled array, array to the bitmap) plus Skia's own copy at draw time, and the pool holds at most two arrays.

This rests on all three Compose phases running on one thread, which Compose requires of a `ComposeScene` anyway; anything that renders the same node from a second thread would break the invariant again. It also means the host window's muted preview and the Shared Display each run their own decoder and pool.
