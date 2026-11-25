# Super Twila

Josh Greene's copy of [Visor](https://github.com/macedonga/visor) for his mother, Twila. It is Visor, under the same
AGPL-3.0 license, with one job added: **Conversation focus stays on whenever she wears the glasses.** Everything else
Visor does still works. Thank you, Marco.

## What is different from Visor

| Change | Where |
|---|---|
| **Keep it on.** Focus starts a few seconds after the glasses go on. It comes back after the glasses pause it for a call or music (once the phone and the assistant are quiet), video (when it ends), heat (after 10 minutes) or a while unused (20 seconds, then 2, 5 and 10 minutes if a quiet room keeps ending it). If it keeps ending soon after it starts, it waits longer each time, so it never loops. Stopped by hand, from the touchpad, the phone or by voice, it stays off until the glasses come off and go on again. A refusal nothing here can fix is tried once per wearing, since the glasses may say it aloud. | `features/FocusRules.kt` (the rules, with tests), `features/FocusKeeper.kt` (runs them in the service) |
| Reads the glasses' configuration and turns on **Allow conversation focus** by itself, so a pair that was reset or never set up with Meta's app gets focus without a trip through the settings. Glasses whose configuration Visor cannot read (AirShield 16 firmware sends only full reports) are still started; they just cannot be allowed after a factory reset. | `FocusRules.kt`, `FocusKeeper.kt` |
| Turns the glasses' **wear detection** on, since it is what says they went on. | `FocusKeeper.kt` |
| A **Keep it on** switch, on by default, with a line saying what it is doing, and a **Runs in the background** row that asks Android to leave the app alone. | `features/ConversationFocusScreen.kt` |
| The ongoing notification says **Focus on** while it runs. | `connection/GlassesService.kt` |
| Connects again after the phone **restarts**, not only after an update. | `connection/AfterUpdate.kt`, the manifest |
| Named **Super Twila**, with a red icon and its own install ID (`com.hectrvictorious.momsglasses`), so it can sit beside Visor. Updates come from this repository's releases. No ask for a GitHub star. | `strings.xml`, `app/build.gradle.kts`, `update/` |

Two small additions in `core/assistant/Hearing.kt` feed it: when the phone last asked to stop focus, and when the glasses
last sent its sound level, which they do while it runs.

## Making a release

1. Once, in this repository's **Settings, Secrets and variables, Actions**, add the six secrets the release workflow
   reads: `VISOR_KEYSTORE_BASE64`, `VISOR_KEYSTORE_PASSWORD`, `VISOR_KEY_ALIAS`, and Meta's three app tokens
   `VISOR_META_HW_TOKEN`, `VISOR_META_AR_TOKEN`, `VISOR_META_FRL_TOKEN` (Visor's README, Build from source, says where
   they come from). Keep a copy of the keystore and its password somewhere safe: every update has to be signed with it.
2. Push a tag such as `v1.0.0`. The **Release** workflow builds `super-twila-1.0.0.apk` and publishes it.
3. The app checks for a newer release twice a day and offers it in a notification.

## Keeping up with Visor

GitHub's **Sync fork** brings in Visor's fixes. The files above are the only ones changed, so a conflict, if any, shows
up there. After a sync, push a new tag.

## Trying it on the glasses

1. Put them on. Focus starts within about 15 seconds.
2. Take them off for 10 seconds, put them back on. It starts again.
3. Stop it while wearing them. It stays off until the next time they go on.
4. Make a phone call while it runs. It comes back about 10 seconds after the call ends.
5. Sit in a quiet room and note how long the glasses wait before pausing it as unused, and whether it comes back.
6. Fold them into the case, take them out, put them on. It starts.
7. Restart the phone with the glasses on. It starts once the phone is back.
8. Wear them through a morning, and note the battery.

**Settings, Advanced, Event log** shows each step Keep it on takes, with "Keep it on:" in front.
