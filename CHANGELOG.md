# Changelog

## [0.17.0](https://github.com/jolars/brev/compare/v0.16.0...v0.17.0) (2027-01-01)

### Features

- autosave drafts and sync them with each account's IMAP Drafts folder ([`6456768`](https://github.com/jolars/brev/commit/6456768d9da773989f6945ce7f3e84c3b8550b2d))

## [0.16.0](https://github.com/jolars/brev/compare/v0.15.5...v0.16.0) (2027-01-01)

### Features

- quote the selected message in replies ([`dcf3133`](https://github.com/jolars/brev/commit/dcf3133c1b15fd8e2fb5ffce31af46b2f8f92a0b))

## [0.15.5](https://github.com/jolars/brev/compare/v0.15.4...v0.15.5) (2027-01-01)

### Bug Fixes

- prevent independent scrolling inside HTML message cards ([`711a823`](https://github.com/jolars/brev/commit/711a8233da6ce08fdd4e82e4fec9abc6cca6ed67))

## [0.15.4](https://github.com/jolars/brev/compare/v0.15.3...v0.15.4) (2026-12-31)

### Performance Improvements

- prefetch bodies for newly fetched mail ([`a34cef6`](https://github.com/jolars/brev/commit/a34cef6da7518c08ba495c8101dbae605953e0cc))

## [0.15.3](https://github.com/jolars/brev/compare/v0.15.2...v0.15.3) (2026-12-30)

### Bug Fixes

- unify single-message and thread reader headers ([`eae6c4f`](https://github.com/jolars/brev/commit/eae6c4f4ffe2949679c30b3126d0bdb315fd0f0e))

## [0.15.2](https://github.com/jolars/brev/compare/v0.15.1...v0.15.2) (2026-12-30)

### Bug Fixes

- keep row swipes active and zoom the whole reader page ([`feb8888`](https://github.com/jolars/brev/commit/feb8888b9d1005586ce47805a25273a436a7e03e))

## [0.15.1](https://github.com/jolars/brev/compare/v0.15.0...v0.15.1) (2026-12-29)

### Bug Fixes

- keep mailboxes interactive during pull-to-refresh ([`28794aa`](https://github.com/jolars/brev/commit/28794aa897b7cb936046ae6e4cdbed1e8aa5d232))

## [0.15.0](https://github.com/jolars/brev/compare/v0.14.1...v0.15.0) (2026-12-29)

### Features

- add fading draggable scrollbars to the mailbox and reader ([`5a385fd`](https://github.com/jolars/brev/commit/5a385fde2db85c30ccb149ee4fefcb1e0d9c2e97))

### Bug Fixes

- let the reader scroll vertically over HTML email ([`e3c5810`](https://github.com/jolars/brev/commit/e3c5810eabbb9e2f33eb83d2711c6e8c70f9fcb8))
- fit wide HTML mail to the reader viewport ([`042931e`](https://github.com/jolars/brev/commit/042931eeeed6e273d0810d2e0e55a326388b9dc1))

## [0.14.1](https://github.com/jolars/brev/compare/v0.14.0...v0.14.1) (2026-12-29)

### Bug Fixes

- align folder button edges with visible toolbar icons ([`20dc251`](https://github.com/jolars/brev/commit/20dc2513647508c6c7a925c3b2b91b4fa415bc87))

## [0.14.0](https://github.com/jolars/brev/compare/v0.13.0...v0.14.0) (2026-12-29)

### Features

- configure special folders per account with automatic IMAP detection ([`78ef3d3`](https://github.com/jolars/brev/commit/78ef3d3341108ca304233e97cf5449177d3d5fe8))
- add a Spam folder shortcut to the message list ([`d11db4f`](https://github.com/jolars/brev/commit/d11db4fa3263d81c13febab4d1932694ce9959a5))
- show the newest message first in the conversation reader ([`95b3312`](https://github.com/jolars/brev/commit/95b3312cd4624e31cd093245d5d05a19f07b8b66))

### Bug Fixes

- spread mailbox shortcuts across the toolbar width ([`38512cc`](https://github.com/jolars/brev/commit/38512ccf07b90b30d154cd6a449ebbcad097637b))
- unify light and dark reader layouts under a shared Material theme ([`7389e5f`](https://github.com/jolars/brev/commit/7389e5ffe0aab9715e257aaa1a43217747ef30f7))

## [0.13.0](https://github.com/jolars/brev/compare/v0.12.1...v0.13.0) (2026-12-28)

### Features

- add optional fuzzy matching for local mail searches ([`014defa`](https://github.com/jolars/brev/commit/014defae3a3157d8401f395d38ec49599926b72c))
- support sender, subject and unread search operators ([`24d0e06`](https://github.com/jolars/brev/commit/24d0e06798d6285a7002b54d4799232398056f21))
- search Inbox and Archive together with folder filters ([`62562dd`](https://github.com/jolars/brev/commit/62562dd5bf6a8c66feb92543c2c013540c1c01fe))
- show an unread dot beside the message date ([`15777af`](https://github.com/jolars/brev/commit/15777afb2c1968e9e0ebe990dbdfb24e70c8ec61))

## [0.12.1](https://github.com/jolars/brev/compare/v0.12.0...v0.12.1) (2026-12-28)

### Bug Fixes

- keep mail with equal timestamps in a stable order across refreshes ([`73a4620`](https://github.com/jolars/brev/commit/73a462055381f29e5f9d62bead3d185b3f07223d))

### Performance Improvements

- keep standard folders and message previews ready in memory ([`608de9d`](https://github.com/jolars/brev/commit/608de9d1b28078db2af700436827a19358267e81))

## [0.12.0](https://github.com/jolars/brev/compare/v0.11.0...v0.12.0) (2026-12-28)

### Features

- open email links and Android compose requests in Brev ([`9d83f75`](https://github.com/jolars/brev/commit/9d83f75808b8eb0473bfdea4fd8305d0ef9a1c39))
- color sender initials consistently and soften message dividers ([`ac28d8a`](https://github.com/jolars/brev/commit/ac28d8abe3ad63f842aeac59a0f4714abfe378f1))
- show a one-line subject and regular-weight preview in every mail row ([`1ff4869`](https://github.com/jolars/brev/commit/1ff48697ce211512c72d643de27e633937ea1b83))

### Bug Fixes

- center folder shortcuts above the message list ([`0ea6eff`](https://github.com/jolars/brev/commit/0ea6eff2ed1ee5ece7440982870cb3127b414b89))
- keep conversation headers steady and separate messages with one divider ([`5c972e9`](https://github.com/jolars/brev/commit/5c972e9eb863c55b8f7dab4ae348424807e7d7fe))

## [0.11.0](https://github.com/jolars/brev/compare/v0.10.2...v0.11.0) (2026-12-27)

### Features

- mark selected mail read or unread and move it to folders ([`9d59ff1`](https://github.com/jolars/brev/commit/9d59ff11888d0955a151cebc0d30c816c9d07e4f))
- select messages and conversations with a long press ([`4087d52`](https://github.com/jolars/brev/commit/4087d525ff274ca3277468efdcc167ac08a68e2d))
- select mail with sender icons and move multiple conversations together ([`866dff7`](https://github.com/jolars/brev/commit/866dff7fad35b9a2ea039e12f9fb1ee99a8d4017))
- slide bottom notices and floating mail actions together ([`ebbb5e1`](https://github.com/jolars/brev/commit/ebbb5e191035e92d811764c65cdfe7beac953595))
- show only the pencil icon on the compose button ([`d13da3f`](https://github.com/jolars/brev/commit/d13da3f3ee6ecb69f2dcfd6a16baa996adac9ad0))
- open settings on a dedicated page with current preferences ([`f7b538f`](https://github.com/jolars/brev/commit/f7b538f91fe7018ea21bb21c94a2fe765fe0974d))
- delay sending mail for ten seconds by default with undo and send now ([`376b9ee`](https://github.com/jolars/brev/commit/376b9eecf934bf0496a993f1f9aa3a3bb54a9ea9))
- group related mail into conversations with per-message actions and grouped undo ([`0afb180`](https://github.com/jolars/brev/commit/0afb18005d3544f8d910963a05e7becdadf60269))
- align mail actions at the bottom right and unify notices with undo ([`5399160`](https://github.com/jolars/brev/commit/5399160a380672c718c45039995464b70389e226))

### Bug Fixes

- keep mail visible during folder switches and delay brief progress indicators ([`554477b`](https://github.com/jolars/brev/commit/554477b62263674d93a22e66336a45ec4b1cfc3d))
- clip HTML mail to the message body and wait for its first frame ([`5a988f7`](https://github.com/jolars/brev/commit/5a988f7aa5fcc6b0ec2ded6a66f4df6447290935))

### Performance Improvements

- fetch calendar invitations with mail and cache event details ([`a2619d1`](https://github.com/jolars/brev/commit/a2619d1547c2ee55e04bf6e3cd89968571ff6d5f))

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
