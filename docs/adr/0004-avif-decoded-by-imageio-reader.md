# AVIF images are decoded by an ImageIO reader, not by Skia

Pack images are decoded by Skia first, the way every other image already is. Only when Skia fails does the same call fall back to `javax.imageio.ImageIO`, where `io.github.nemanjastokuca:avif-imageio-native-reader` has registered an AVIF reader. The Skiko binary the app ships with (Skiko 0.8.4) cannot decode AVIF at all — `Image.makeFromEncoded` throws `IllegalArgumentException: Failed to Image::makeFromEncoded` — so packs made by current editors, which store question images as `.avif`, showed no image. Doing the fallback instead of switching decoders keeps JPEG, PNG, GIF and WebP on the existing fast path; the cost is that an AVIF image is read into a byte array once to be handed to both decoders.

The reader is LGPL 3.0, with libavif and dav1d under BSD 2-Clause. That is acceptable because sick is GPL 3.0, and the jar is an unmodified upstream artefact from Maven Central that the app only loads through ImageIO's service provider interface, so it stays separable and replaceable — the LGPL relinking condition is met by swapping the jar on the classpath. The natives for all supported platforms ship inside the jar and are redistributed under their BSD licence, which is recorded in `THIRD-PARTY-NOTICES.md`.

## Considered Options

- **A Skiko or Skia upgrade**: no released Skiko decodes AVIF, and moving to one that did would be a large, unrelated dependency change.
- **`io.github.awxkee:avif-coder`**: Android-only AAR, no desktop path.
- **`gotson/NightMonkeys`**: needs its natives placed on `java.library.path` and a JDK 22+ toolchain; this project targets 21 and is packaged with jlink.
- **`ghosthack/imageio-native` and `beint/glimt`**: built on the FFM API, so JDK 22 or 26 as well.
- **`Tim0x0/avif-imageio`**: GPL 3.0 and JitPack only, so no licence gain over LGPL for a non-central repository.
- **The `ustc-zzzz` reader alone**: the same LGPL reader without bundled natives, which would mean shipping and locating libavif ourselves.
- **Shelling out to ffmpeg or ImageMagick**: an external process and an install users would have to satisfy.

## Consequences

Every build carries roughly 7 MB of native libraries for Windows, macOS and Linux on amd64 and arm64, whichever platform it runs on. An AVIF image is decoded on a fallback path that Skia's failure has to reach first, so a corrupt image costs two attempts. Supporting AVIF this way depends on the reader staying a separate, unmodified dependency; vendoring or patching it would turn the LGPL into a problem.
