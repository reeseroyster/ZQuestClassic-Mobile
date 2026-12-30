<p align="center">
  <img style="image-rendering: pixelated" width=500px src="./.github/logo-mobile.png" alt="ZQuest Classic Mobile logo"/>
</p>

# ZQuest Classic Mobile

**All the credit goes to the people who actually made ZQuest Classic and Zelda Classic.** The game, the engine, the quest format, everything that makes this worth playing is their work, and this port would not exist without it. Think of this as their game running somewhere it never ran before.

This repo did none of that work. It is simply the existing ZQuest Classic engine, ported to Android **by an AI agent**. We wrote almost nothing ourselves. If you enjoy this, thank [the ZQuest Classic team](https://github.com/ZQuestClassic), not us. And if you want to build or contribute to the real thing, [upstream](https://github.com/ZQuestClassic/ZQuestClassic) is the place to do it.

The authors of record, always, are upstream's.

[Releases](https://github.com/reeseroyster/ZQuestClassic-Mobile/releases/latest) · [Upstream project](https://github.com/ZQuestClassic/ZQuestClassic) · [Report a problem](https://github.com/reeseroyster/ZQuestClassic-Mobile/issues)

## Install

1. Download the newest `ZQuestClassicMobile-*.apk` from the [latest release](https://github.com/reeseroyster/ZQuestClassic-Mobile/releases/latest) and open it on your phone. It needs Android 6 or newer.
2. Get a quest. [PureZC](https://www.purezc.net) has hundreds of free ones.
3. Open the app and press **Add**. It takes `.qst` files and `.zip` files with a quest inside.

[Obtainium](https://github.com/ImranR98/Obtainium) can watch this repo and update the app for you.

## What it does

- **Quest shelf.** Every quest gets a cover, taken from the last thing you saw in it. It works upright and sideways.
- **Touch controls.** A stick, A/B/X/Y, L/R, L2/R2, Map and Start. You can resize them, change what each one does, or hide them.
- **Controllers.** Bluetooth pads work, with three button profiles you can edit.
- **Saves.** Normal saves, three save states per quest, and a quick save. You can export them and bring them back in.
- **Music.** MIDI, NSF, GBS, OGG, MP3 and the other formats ZQuest Classic plays.
- **Menus made for a phone.** Settings, cheats and quest switching open right over the game.

If a quest has its own `music` folder, keep them together in one folder and use **More > Select folder**. Adding only the `.qst` file leaves the music behind.

## Status

It's playable, but this is still a young port, and not every quest or phone has been tested. It isn't affiliated with the ZQuest Classic team.

## Contributing

Bug reports are the biggest help. Most of the fixes so far came from players who opened an issue. Say which quest, which phone and what happened.

Pull requests are welcome too. Good places to start:

- Bringing the **quest editor** to Android
- **Testing on more devices**, for sound, touch layout and rotation

An AI agent does most of the building and testing here, so you don't need to be an expert to help.

## What's in this repo

- The whole ZQuest Classic engine, plus the Android app in [`android/`](./android).
- Save states, in `src/zc/savestate.*`.
- [`android-port.patch`](./android-port.patch), the first version of the port as a patch against upstream.
- `.github/workflows/build.yml`, which builds the app on every push and publishes it when a version is tagged.

## Images

The app works in portrait and landscape.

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