# Future Updates

This file tracks intentionally deferred capabilities that require separate design, implementation, and validation. Items here are not currently implemented unless explicitly marked otherwise.

## Cloud library synchronization

- [ ] **Google Photos-style cloud library sync** — add an opt-in, account-connected synchronization layer that can discover and reconcile cloud photos/videos with the local Photon Gallery library, preserve metadata and albums where provider APIs permit, handle upload/download state, retries, conflicts, deletions, and user-controlled bandwidth/storage policies.
  - Keep this distinct from Android Photo Picker import. Picker access is user-mediated selection and is not background/two-way cloud synchronization.
  - Investigate official Google Photos APIs and current provider restrictions before implementation; do not rely on undocumented endpoints or promise unsupported two-way access.
  - Design a provider abstraction so other OEM/cloud gallery providers can be evaluated without coupling the gallery database to one vendor.
  - Require explicit account consent, clear sync status, and safe conflict/deletion behavior.
