<p align="center">
  <img style="image-rendering: pixelated" width=400px src="./.github/logo-mobile.png" alt="ZQuest Classic Mobile logo"/>
</p>

# ZQuest Classic Mobile

**All the credit goes to the people who actually made ZQuest Classic and Zelda Classic.** The game, the engine, the quest format, everything that makes this worth playing is their work, and this port would not exist without it. Think of this as their game running somewhere it never ran before.

This repo did none of that work. It is simply the existing ZQuest Classic engine, ported to Android **by an AI agent**. We wrote almost nothing ourselves. If you enjoy this, thank [the ZQuest Classic team](https://github.com/ZQuestClassic), not us. And if you want to build or contribute to the real thing, [upstream](https://github.com/ZQuestClassic/ZQuestClassic) is the place to do it.

It began as an early alpha; it is a regular release now. Rough edges still turn up and help is welcome. But the authors of record, always, are upstream's.

[Releases](https://github.com/reeseroyster/ZQuestClassic-Mobile/releases) · [Upstream project](https://github.com/ZQuestClassic/ZQuestClassic) · [Port patch](./android-port.patch)

## Status

Playable. Quests load and play on a phone with touch controls, fullscreen,
gamepad support and proper save/load, but this is still a young port and not
every quest or device has been tested. It is not affiliated with the ZQuest
Classic team; all engine credit belongs to them.

## Contributing

This is meant to grow past one person. It began as a proof of concept and is now
open-source. **Pull requests are just as welcome as issue reports.** Current
priorities if you want a place to start:

- **Physical gamepad/controller support** (the next item on the roadmap)
- Porting the **quest editor** to mobile
- **Testing on more devices** (audio, touch layout, orientation)

The whole thing is built with an AI agent doing much of the scaffolding and
testing, so the bar to contribute is low and help is wanted.
Open an issue to chat about an idea first if you like, or jump straight in.

## Install

Grab the latest `ZQuestClassicMobile-*.apk` from the [releases page](https://github.com/reeseroyster/ZQuestClassic-Mobile/releases) and sideload it, or track this repo with [Obtainium](https://github.com/ImranR98/Obtainium) to get updates automatically. Then add your quests (a `.qst` or a `.zip` containing one) and tap one to play.

## What's in this repo

- **[Releases](https://github.com/reeseroyster/ZQuestClassic-Mobile/releases)** — the current release and any preview APKs (`arm64-v8a` + `x86_64`, Android 6+).
- **The full ported source** — the entire upstream ZQuest Classic engine plus the Android layer in `android/` (quest library, on-screen touch pad, native cog menu, save states) and the save-state serializer in `src/zc/savestate.*`.
- **[`android-port.patch`](./android-port.patch)** — the port's changes to upstream, as a patch.
- **Build CI** — `.github/workflows/build.yml` compiles the debug APK on every push and pull request.

All game and engine credit belongs to upstream; this repository is simply where the Android port of them lives.

## Images

The app adapts to any screen orientation. Here it is in portrait and landscape,
across a few different quests.

<table>
  <tr>
    <td align="center">
      <img src="./.github/screenshots/library.png" width="340" alt="ZQuest Classic Mobile quest library, portrait"><br>
      <em>Quest library · portrait</em>
    </td>
    <td align="center">
      <img src="./.github/screenshots/gameplay-portrait.png" width="340" alt="ZQuest Classic Mobile gameplay, portrait"><br>
      <em>Gameplay · portrait</em>
    </td>
  </tr>
  <tr>
    <td colspan="2" align="center">
      <img src="./.github/screenshots/library-landscape.png" width="560" alt="ZQuest Classic Mobile quest library, landscape"><br>
      <em>Quest library · landscape</em>
    </td>
  </tr>
  <tr>
    <td align="center">
      <img src="./.github/screenshots/gameplay.png" width="560" alt="ZQuest Classic Mobile gameplay, landscape"><br>
      <em>Gameplay · landscape</em>
    </td>
    <td align="center">
      <img src="./.github/screenshots/settings.png" width="560" alt="ZQuest Classic Mobile in-game settings menu"><br>
      <em>In-game settings</em>
    </td>
  </tr>
</table>

## License

GPLv3, same as upstream. See [LICENSE](https://github.com/ZQuestClassic/ZQuestClassic/blob/main/LICENSE).