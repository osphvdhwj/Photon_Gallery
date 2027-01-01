# Future Updates

This file tracks intentionally deferred capabilities that require separate design, implementation, and validation. Items here are not currently implemented unless explicitly marked otherwise.

## Cloud library synchronization

- [ ] **Google Photos-style cloud library sync** — add an opt-in, account-connected synchronization layer that can discover and reconcile cloud photos/videos with the local Photon Gallery library, preserve metadata and albums where provider APIs permit, handle upload/download state, retries, conflicts, deletions, and user-controlled bandwidth/storage policies.
  - Keep this distinct from Android Photo Picker import. Picker access is user-mediated selection and is not background/two-way cloud synchronization.
  - Investigate official Google Photos APIs and current provider restrictions before implementation; do not rely on undocumented endpoints or promise unsupported two-way access.
  - Design a provider abstraction so other OEM/cloud gallery providers can be evaluated without coupling the gallery database to one vendor.
  - Require explicit account consent, clear sync status, and safe conflict/deletion behavior.


## Aves-inspired gallery capabilities

The following are independent Photon-native features inspired by capabilities in Aves Gallery. This is a roadmap, not a claim that these features are already implemented. Implement in Kotlin/Jetpack Compose; do not transplant Aves' Flutter code. Preserve Photon architecture, local-first privacy, Material 3 Expressive design, and existing features.

### Phase 1 — Library organization

- [ ] **User tags and tag groups** — create, rename, merge, assign, remove, and browse user-defined tags; support batch assignment and tag-based search/filtering.
- [ ] **Star ratings** — persistent per-item ratings, quick rating in the viewer, batch rating, rating filters, and rating-aware sorting.
- [ ] **Dynamic albums / saved filters** — user-defined live collections combining folder, date range, media type, people, place, tags, rating, file format, and other supported metadata; preview result count before saving.
- [ ] **Calendar timeline** — calendar/month/year navigation, date density indicators, jump-to-date, and a synchronized timeline/grid; respect the selected metadata date policy and timezone.
- [ ] **Advanced visibility filters** — hide or exclude media by folder/path, tag, rating, date, and other explicit criteria, with a clear way to review and restore hidden items.

### Phase 2 — Viewer and metadata

- [ ] **Metadata inspector refinements** — clearer grouped EXIF, IPTC, XMP, ICC, camera/lens, GPS, and video metadata; show metadata provenance and distinguish capture date from file dates. Extend the existing inspector rather than creating a duplicate.
- [ ] **Invisible-character diagnostics** — make invisible/control characters in file names and paths inspectable and copyable without silently normalizing the original value.
- [ ] **Metadata date preference** — configurable choice of capture/recorded date versus file-added/modified dates for timeline grouping and sorting, with predictable fallback behavior.
- [ ] **Panorama and 360° viewer** — interactive sphere/panorama viewing with touch drag, gyroscope option, zoom, and correct media-type detection; keep ordinary image viewing as fallback.
- [ ] **Motion-photo and specialist-media polish** — improve detection, badges, playback affordances, and metadata for motion photos, panoramas, photo spheres, and 360° video.

### Phase 3 — Places and specialist formats

- [ ] **Richer geographic browsing** — country/region/state/city hierarchy, location-based filters, coordinate copy, and better map-to-place-to-media navigation, reusing Photon map and Places infrastructure.
- [ ] **Special-format support audit and viewer support** — validate multi-page TIFF, SVG, animated images, uncommon video containers, and other formats; add safe preview/viewer support where libraries and Android APIs permit, with graceful unsupported-format states.
- [ ] **Content Credentials (C2PA)** — inspect credential presence, validity, signer and edit history; filter by credential status; expose safe removal only when technically and legally appropriate. Never imply that missing credentials prove media is fake.

### Phase 4 — Android integration and presentation

- [ ] **Home-screen widgets** — privacy-conscious recent/favorite/album widgets with configurable content and update behavior.
- [ ] **Launcher shortcuts** — shortcuts to key library destinations, albums, search, and supported capture/import flows.
- [ ] **Slideshow and screen-saver mode** — configurable album/source, order, duration, transitions, and screen-saver integration with battery-aware behavior.
- [ ] **Viewer quick actions and settings** — contextual viewer controls for frequently changed presentation settings, with persistent preferences and accessible labels.
- [ ] **Collection layout controls** — configurable section visibility/order and layout options where they improve navigation without duplicating existing Photon controls.

### Cross-cutting acceptance requirements

- [ ] Every feature has a real end-to-end implementation; no placeholder buttons or UI that pretends an unavailable backend capability exists.
- [ ] Backend-owned work (entities, migrations, DAOs, repositories, workers, indexing, media processing, permissions, sync, and persistence) is implemented and reviewed by the backend owner. Frontend integration follows an agreed stable contract.
- [ ] Preserve existing user data and provide non-destructive migrations, undo/recovery where relevant, and clear empty/error/loading states.
- [ ] Add unit/integration/UI tests for filtering, persistence, date/time edge cases, media formats, accessibility, and regression behavior.
- [ ] Validate performance on large libraries and avoid unnecessary full-library rescans.
