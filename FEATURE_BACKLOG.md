# Open-source research and feature backlog

Research date: 2027-01-02. The projects below were checked for maintenance status, license, and
feature ideas. The features listed here are product inspiration only. No source code, assets, or
icons were copied into Photon Gallery.

## Projects reviewed

| Project | Maintained (latest activity seen) | License (SPDX) | Reference |
|---|---|---|---|
| Aves Gallery | Yes, 2026 releases | BSD-3-Clause | https://github.com/deckerst/aves |
| Fossify Gallery | Yes, 2026 releases | GPL-3.0 | https://github.com/FossifyOrg/Gallery |
| Immich | Yes, 2026 releases | AGPL-3.0 | https://github.com/immich-app/immich |
| Ente Photos | Yes, 2026 releases | AGPL-3.0 | https://github.com/ente-io/ente |
| PhotoPrism | Yes, 2026 releases | AGPL-3.0 (Community Edition) | https://github.com/photoprism/photoprism |
| LibrePhotos | Yes, 2026 releases | MIT | https://github.com/LibrePhotos/librephotos |
| VLC for Android | Yes, 2026 releases | GPL-2.0-or-later (effectively GPLv3 per its README) | https://github.com/videolan/vlc-android |
| mpv-android | Yes, 2026 releases | MIT | https://github.com/mpv-android/mpv-android |
| AndroidX Media3 / ExoPlayer | Yes, 2026 (Media3 1.11.x) | Apache-2.0 | https://github.com/androidx/media |

License rules used for this backlog:

- GPL/AGPL projects are used for **ideas only**. No code is copied from them.
- BSD/MIT/Apache-2.0 projects may be studied for behavior and API usage, but Photon Gallery
  still implements its own code and adds no new dependency without a size and license review.
- Aves metadata editing support matrix (for reference):
  https://github.com/deckerst/aves/wiki/Support:-Metadata-editing

## Feature ideas and decisions

| # | Source | Feature | Already in Photon Gallery? | Dependency / APK impact | Complexity | Decision |
|---|---|---|---|---|---|---|
| 1 | Aves, VLC, mpv | Viewer gestures: double-tap seek, swipe seek, brightness/volume swipe, long-press speed | Yes (video player gestures added in 4.4.5 work) | None | Medium | Done |
| 2 | Aves, mpv | Playback-time black-bar / static-side crop without changing the file | Yes (conservative detector + manual controls) | None | Medium | Done |
| 3 | Aves | Metadata editor for EXIF fields | Yes, copy-based image editor (title, comment, creator, copyright, capture date, GPS) | None (uses existing ExifInterface) | Medium | Done (first slice); IPTC/XMP and video metadata remain |
| 4 | Immich, Ente | Selectable app-data backup with integrity check and selective restore | Yes (categories, checksum, safety backup, retention, WorkManager) | None (uses existing WorkManager/DataStore) | Medium | Done |
| 5 | PhotoPrism, LibrePhotos | Manual indexing triggers and progress for larger libraries | Partial (media sync, face index, smart search, OCR triggers with live status and cancel; per-file/folder selection, retry-failed list, and profiles are not implemented) | None | High | Partial; next priority |
| 6 | Aves, Immich | Duplicate and similar-photo detection | Yes (existing Clean Up screen) | None | - | Done |
| 7 | Ente, Immich | On-device face recognition and semantic search | Yes (existing ONNX/LiteRT pipelines) | None | - | Done |
| 8 | Aves | Batch metadata editing | No | None | High | Later |
| 9 | Aves | Ratings and color labels stored in metadata | No | None | Medium | Later |
| 10 | Immich, Ente | RAW+JPEG pairing / stacking | Partial (photo stacks exist) | None | Medium | Later |
| 11 | mpv, VLC | Subtitle side-loading and audio track selection | No | None | Medium | Later |
| 12 | LibrePhotos | Timeline grouped by place and date | Partial (places list, map, timeline exist) | None | Low | Later |
| 13 | Aves | Tags with automatic IPTC/XMP write-back | No | None | High | Later |
| 14 | Ente | Video trim / frame export retained as non-destructive copies | Yes (existing trimmer and frame extractor) | None | - | Done |
| 15 | Aves, mpv | Media tools hub with search | Yes (new Media tools screen) | None | Low | Done |

## Backlog priority for next work

1. **Selective indexing of files and folders** with per-item progress, skipped/failed counters,
   retry, and preserved user organization. Build on `MediaSyncEngine`, `MediaSyncWorker`, and the
   existing SAF permission helpers.
2. **Metadata editor phase 2**: IPTC/XMP fields (requires a reviewed library or a careful
   ExifInterface/Jpeg segment implementation), batch edits, and video container metadata only
   where Media3 can write safely.
3. **Album detail per-album sort and view persistence** is wired to shared preferences; per-album
   overrides would need a small preference map.
4. **Translations** of the new backup, metadata, media tools, and video gesture strings for the
   existing seven locale folders (de, es, fr, it, pt-rBR, zh-rCN, zh-rTW). The new strings are
   present in `values/strings.xml` only.
5. **Playback crop refinements**: keep the conservative detector; add user-visible reset to the
   original fit mode in the player overflow and test against more real-world pillarboxed videos.
