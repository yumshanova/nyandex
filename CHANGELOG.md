## [1.4.0](https://github.com/yumshanova/nyandex/compare/v1.3.2...v1.4.0) (2026-12-09)

### ✨ New Features

* add yumshanova/FckCensorData as DLC source ([b9b9b08](https://github.com/yumshanova/nyandex/commit/b9b9b08c1a0f096454c2037ef13b0c2e5f7daf25))

## [1.3.2](https://github.com/yumshanova/nyandex/compare/v1.3.1...v1.3.2) (2026-12-05)

### 🐛 Bug Fixes

* fix missing smali semicolons in GaplessPlaybackPatch ([89c5790](https://github.com/yumshanova/nyandex/commit/89c5790932ac037f9043b457d79058ea0ced2000))

## [1.3.1](https://github.com/yumshanova/nyandex/compare/v1.3.0...v1.3.1) (2026-12-05)

### 🔧 Improvements

* optimize Apple Music cover fetching and JSON parsing ([4836175](https://github.com/yumshanova/nyandex/commit/48361755b7a22726e2f0518b6bb6add2da5e7058))

### 🐛 Bug Fixes

* fix GaplessPlaybackPatch listener interface and setPlayWhenReady discovery ([be4e85a](https://github.com/yumshanova/nyandex/commit/be4e85a1cd01057c564d66041238ed2480282b80))

## [1.3.0](https://github.com/yumshanova/nyandex/compare/v1.2.0...v1.3.0) (2026-12-05)

### ✨ New Features

* add gapless playback patch ([d75640a](https://github.com/yumshanova/nyandex/commit/d75640a6e61d92236f153f7f71dd37181a833da6))

### 🐛 Bug Fixes

* add gapless extension manifest and fix kotlin label ([b2656a1](https://github.com/yumshanova/nyandex/commit/b2656a18bc7c737377d2270a76ef5aef78a39a46))
* fix GaplessCoreTest compiler invocation ([17b3bb2](https://github.com/yumshanova/nyandex/commit/17b3bb22e326534dcd92066897d4e82b5bc8ebd2))

## [1.2.0](https://github.com/yumshanova/nyandex/compare/v1.1.2...v1.2.0) (2026-12-05)

### ✨ New Features

* add animated album covers from Apple Music ([a54b2cb](https://github.com/yumshanova/nyandex/commit/a54b2cb8ab056721242dec41ed04f41088de9e79))

### 🐛 Bug Fixes

* add AndroidManifest.xml for apple-covers extension ([82e4b80](https://github.com/yumshanova/nyandex/commit/82e4b803bea5093dec5ad8174bc4fe16937536eb))
* align AppleMusicCoversCoreTest source discovery with LrcLibCoreTest ([16a4c1b](https://github.com/yumshanova/nyandex/commit/16a4c1b7b9d8e0658bf602d7093498a81cdbe5fe))

## [1.1.2](https://github.com/yumshanova/nyandex/compare/v1.1.1...v1.1.2) (2026-12-04)

### 🐛 Bug Fixes

* resolve artist name race and insert Navidrome albums at front of artist pages ([ebbe69b](https://github.com/yumshanova/nyandex/commit/ebbe69bcb529e1a41df058e95796ff10c74ad7c9))

## [1.1.1](https://github.com/yumshanova/nyandex/compare/v1.1.0...v1.1.1) (2026-12-04)

### 🐛 Bug Fixes

* point Add to Morphe links and metadata to yumshanova/nyandex ([763048a](https://github.com/yumshanova/nyandex/commit/763048a1d8540c3b3d3f8d4bbcdd03d6f4dc914d))

## [1.1.0](https://github.com/yumshanova/nyandex/compare/v1.0.2...v1.1.0) (2026-12-04)

### ✨ New Features

* add missing Navidrome albums and tracks to artists and search ([3454df6](https://github.com/yumshanova/nyandex/commit/3454df68c299ddcc037df8da0539573b7b2ced42))

## [1.0.2](https://github.com/yumshanova/nyandex/compare/v1.0.1...v1.0.2) (2026-12-04)

### 🐛 Bug Fixes

* enable Navidrome raw lossless playback by default ([45854ba](https://github.com/yumshanova/nyandex/commit/45854ba0be36086ec5cf44b7d0ef3ea42822db34))

## [1.0.1](https://github.com/yumshanova/nyandex/compare/v1.0.0...v1.0.1) (2026-12-04)

### 🐛 Bug Fixes

* drop upstream signing public key from fork releases ([9d3c6f4](https://github.com/yumshanova/nyandex/commit/9d3c6f44bd3dbf022d7f97a27e35e653cb9460ec))

## 1.0.0 (2026-12-04)

### ✨ New Features

* add haptic feedback patch and widen the bottom bar tab touch area ([07b3ed0](https://github.com/yumshanova/nyandex/commit/07b3ed0671fab27f3c042718088205205e71fc4f))
* add Navidrome track replacement ([8e1fea6](https://github.com/yumshanova/nyandex/commit/8e1fea66de4a7ecee37d55f98dab69d6ff7fd456))
* add Yandex Plus entitlement patch ([72532fe](https://github.com/yumshanova/nyandex/commit/72532fe9acfbd218ded353d976269164621bf675))
* Added support for F_ckCensor - a library of uncensored music that replaces the censored versions and restores deleted tracks. Modified music marked with 🛑 ([70c0171](https://github.com/yumshanova/nyandex/commit/70c0171298758127721befba2c2e7821316da76b))
* apply hidden tabs without restarting the app ([5e1c6a9](https://github.com/yumshanova/nyandex/commit/5e1c6a9b809f3b81a1adac07a1678e5cdd1a089c))
* download lyrics with tracks; Yandex-style settings page ([1dd5f62](https://github.com/yumshanova/nyandex/commit/1dd5f62744b06a21fbdcaff1c07a5c4481efed6a))
* F_ckCensor adds lyrics from its list, search results and releases on artist profiles ([8625ed9](https://github.com/yumshanova/nyandex/commit/8625ed9f69b28b64712386802b1ddfd64fc8a74e))
* F_ckCensor support, republished because the v1.9.0 release failed to publish ([3efa2f7](https://github.com/yumshanova/nyandex/commit/3efa2f718fd1a91db6c387b823c098c0b9642371))
* first Nyandex release ([0108759](https://github.com/yumshanova/nyandex/commit/010875929d0a6164e1ebeaf885cf130305d28b38))
* group patches into categories in Morphe Manager ([061d6f2](https://github.com/yumshanova/nyandex/commit/061d6f25294c3083c30f4bb71a51552ff3e5e13b))
* hide promo blocks, Plus offers and banners ([549fa22](https://github.com/yumshanova/nyandex/commit/549fa224dcb8bf8aaa17d255608083404ae5dd24))
* Lyrics from LRCLIB work in offline mode for tracks with saved lyrics ([6d0fe2b](https://github.com/yumshanova/nyandex/commit/6d0fe2b164a1d9f9f52c88d07284cc0fef081ecf))
* Monet theme is enabled by default ([fd40b53](https://github.com/yumshanova/nyandex/commit/fd40b53196312770addc7c80b8682156698f4075))
* Nyandex branding, version in settings and About ([3b4c5de](https://github.com/yumshanova/nyandex/commit/3b4c5de40e9ed9ebdb459801d3645e8c391a7339))
* prefetch, cache and fuzzy-match LRCLIB lyrics; clean share links ([ae8b1e1](https://github.com/yumshanova/nyandex/commit/ae8b1e1fcac21c27f3c307496da3eacd2adb212d))
* remove telemetry components and block AppMetrica backup hosts ([e8d18a2](https://github.com/yumshanova/nyandex/commit/e8d18a23df93023318052abb7ada20280505708f))
* take lyrics only from LRCLIB ([#3](https://github.com/yumshanova/nyandex/issues/3)) ([165a898](https://github.com/yumshanova/nyandex/commit/165a898d81797c8bbec6d7a1f34aee2925521852))
* translate patch names and descriptions to Russian ([489d1b8](https://github.com/yumshanova/nyandex/commit/489d1b861e120ead36a332d5cbb74a347766f80b))
* Yandex Keyboard patches ([5b1b628](https://github.com/yumshanova/nyandex/commit/5b1b628638bc695a271345aa366801cc6a7715e4))

### 🐛 Bug Fixes

* accept split APK bundles for Yandex Music ([74dc0a8](https://github.com/yumshanova/nyandex/commit/74dc0a8767dd50698b9b803819fcd6542f96d7de))
* address review findings for downloaded-track lyrics ([bbd9b9b](https://github.com/yumshanova/nyandex/commit/bbd9b9b6a0ec4aee65018793598d9fb242e0118e))
* color the full player's play button with Monet ([#2](https://github.com/yumshanova/nyandex/issues/2)) ([a02d046](https://github.com/yumshanova/nyandex/commit/a02d046827533e29ce3d7f3165d319a4ad5bad4c))
* draw the settings switches like the app's ([ada72d1](https://github.com/yumshanova/nyandex/commit/ada72d1b54eeab4011433aa6ae6c8cdb04b69b34))
* F_ckCensor no longer breaks track loading when it is switched off ([3525f46](https://github.com/yumshanova/nyandex/commit/3525f46f5446613ad54fd9f709023b56149ef75f))
* keyboard theme deletion works on root installs ([3b81157](https://github.com/yumshanova/nyandex/commit/3b81157e6c60c9baad8c804588c78f010906ef1e))
* load lyrics for the "Show lyrics" sheet in the background ([e2f0064](https://github.com/yumshanova/nyandex/commit/e2f0064d399f6afbc2310f007061113b8c2802bf))
* Nyandex settings open on root installs ([41b60e9](https://github.com/yumshanova/nyandex/commit/41b60e94f7103e3cc2995c77d2880d261aa7d92b))
* retry failed LRCLIB requests before showing the toast ([7a88e02](https://github.com/yumshanova/nyandex/commit/7a88e0240b4de030f2217227130a8e80d0a36dc7))
* show the LRCLIB toast only when LRCLIB itself failed ([9302437](https://github.com/yumshanova/nyandex/commit/93024378d34ddb5e850da1c1d88e2fb14b41cd34))
* stop redeclaring the shared Yandex READ_CREDENTIALS permission ([#1](https://github.com/yumshanova/nyandex/issues/1)) ([606ea97](https://github.com/yumshanova/nyandex/commit/606ea973fb90e7ee0f71ada3a55b354ec9fe485b))
* verify release workflow permissions ([3d85984](https://github.com/yumshanova/nyandex/commit/3d85984cbebfbfebfde0a00cee6f0d3070f3b6f6))

## [1.13.1](https://github.com/Ser1-1y/nyandex/compare/v1.13.0...v1.13.1) (2026-12-03)

### 🐛 Bug Fixes

* keyboard theme deletion works on root installs ([3b81157](https://github.com/Ser1-1y/nyandex/commit/3b81157e6c60c9baad8c804588c78f010906ef1e))
* Nyandex settings open on root installs ([41b60e9](https://github.com/Ser1-1y/nyandex/commit/41b60e94f7103e3cc2995c77d2880d261aa7d92b))

## [1.13.0](https://github.com/Ser1-1y/nyandex/compare/v1.12.0...v1.13.0) (2026-11-29)

### ✨ New Features

* Nyandex branding, version in settings and About ([3b4c5de](https://github.com/Ser1-1y/nyandex/commit/3b4c5de40e9ed9ebdb459801d3645e8c391a7339))
* Yandex Keyboard patches ([5b1b628](https://github.com/Ser1-1y/nyandex/commit/5b1b628638bc695a271345aa366801cc6a7715e4))

## [1.12.0](https://github.com/Ser1-1y/nyandex/compare/v1.11.0...v1.12.0) (2026-11-28)

### ✨ New Features

* F_ckCensor adds lyrics from its list, search results and releases on artist profiles ([8625ed9](https://github.com/Ser1-1y/nyandex/commit/8625ed9f69b28b64712386802b1ddfd64fc8a74e))
* group patches into categories in Morphe Manager ([061d6f2](https://github.com/Ser1-1y/nyandex/commit/061d6f25294c3083c30f4bb71a51552ff3e5e13b))
* Monet theme is enabled by default ([fd40b53](https://github.com/Ser1-1y/nyandex/commit/fd40b53196312770addc7c80b8682156698f4075))

### 🐛 Bug Fixes

* F_ckCensor no longer breaks track loading when it is switched off ([3525f46](https://github.com/Ser1-1y/nyandex/commit/3525f46f5446613ad54fd9f709023b56149ef75f))

## [1.11.0](https://github.com/Ser1-1y/nyandex/compare/v1.10.0...v1.11.0) (2026-11-28)

### ✨ New Features

* Lyrics from LRCLIB work in offline mode for tracks with saved lyrics ([6d0fe2b](https://github.com/Ser1-1y/nyandex/commit/6d0fe2b164a1d9f9f52c88d07284cc0fef081ecf))

## [1.10.0](https://github.com/Ser1-1y/nyandex/compare/v1.9.0...v1.10.0) (2026-11-28)

### ✨ New Features

* F_ckCensor support, republished because the v1.9.0 release failed to publish ([3efa2f7](https://github.com/Ser1-1y/nyandex/commit/3efa2f718fd1a91db6c387b823c098c0b9642371))

## [1.9.0](https://github.com/Ser1-1y/nyandex/compare/v1.8.0...v1.9.0) (2026-11-28)

### ✨ New Features

* Added support for F_ckCensor - a library of uncensored music that replaces the censored versions and restores deleted tracks. Modified music marked with 🛑 ([70c0171](https://github.com/Ser1-1y/nyandex/commit/70c0171298758127721befba2c2e7821316da76b))

## [1.8.0](https://github.com/Ser1-1y/nyandex/compare/v1.7.0...v1.8.0) (2026-11-25)

### ✨ New Features

* remove telemetry components and block AppMetrica backup hosts ([e8d18a2](https://github.com/Ser1-1y/nyandex/commit/e8d18a23df93023318052abb7ada20280505708f))

## [1.7.0](https://github.com/Ser1-1y/nyandex/compare/v1.6.0...v1.7.0) (2026-11-24)

### ✨ New Features

* apply hidden tabs without restarting the app ([5e1c6a9](https://github.com/Ser1-1y/nyandex/commit/5e1c6a9b809f3b81a1adac07a1678e5cdd1a089c))
* hide promo blocks, Plus offers and banners ([549fa22](https://github.com/Ser1-1y/nyandex/commit/549fa224dcb8bf8aaa17d255608083404ae5dd24))

## [1.6.0](https://github.com/Ser1-1y/nyandex/compare/v1.5.6...v1.6.0) (2026-11-21)

### ✨ New Features

* add haptic feedback patch and widen the bottom bar tab touch area ([07b3ed0](https://github.com/Ser1-1y/nyandex/commit/07b3ed0671fab27f3c042718088205205e71fc4f))

## [1.5.6](https://github.com/Ser1-1y/nyandex/compare/v1.5.5...v1.5.6) (2026-11-21)

### 🐛 Bug Fixes

* show the LRCLIB toast only when LRCLIB itself failed ([9302437](https://github.com/Ser1-1y/nyandex/commit/93024378d34ddb5e850da1c1d88e2fb14b41cd34))

## [1.5.5](https://github.com/Ser1-1y/nyandex/compare/v1.5.4...v1.5.5) (2026-11-21)

### 🐛 Bug Fixes

* retry failed LRCLIB requests before showing the toast ([7a88e02](https://github.com/Ser1-1y/nyandex/commit/7a88e0240b4de030f2217227130a8e80d0a36dc7))

## [1.5.4](https://github.com/Ser1-1y/nyandex/compare/v1.5.3...v1.5.4) (2026-11-21)

## [1.5.3](https://github.com/Ser1-1y/nyandex/compare/v1.5.2...v1.5.3) (2026-11-21)

### 🐛 Bug Fixes

* load lyrics for the "Show lyrics" sheet in the background ([e2f0064](https://github.com/Ser1-1y/nyandex/commit/e2f0064d399f6afbc2310f007061113b8c2802bf))

## [1.5.2](https://github.com/Ser1-1y/nyandex/compare/v1.5.1...v1.5.2) (2026-11-21)

## [1.5.1](https://github.com/Ser1-1y/nyandex/compare/v1.5.0...v1.5.1) (2026-11-21)

### 🐛 Bug Fixes

* draw the settings switches like the app's ([ada72d1](https://github.com/Ser1-1y/nyandex/commit/ada72d1b54eeab4011433aa6ae6c8cdb04b69b34))

## [1.5.0](https://github.com/Ser1-1y/nyandex/compare/v1.4.0...v1.5.0) (2026-11-21)

### ✨ New Features

* download lyrics with tracks; Yandex-style settings page ([1dd5f62](https://github.com/Ser1-1y/nyandex/commit/1dd5f62744b06a21fbdcaff1c07a5c4481efed6a))

### 🐛 Bug Fixes

* address review findings for downloaded-track lyrics ([bbd9b9b](https://github.com/Ser1-1y/nyandex/commit/bbd9b9b6a0ec4aee65018793598d9fb242e0118e))

## [1.4.0](https://github.com/Ser1-1y/nyandex/compare/v1.3.0...v1.4.0) (2026-11-21)

### ✨ New Features

* prefetch, cache and fuzzy-match LRCLIB lyrics; clean share links ([ae8b1e1](https://github.com/Ser1-1y/nyandex/commit/ae8b1e1fcac21c27f3c307496da3eacd2adb212d))

## [1.3.0](https://github.com/Ser1-1y/nyandex/compare/v1.2.3...v1.3.0) (2026-11-21)

### ✨ New Features

* take lyrics only from LRCLIB ([#3](https://github.com/Ser1-1y/nyandex/issues/3)) ([165a898](https://github.com/Ser1-1y/nyandex/commit/165a898d81797c8bbec6d7a1f34aee2925521852))

## [1.2.3](https://github.com/Ser1-1y/nyandex/compare/v1.2.2...v1.2.3) (2026-11-21)

### 🐛 Bug Fixes

* color the full player's play button with Monet ([#2](https://github.com/Ser1-1y/nyandex/issues/2)) ([a02d046](https://github.com/Ser1-1y/nyandex/commit/a02d046827533e29ce3d7f3165d319a4ad5bad4c))

## [1.2.2](https://github.com/Ser1-1y/nyandex/compare/v1.2.1...v1.2.2) (2026-11-21)

### 🐛 Bug Fixes

* stop redeclaring the shared Yandex READ_CREDENTIALS permission ([#1](https://github.com/Ser1-1y/nyandex/issues/1)) ([606ea97](https://github.com/Ser1-1y/nyandex/commit/606ea973fb90e7ee0f71ada3a55b354ec9fe485b))

## [1.2.1](https://github.com/Ser1-1y/nyandex/compare/v1.2.0...v1.2.1) (2026-11-21)

### 🐛 Bug Fixes

* accept split APK bundles for Yandex Music ([74dc0a8](https://github.com/Ser1-1y/nyandex/commit/74dc0a8767dd50698b9b803819fcd6542f96d7de))

## [1.2.0](https://github.com/Ser1-1y/nyandex/compare/v1.1.1...v1.2.0) (2026-11-21)

### ✨ New Features

* translate patch names and descriptions to Russian ([489d1b8](https://github.com/Ser1-1y/nyandex/commit/489d1b861e120ead36a332d5cbb74a347766f80b))

## [1.1.1](https://github.com/Ser1-1y/nyandex/compare/v1.1.0...v1.1.1) (2026-11-21)

### 🐛 Bug Fixes

* verify release workflow permissions ([3d85984](https://github.com/Ser1-1y/nyandex/commit/3d85984cbebfbfebfde0a00cee6f0d3070f3b6f6))

## [1.1.0](https://github.com/Ser1-1y/nyandex/compare/v1.0.0...v1.1.0) (2026-11-21)

### ✨ New Features

* add Yandex Plus entitlement patch ([72532fe](https://github.com/Ser1-1y/nyandex/commit/72532fe9acfbd218ded353d976269164621bf675))

## 1.0.0 (2026-11-21)

### ✨ New Features

* first Nyandex release ([0108759](https://github.com/Ser1-1y/nyandex/commit/010875929d0a6164e1ebeaf885cf130305d28b38))

# Changelog

Release notes are generated by semantic-release from Conventional Commits.
