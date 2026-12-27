# Changelog

## [0.10.2](https://github.com/jolars/brev/compare/v0.10.1...v0.10.2) (2026-12-27)

### Bug Fixes

- extend message dividers across the full list width ([`4031ae1`](https://github.com/jolars/brev/commit/4031ae183ead6480edd05102d1974b3e4fae542a))
- soften the floating reply bar in dark mode ([`ecc4c8e`](https://github.com/jolars/brev/commit/ecc4c8e68ed3e6faa09eb4dae231882af74476f0))

## [0.10.1](https://github.com/jolars/brev/compare/v0.10.0...v0.10.1) (2026-12-27)

### Bug Fixes

- use the theme foreground for the dark message reader ([`0f478dc`](https://github.com/jolars/brev/commit/0f478dc677296ad42646cf98949e55646662b82c))

## [0.10.0](https://github.com/jolars/brev/compare/v0.9.0...v0.10.0) (2026-12-27)

### Features

- adapt HTML messages and reader layout to dark mode ([`fdcd2ed`](https://github.com/jolars/brev/commit/fdcd2ed9f21b0066c9c402ce52190ac4d5ac9de2))
- remember trusted remote image senders per account ([`8bfa78c`](https://github.com/jolars/brev/commit/8bfa78c3dd40f9ff9136d61c0f787cd747772649))

### Bug Fixes

- remove the account label from combined mailbox rows ([`e3bc67a`](https://github.com/jolars/brev/commit/e3bc67acd1f2f532e5309a07424dec675c707c32))
- finish message swipes before collapsing the row ([`ce538f4`](https://github.com/jolars/brev/commit/ce538f474c12a353be5f47a2fc1712f856cc0eab))

## [0.9.0](https://github.com/jolars/brev/compare/v0.8.0...v0.9.0) (2026-12-27)

### Features

- show blocked remote images in a compact reader banner ([`7b4fc61`](https://github.com/jolars/brev/commit/7b4fc61229a7dbf893be2a6b59cf70afcb877c15))
- move the message format switch to the reader overflow menu ([`67479ef`](https://github.com/jolars/brev/commit/67479ef1ddc603ccc9c2f6020f8b8d07f5909322))

### Bug Fixes

- avoid flashing plain text while opening HTML mail ([`e4b9005`](https://github.com/jolars/brev/commit/e4b900520b32515795a579ace875d9eeb5e61b8a))

## [0.8.0](https://github.com/jolars/brev/compare/v0.7.0...v0.8.0) (2026-12-27)

### Features

- pin reply, reply all and forward actions over messages ([`966732f`](https://github.com/jolars/brev/commit/966732f964ba010d33ce45c9dc605c907f7a6894))
- browse each account's IMAP folders in a navigation drawer ([`8d2dc3a`](https://github.com/jolars/brev/commit/8d2dc3a3637ad5ad78927a5c309385ab80da7539))

## [0.7.0](https://github.com/jolars/brev/compare/v0.6.0...v0.7.0) (2026-12-27)

### Features

- offer undo in a bottom snackbar for archive and delete ([`e2701d1`](https://github.com/jolars/brev/commit/e2701d1a80ee40abce53f38562922a6bf4da2b83))
- use a light gray mailbox header and a shorter white search bar ([`3273696`](https://github.com/jolars/brev/commit/327369643b22937bbdca7e8b4b8f924467313160))
- show calendar invitations and send RSVP responses ([`1c8b312`](https://github.com/jolars/brev/commit/1c8b31213fa250c44ca2b1a7d7b63e9bbe1ca14a))
- send attachments and fetch message parts on demand ([`c67619f`](https://github.com/jolars/brev/commit/c67619fe2bc15cd105a5fc639af171c9a1b28e44))
- suggest recipients from Android contacts and recent mail ([`253bfb5`](https://github.com/jolars/brev/commit/253bfb562d8dc406d3fa267c8416bb64f7e758c9))

### Bug Fixes

- prioritize scrolling over mailbox swipe actions ([`c8ecef2`](https://github.com/jolars/brev/commit/c8ecef2ef85fe3420f363b46220049df5faccb60))

### Performance Improvements

- apply archive and delete gestures immediately ([`2054968`](https://github.com/jolars/brev/commit/20549684875a65c731392ace086a7edf2a5f07b7))

## [0.6.0](https://github.com/jolars/brev/compare/v0.5.0...v0.6.0) (2026-12-27)

### Features

- render HTML mail with per-message image consent ([`a25408a`](https://github.com/jolars/brev/commit/a25408a17641874afcfe39fe14e7e758617c7e59))
- cache mailbox headers and retain plain text for offline reading ([`b24dbf6`](https://github.com/jolars/brev/commit/b24dbf65bd5201f1d9cdf346ff6da6f1bfb9b1d2))
- simplify the mailbox header with inline search and settings ([`568ce5f`](https://github.com/jolars/brev/commit/568ce5f229c5ef03c433b577ddff9cacdd9db171))

## [0.5.0](https://github.com/jolars/brev/compare/v0.4.0...v0.5.0) (2026-12-27)

### Features

- schedule inbox checks with per-account overrides ([`1ddaf32`](https://github.com/jolars/brev/commit/1ddaf328717d632d03debbfc16d3a8dba7ab13bb))
- add configurable message swipes and a Trash folder ([`08050b3`](https://github.com/jolars/brev/commit/08050b3bddbcfdd30cde6692b783d7628989adb5))

## [0.4.0](https://github.com/jolars/brev/compare/v0.3.1...v0.4.0) (2026-12-26)

### Breaking changes

- change the Android application ID to `co.jolars.brev` ([`1d5d93d`](https://github.com/jolars/brev/commit/1d5d93d960e006830485b03270eba7babc70df17))

### Features

- change the Android application ID to `co.jolars.brev` ([`1d5d93d`](https://github.com/jolars/brev/commit/1d5d93d960e006830485b03270eba7babc70df17))

## [0.3.1](https://github.com/jolars/brev/compare/v0.3.0...v0.3.1) (2026-12-26)

### Bug Fixes

- rename the Android app to Brev ([`a809dec`](https://github.com/jolars/brev/commit/a809decfb49e4e50ff612eb940f2d714d6ba07f2))

## [0.3.0](https://github.com/jolars/epost-android/compare/v0.2.0...v0.3.0) (2026-12-26)

### Features

- pull down to refresh the current mail folder ([`ac9f0f3`](https://github.com/jolars/epost-android/commit/ac9f0f34ad01493c22ca8fe3c4a844dead352c70))

## [0.2.0](https://github.com/jolars/epost-android/compare/v0.1.0...v0.2.0) (2026-12-26)

### Features

- build an Android email client with a Rust mail engine ([`dc3f4cb`](https://github.com/jolars/epost-android/commit/dc3f4cb3a0a62a2d39b865e3c97dfdb1416c27f1))
- verify KU mail delivery with IMAP and direct EWS ([`f09ec9f`](https://github.com/jolars/epost-android/commit/f09ec9fff67123d1dcba003745143d165d49c104))
- prototype Exchange ActiveSync sign-in and folder discovery ([`3c676e9`](https://github.com/jolars/epost-android/commit/3c676e971bee94e8402505cc1839d4858b5e3b13))

### Bug Fixes

- use double-slash for outlook account ([`ae28932`](https://github.com/jolars/epost-android/commit/ae289327e8e2a1bee0c1747c4bb47e5b3c650038))
