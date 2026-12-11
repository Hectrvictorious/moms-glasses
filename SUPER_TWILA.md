# Super Twila

Josh Greene's copy of [Visor](https://github.com/macedonga/visor) for his mother, Twila. It is Visor, under the same
AGPL-3.0 license, with one job added: **Conversation focus stays on whenever she wears the glasses.** Everything else
Visor does still works. Thank you, Marco.

## What is different from Visor

| Change | Where |
|---|---|
| **Keep it on.** Focus starts a few seconds after the glasses go on. It comes back after the glasses pause it for a call or music (once the phone and the assistant are quiet), video (when it ends), heat (after 10 minutes) or a while unused (after 20 seconds, every time). If it keeps ending within a minute of starting, it waits longer each time, so it never loops. Stopped by hand, from the touchpad, the phone or by voice, it stays off until the glasses come off and go on again. A refusal nothing here can fix is tried once per wearing, since the glasses may say it aloud. | `features/FocusRules.kt` (the rules, with tests), `features/FocusKeeper.kt` (runs them in the service) |
| Reads the glasses' configuration and turns on **Allow conversation focus** by itself, so a pair that was reset or never set up with Meta's app gets focus without a trip through the settings. Glasses whose configuration Visor cannot read (AirShield 16 firmware sends only full reports) are still started; they just cannot be allowed after a factory reset. | `FocusRules.kt`, `FocusKeeper.kt` |
| Turns the glasses' **wear detection** on, since it is what says they went on. | `FocusKeeper.kt` |
| A **Keep it on** switch, on by default, with a line saying what it is doing, and a **Runs in the background** row that asks Android to leave the app alone. | `features/ConversationFocusScreen.kt` |
| The ongoing notification says **Focus on** while it runs. | `connection/GlassesService.kt` |
| Connects again after the phone **restarts**, not only after an update. | `connection/AfterUpdate.kt`, the manifest |
| **Help from Josh.** The phone tells Josh's page how the glasses are doing (link, worn, focus, voice boost, both batteries, app version, and the Keep it on, link and bridge lines of the event log), never what she says, hears or asks. From the page Josh can check, turn focus on, move the voice boost, reconnect, fetch the log and update the app. When he changes something while she wears the glasses, they tell her in their own voice ("Josh turned up the voice boost."), so nothing happens behind her back. Always on, with nothing for her to set up: the phone says hello to the page by itself. Sealed end to end (AES-256-GCM) through ntfy.sh, which takes 250 messages a day from one address for free; the phone sends at most 200 reports a day. | `bridge/` in the app (`GlassesPort.kt` is all it asks of the glasses; the spoken lines are `Spoken` in `Bridge.kt`, said through Visor's `GlassesMotion.say`), the page in `bridge/` at the top of the repo, `ConversationFocusScreen.kt` |
| **Updates install themselves** while the glasses are off, once Super Twila may install unknown apps (Android 12 and later). It takes only `super-twila-<version>.apk` from a release, which also carries the screen helper, and nothing without its `.apk.sha256`. Asked from Josh's page while she wears the glasses, it answers him and tells her once the download checks out, then installs. If Android refuses one, the page's **Last install** row says why (Samsung's Auto Blocker, under Settings, Security and privacy, blocks installs while it is on), and her phone waits 12 hours before downloading that release again by itself; Josh's Update button always tries. | `update/SelfInstall.kt`, `update/Updates.kt` |
| **See her screen.** From his page Josh can see her phone's screen and tap, swipe, press Back, Home or Recent apps, open the notifications and type, through the same sealed bridge. A separate app, the **screen helper**, takes the pictures and makes the taps as an accessibility service; it has no internet of its own, answers only apps signed with Super Twila's key, and does nothing unless Super Twila announces Josh. While he looks, the top of her screen says "Josh is looking at your screen", her phone shows a notification, and her glasses tell her. Pictures go only when the screen changes, with ntfy.sh's limits kept, and a look ends when he stops, when his page goes quiet for three minutes, or after 80 pictures. A tap lands only if her screen still looks like the picture he tapped on. Nothing of her screen is kept. Its setup needs one visit to her phone (below). | `helper/`, `bridge/ScreenVisit.kt`, the screen acts in `Bridge.kt`, the page in `bridge/` |
| **A test phone.** A debug build can run the bridge with pretend glasses, driven over adb. The **Test phone** workflow puts it on an Android emulator with the screen helper and plays Josh's page against it in a browser through the real ntfy.sh: hello, status, every button and its answer, the spoken notes, trouble reported unasked, a look at her screen with a tap and Back made from the page (and a tap meant for an older picture refused), an update that installs itself with no tap, and one Android refuses showing on the page with why. Only the glasses' own radio talk is left out. Debug builds never use the page key in `bridge/josh-key.txt`, so a test phone can't reach Josh's page. Before that, the page runs against a pretend phone (`bridge/test/page_test.py`). | `app/src/debug/.../testphone/`, `testphone/`, `.github/workflows/test-phone.yml` |
| Named **Super Twila**, with a red icon and its own install ID (`com.hectrvictorious.momsglasses`), so it can sit beside Visor. Updates come from this repository's releases. No ask for a GitHub star. | `strings.xml`, `app/build.gradle.kts`, `update/` |

Two small additions in `core/assistant/Hearing.kt` feed it: when the phone last asked to stop focus, and when the glasses
last sent its sound level, which they do while it runs.

## Making a release

1. Once, in this repository's **Settings, Secrets and variables, Actions**, add the six secrets the release workflow
   reads: `VISOR_KEYSTORE_BASE64`, `VISOR_KEYSTORE_PASSWORD`, `VISOR_KEY_ALIAS`, and Meta's three app tokens
   `VISOR_META_HW_TOKEN`, `VISOR_META_AR_TOKEN`, `VISOR_META_FRL_TOKEN` (Visor's README, Build from source, says where
   they come from). Keep a copy of the keystore and its password somewhere safe: every update has to be signed with it.
2. Push a tag such as `v1.0.0`. The **Release** workflow builds `super-twila-1.0.0.apk` and `screen-helper-1.0.0.apk`,
   both signed with the release key, and publishes them.
3. The app looks for a newer release every hour and installs it while the glasses are off. Without the install
   permission it offers it in a notification instead, twice a day.

## Josh's page

1. Once, in **Settings, Pages**, set Source to **GitHub Actions**. The **Bridge page** workflow publishes `bridge/` to
   hectrvictorious.github.io/moms-glasses/ whenever a push to main changes it.
2. Open the page, tap **Make this page's key**, and commit the key it shows as `bridge/josh-key.txt`. It is a public
   key and safe here; every build after that carries it. For the page in another browser too (his phone as well as his
   PC), make a key there and add it as another line: her phone says hello to every page its build has a key for.
3. Install that release on her phone once and allow **Install unknown apps** for Super Twila. The phone says hello
   within minutes and the page shows her glasses.

The page's key is public, so the page doesn't take a phone on its word: the first hello shows as an offer, and Josh
taps **Use this phone** once. The page's private key never leaves the browser that made it, so each browser needs its
own key, added as above. If one is lost, make a new one, commit it and release; her phone updates itself and says hello
to the new page. On his phone, Chrome's menu, **Add to Home screen**, puts the page there as an app called Mom's
glasses.

## Setting up "See her screen" (one visit to her phone)

1. In Super Twila, **Help from Josh**, tap **Josh can see the screen**, **Tap to install**, and approve the install.
   Super Twila keeps it up to date after that, with no taps.
2. **Settings, Accessibility, Installed apps, Super Twila screen helper**, turn it on and accept. If Android says it is
   a restricted setting, open **Settings, Apps, Super Twila screen helper**, the menu at the top right, **Allow
   restricted settings**, and turn it on again.
3. Back in Super Twila, the row says **When he asks**. From the page, **See her screen** shows it.

## Rehearse, Josh's own app

`rehearse/` is a separate app for Josh's phone, not part of Super Twila: his sermon manuscript in big type, kept in
place as he reads it aloud, for practising. It shares this repository, the build and the release key, nothing else.

- **Getting a manuscript in.** Paste it, open a .txt, .md or Word (.docx) file, or share it to Rehearse: from Word,
  Share; from Google Docs, Share and export, Send a copy, Word. A shared link isn't the text, and the app says so. The
  manuscripts stay in the app on his phone.
- **Reading.** Press Listen and read. Android's speech recognizer listens, on the phone when it has an English model,
  otherwise through Google's speech service; nothing is recorded or kept. The words said fade, the next few are
  marked, and the page scrolls so the place sits a third of the way down. Misheard words, a remark off the page and a
  sentence read again don't lose the place (`follow/Follower.kt`, with tests). Tap any word to start there. Pace, time
  left and time so far show below. Leaving the app stops the listening.
- **Releases.** Push a tag such as `rehearse-v0.1.0`. The **Rehearse release** workflow builds `rehearse-0.1.0.apk` and
  publishes it without marking it the latest release, so Super Twila's updates are unaffected. Install it on his phone
  from the release page.
- **Testing.** Its unit tests run in both workflows, and the test phone opens a manuscript in it and "speaks" to it
  over adb (`testphone/rehearse_e2e.py`).
- **Glasses.** Not yet: once he chooses display glasses, the reader can send the next lines to them.

## Keeping up with Visor

GitHub's **Sync fork** brings in Visor's fixes. The files above are the only ones changed, so a conflict, if any, shows
up there. After a sync, push a new tag.

## Trying it on the glasses

1. Put them on. Focus starts within about 15 seconds.
2. Take them off for 10 seconds, put them back on. It starts again.
3. Stop it while wearing them. It stays off until the next time they go on.
4. Make a phone call while it runs. It comes back about 10 seconds after the call ends.
5. Sit in a quiet room for half an hour. If the glasses pause it as unused, note after how long, and check that it is back 20 seconds later.
6. Fold them into the case, take them out, put them on. It starts.
7. Restart the phone with the glasses on. It starts once the phone is back.
8. Wear them through a morning, and note the battery.

**Settings, Advanced, Event log** shows each step Keep it on takes, with "Keep it on:" in front.
