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
| 3 | Aves | Metadata editor for EXIF fields | Yes, copy-based image editor with EXIF, IPTC/XMP (JPEG), read-only video info, format audit and batch editing | None (existing ExifInterface plus in-project JPEG segment writer) | Medium | Done |
| 4 | Immich, Ente | Selectable app-data backup with integrity check and selective restore | Yes (categories, checksum, safety backup, retention, WorkManager) | None (uses existing WorkManager/DataStore) | Medium | Done |
| 5 | PhotoPrism, LibrePhotos | Manual indexing triggers and progress for larger libraries | Yes (manual queue for files/folders, FAST/STANDARD/THOROUGH profiles, live progress, safe pause/resume, cancel, failures and retry, history) | None | High | Done |
| 6 | Aves, Immich | Duplicate and similar-photo detection | Yes (existing Clean Up screen) | None | - | Done |
| 7 | Ente, Immich | On-device face recognition and semantic search | Yes (existing ONNX/LiteRT pipelines) | None | - | Done |
| 8 | Aves | Batch metadata editing | Yes (selected fields, copies written to a SAF folder) | None | High | Done |
| 9 | Aves | Ratings and color labels stored in metadata | Yes for JPEG (XMP rating/label); read-only elsewhere | None | Medium | Done |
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
4. **Remaining older translations**: the manual indexing and metadata phase-2 strings are translated
   into all seven locale folders. Some older app strings are still present only in `values/strings.xml`.
5. **Playback crop refinements**: keep the conservative detector; add user-visible reset to the
   original fit mode in the player overflow and test against more real-world pillarboxed videos.

## Metadata editor format support (audited)

| Format | Read / display | Copy-based edit | Notes |
|---|---|---|---|
| JPEG | Yes (EXIF, IPTC, XMP) | Yes | EXIF via ExifInterface; IPTC (IIM in Photoshop APP13) and XMP (APP1) via in-project `JpegIptcXmp` writer. Unrelated segments and XMP properties are preserved. Damaged IPTC/XMP blocks writing. |
| PNG / WebP | Yes | EXIF fields only | Written through ExifInterface. IPTC/XMP controls are hidden. |
| HEIF / HEIC | Yes | No | Shown as read-only. |
| TIFF | Yes | No | Shown as read-only. |
| RAW (DNG, CR2, NEF, ARW, ...) | Preview only | No | Shown as read-only. |
| Video (MP4, MKV, WebM, ...) | Container details via `MediaMetadataRetriever` | No | Read-only. Videos are never re-encoded for metadata. |
| Other | Basic info | No | Shown as read-only. |

All edits create a new copy. The original file is never modified. No sidecar files are written; fields that cannot be written into the file are not shown as editable.
