# Super Twila

Josh Greene's copy of [Visor](https://github.com/macedonga/visor) for his mother, Twila. It is Visor, under the same
AGPL-3.0 license, with one job added: **Conversation focus stays on whenever she wears the glasses.** Everything else
Visor does still works. Thank you, Marco.

## What is different from Visor

| Change | Where |
|---|---|
| **Keep it on.** Focus starts a few seconds after the glasses go on. It comes back after the glasses pause it for a call or music (once the phone and the assistant are quiet), video (when it ends), heat (after 10 minutes) or a while unused (after 20 seconds, every time). If it keeps ending within a minute of starting, it waits longer each time, so it never loops. Stopped by hand, from the touchpad, the phone or by voice, it stays off until the glasses come off and go on again, or she or Josh asks for it. A press and hold that asks a question (Tap and hold action set to Meta AI) is not a stop, and focus the assistant ended to take a question comes back once it is quiet, however many questions come in a row. A refusal nothing here can fix is tried once per wearing, since the glasses may say it aloud. | `features/FocusRules.kt` (the rules, with tests), `features/FocusKeeper.kt` (runs them in the service) |
| **Bluetooth switched off.** The glasses refuse to start conversation focus without the phone, so with Bluetooth off there is no hearing help. Five seconds after it goes off, her phone says so in a notice that stays until it is on again; a tap brings up Android's own question to turn it on (Android lets no app do that by itself). Once it is back, focus starts again without waiting to hear from the glasses first. | `mom/BluetoothNotice.kt`, `GlassesService.tellBluetooth`, `FocusRules.trusted` |
| **Calls she can hear.** Each call is turned all the way up once, in her glasses and again on the phone's speaker; turned down after that, it stays down. With the call on the speaker, focus is tried again during the call, twice at most, since the glasses may not allow it. After a call it comes back within about 15 seconds, however many calls come in a row, and a tap that answers or ends a call no longer counts as stopping it by hand. | `phone/CallVolume.kt`, `FocusRules.kt` |
| Reads the glasses' configuration and turns on **Allow conversation focus** by itself, so a pair that was reset or never set up with Meta's app gets focus without a trip through the settings. Glasses whose configuration Visor cannot read (AirShield 16 firmware sends only full reports) are still started; they just cannot be allowed after a factory reset. | `FocusRules.kt`, `FocusKeeper.kt` |
| Turns the glasses' **wear detection** on, since it is what says they went on. | `FocusKeeper.kt` |
| A **Keep it on** switch, on by default, with a line saying what it is doing, and a **Runs in the background** row that asks Android to leave the app alone. | `features/ConversationFocusScreen.kt` |
| **Hearing help all the way up.** Conversation focus is set to Boosted and +2, the most the glasses take, each time they go on. The first time, the glasses tell her that it is stronger and that she can ask them to turn it down. A swipe on the touchpad or a word from her turns it down until they next go on: a pause, a walk out of range or a restart of the app doesn't bring it back up. The sliders on the Conversation focus page change what it goes back to, and so do Josh's Voice boost buttons, except while she has it turned down: then they only move what she hears now. | `Features.loadFocus`, `FocusRules.soundDue`, `FocusKeeper.lastWearing`, `keptAfterBoost` |
| **"Turn on superhearing."** Read on the phone, with or without an AI model: it turns hearing help all the way up, "turn off superhearing" turns it down and leaves it on, and "stop hearing help" stops it. Her own words work the same way: "it's too loud", "turn it down a little" (each time goes a step lower), "I can't hear", "my hearing help is off". What the phone doesn't recognize goes to the model, which can turn it up, down, on or off too. It boosts whoever she faces, not the whole room, and the glasses say so. Meta's all-around mode is hearing correction, which the audio chip in Gen 1, Gen 2 and Oakley HSTN glasses can't run (`Features.allAround` says how her pair stands, and only reads), and sound sent through the phone comes back too late to listen to. | `core/assistant/HearingAsk.kt`, `Hearing.carryOut`, `Assistant.hearingAsked` |
| The ongoing notification says **Focus on** while it runs. | `connection/GlassesService.kt` |
| Connects again after the phone **restarts**, not only after an update. | `connection/AfterUpdate.kt`, the manifest |
| **Help from Josh.** The phone tells Josh's page how the glasses are doing (link, worn, focus, voice boost, both batteries, app version, and the Keep it on, link and bridge lines of the event log), never what she says, hears or asks. Josh can check, turn focus on, move the voice boost, reconnect, fetch the log, update the app and send her a new Claude key (New AI key: her phone tries it with Claude and keeps it only if it works, so a wrong key never replaces a good one; only its last four ever show): from the Mom tab in Josh's Glasses, since ntfy.sh stopped taking a web page's sends in December 2026, and the page still shows her status. When he changes something while she wears the glasses, they tell her in their own voice ("Josh turned up the voice boost."), so nothing happens behind her back. Always on, with nothing for her to set up: the phone says hello to the page by itself. Sealed end to end (AES-256-GCM) through ntfy.sh, which takes 250 messages a day from one address for free; the phone sends at most 200 reports a day. | `bridge/` in the app (`GlassesPort.kt` is all it asks of the glasses; the spoken lines are `Spoken` in `Bridge.kt`, said through Visor's `GlassesMotion.say`), the page in `bridge/` at the top of the repo, `ConversationFocusScreen.kt` |
| **Calls by voice with no AI.** "Super Twila, call Josh" (her own wake word, or "Hey Meta") is read on the phone and placed at once, with or without an AI model. Her wake word at the start is passed over even when the phone spells it its own way ("super twyla"): the phrase enrolled from Custom wake word, and the app's name. It understands a contact by its whole name or a whole word of it (never just its first letters), its nickname ("call my son" finds a contact nicknamed son), a kind of number ("at home", "his cell"), a number said as digits or words, or "call them back" for the last call that came in. The glasses say how it went in plain words, ask "Which one?" when two contacts or two numbers fit and take the answer, say who can fix what she can't ("Super Twila isn't allowed to make calls yet. Josh can turn that on."), and warn her when a call will sound on the phone because the glasses aren't connected for calls. With a model, a name the phone can't place goes to the model, which may know whom she means. Emergency numbers are never dialled from the glasses (Android lets only the phone's own dialer call them): she is told to dial 911 on her phone, and the dialer opens with it where Android allows. Without a model, any other question gets "I can't answer questions yet. To call someone, say: call, and their name." | `core/assistant/CallAsk.kt`, `Assistant.callAsked`, `phone/PhoneLine.dial`, `phone/ContactFinder.kt` |
| **She can hint.** "I seem to have lost my phone", "where did I put my phone?" and the like ring it at once, with or without an AI model, and the glasses say so. A name with more after it ("ring Josh, I fell") calls the name, and "call an ambulance, I fell" gets the 911 answer, with no permission or AI needed. "Hey" before her wake word is passed over, and so are roundabout openings ("I was wondering if you could call Josh", "I'd like to talk to Josh"). For the rest the model is told that she may hint: it looks things up at once, offers a call or a message she only hinted at in one yes or no question, asks one short question when unsure, and says to dial 911 first when she may be hurt or ill. The glasses reach her phone only while it is near enough for Bluetooth. | `core/assistant/CallAsk.kt` (`lostPhone`, with tests), `Assistant.phoneLost`, `HandsetTools.prompt` |
| **Calls and the AI on Josh's page.** Rows for calls by voice (ready, or which of Place and answer calls, Contacts and Call history to turn on), where a call would sound (her glasses, another Bluetooth device, or the phone itself, with how to reconnect the glasses for calls), the last call asked for by voice that didn't go (what went wrong and when, never whom; an emergency number is not reported), whether an AI model is set up, and whether Android may stop the app in the background (with Samsung's Sleeping apps to check). | `phone/CallHealth.kt`, `Bridge.status`, `callRows` in `bridge/app.js` |
| **How her questions go, in numbers.** Josh sees how often her glasses woke in the last day, how often no question followed, how many were answered, the AI's usual wait, and why the last one failed when it did (no internet, key refused, out of credit, too slow), until the AI answers one again or takes a new key. Counted on her phone; never a word of what she asked. | `phone/VoiceHealth.kt` (with tests), `core/assistant/VoiceTrouble.kt` |
| **Her real wake word.** The glasses name the wake phrases they listen for each time they wake. Those are passed over at the start of a call, on top of the one enrolled here, and Josh sees them. | `VoiceHealth.phrases`, `ownWakePhrases` |
| **Settings that set themselves.** The first run after an update, and Josh's **Get her phone ready**, put right what used to be found by hand: answers in the phone's voice (the glasses' own kept her waiting), web search, the assistant, Keep it on and hearing help all the way up. New installs start that way. What only a tap can allow is on Phone access, where **Allow what's missing** asks for all of it one dialog after another; while Josh looks at her screen he can open that page, notification access, App info or Bluetooth there in one tap. | `bridge/Readiness.kt`, `AskRound` in `settings/PhoneAccess.kt`, `ScreenHelper.open` |
| **The weather.** Asked about the weather, the model reads the National Weather Service's forecast (free, no key, the United States only) for where the phone is, or for a town she names, instead of searching the web. | `phone/Weather.kt`, `PhoneLine.weather`, the `weather` tool in `core/assistant/Handset.kt` |
| **Her messages and calls, asked for by voice.** "Read my messages" reads the new ones in the notifications and also the latest texts she has opened or swept away (two weeks back, six at most, and only when she asks), and "what did Josh say" reads both sides. "Reply" after a text the glasses read out answers that text, not an older chat. "Who called?" names contacts, and "call them back" then calls the one just read out. Times are given as 2:02 PM. What isn't allowed yet names Josh, not Visor's settings. | `core/assistant/Handset.kt`, `phone/PhoneLine.kt`, `PhoneMessages.latest`, `notify/MirrorListener.kt` |
| **Reading what she sees.** "What does this say?", "read me this" and the like take a photo; "look up the library" and "read my messages" no longer wait for one. | `core/assistant/Vision.kt` |
| **Updates install themselves** while the glasses are off, once Super Twila may install unknown apps (Android 12 and later). It takes only `super-twila-<version>.apk` from a release, which also carries the screen helper, and nothing without its `.apk.sha256`. Asked from Josh's page while she wears the glasses, it answers him and tells her once the download checks out, then installs. If Android refuses one, the page's **Last install** row says why (Samsung's Auto Blocker, under Settings, Security and privacy, blocks installs while it is on), and her phone waits 12 hours before downloading that release again by itself; Josh's Update button always tries. | `update/SelfInstall.kt`, `update/Updates.kt` |
| **See her screen.** From the Mom tab in Josh's Glasses (his page, until ntfy.sh refused its sends) Josh can see her phone's screen and tap, swipe, press Back, Home or Recent apps, open the notifications and type, through the same sealed bridge. A separate app, the **screen helper**, takes the pictures and makes the taps as an accessibility service; it has no internet of its own, answers only apps signed with Super Twila's key, and does nothing unless Super Twila announces Josh. While he looks, the top of her screen says "Josh is looking at your screen", her phone shows a notification, and her glasses tell her. Pictures go only when the screen changes, with ntfy.sh's limits kept, and a look ends when he stops, when his page goes quiet for three minutes, or after 80 pictures. A tap lands only if her screen still looks like the picture he tapped on. Nothing of her screen is kept. A card on her home screen sets it up, one step at a time, with no visit needed (below). | `helper/`, `bridge/ScreenVisit.kt`, the screen acts in `Bridge.kt`, the page in `bridge/` |
| **A test phone.** A debug build can run the bridge with pretend glasses, driven over adb. The **Test phone** workflow puts it on an Android emulator, walks her home screen's setup card as she would (Allow, Get the helper and Android's Install, Open settings, All set), and plays Josh's side against it through the real ntfy.sh: his page in a browser for the hello and her status, and the Mom tab's own code (run on the runner by `testphone/desk`) for every button and its answer, the spoken notes, a look at her screen with a tap and Back (and a tap meant for an older picture refused), an update that installs itself with no tap, and one Android refuses showing with why; trouble reported unasked shows on the page. At the end Josh's Glasses itself, on the emulator, pairs from a share of her code and its Voice boost + reaches her phone. Then calls asked for in words, as her glasses' words reach the app: placed on the emulator's pretend network, a second call while one is under way, a name's first letters, two Marys, two numbers and "at work", a nickname, 911 never dialled, "call them back" after a missed call, and calls not allowed, each with the words she would hear and what his page shows. Then the phone's tools as the AI runs them: a text to "my son" and his answer read back, a missed call named and returned, find my phone, where am I, the weather and her calendar. Only the glasses' own radio talk is left out. Debug builds never use the page key in `bridge/josh-key.txt`, so a test phone can't reach Josh's page. Before that, the page runs against a pretend phone (`bridge/test/page_test.py`). | `app/src/debug/.../testphone/`, `testphone/`, `.github/workflows/test-phone.yml` |
| **Simple screens for her.** The app opens on a home screen in plain words: whether the glasses are connected, whether hearing help is on, the battery, and when something is wrong, what it is and one button for it. Under that, three big buttons. **Ask a question** listens as it opens, for when the wake word doesn't catch, and writes the answer large; it is read aloud only when she taps for it, since sound from the phone makes the glasses pause hearing help. "Call Josh" works there too, with or without a model. **Call or text** lists Josh, then the contacts starred on her phone (with none starred, those she talks with most); a text goes only after she has seen it and tapped Send it. **Get help from Josh** calls or texts him and shows what to read to him. **All settings, for Josh** opens Visor's own home, with everything in it. How conversation focus starts is unchanged: Turn it on does what Josh's button does. The **Mom's screens** workflow walks and photographs them at her text size. | `mom/`, `strings_mom.xml`, `testphone/mom_screens.py` |
| Named **Super Twila**, with a red icon and its own install ID (`com.hectrvictorious.momsglasses`), so it can sit beside Visor. Updates come from this repository's releases. No ask for a GitHub star. | `strings.xml`, `app/build.gradle.kts`, `update/` |

Two small additions in `core/assistant/Hearing.kt` feed it: when the phone last asked to stop focus, and when the glasses
last sent its sound level, which they do while it runs.

## Making a release

1. Once, in this repository's **Settings, Secrets and variables, Actions**, add the six secrets the release workflow
   reads: `VISOR_KEYSTORE_BASE64`, `VISOR_KEYSTORE_PASSWORD`, `VISOR_KEY_ALIAS`, and Meta's three app tokens
   `VISOR_META_HW_TOKEN`, `VISOR_META_AR_TOKEN`, `VISOR_META_FRL_TOKEN` (Visor's README, Build from source, says where
   they come from). Keep a copy of the keystore and its password somewhere safe: every update has to be signed with it.
2. Push a tag such as `v1.0.0`. The **Release** workflow builds `super-twila-1.0.0.apk` and
   `super-twila-screen-helper-1.0.0.apk`, both signed with the release key, and publishes them. Or run it by hand
   (**Actions, Release, Run workflow**, a version such as `1.1.0`) for a draft, and publish the draft with **Set as the
   latest release** ticked once the run is green; the run that publishing starts only checks it. Super Twila 1.0.1
   opens the first APK a release lists, and GitHub lists them by name, so the helper's name sorts after Super Twila's,
   and the workflow fails before anything is published if the order ever comes out otherwise.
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

Since December 2026 ntfy.sh refuses every send from a web page (403 "blocked"; reads and apps' sends still go), so the
page's buttons can't reach her phone. The page still shows her status, and the buttons work from the Mom tab in Josh's
Glasses: on the page, **Copy her code for Josh's Glasses**, then in the app, **Paste her code**.

## Setting up Josh's help (over the phone, no visit)

Until it is all set up, a card right under the glasses on her home screen shows the one step left, with one big
button (`bridge/JoshHelpCard.kt`):

1. **Allow**: Android's **Install unknown apps** page for Super Twila; she turns on **Allow from this source** and goes
   back. Updates install themselves from then on.
2. **Get the helper**: Super Twila downloads the screen helper from the latest release, checks it against its
   `.sha256`, and hands it to Android, which asks her once; she taps **Install**. Super Twila keeps it up to date after
   that, with no taps. If Samsung's Auto Blocker refuses it, the card says so, and so does Josh's page.
3. **Open settings**: **Accessibility, Installed apps, Super Twila screen helper**, turn it on and tap **Allow**. Installed
   by Super Twila, the helper is not a restricted setting on stock Android; if her phone greys the switch anyway, the
   card's **Is the switch grey?** opens its App info, where the menu at the top right has **Allow restricted
   settings**.

Then the card says **All set** until she taps OK, and is gone. The same three rows stay under **Help from Josh** on the
Conversation focus page. From the page, **See her screen** shows it.

## Josh's Glasses, Josh's own app

`rehearse/` (app id `com.hectrvictorious.glasses`) is a separate app for Josh's phone, not part of Super Twila. It
shares this repository, the build and the release key, nothing else. It works beside **Visor**
(github.com/macedonga/visor), which runs his Meta Ray-Ban Display on his phone, through the Visor Development Kit
(VDK 0.1.3, `glassesKit` in `gradle/libs.versions.toml`; Super Twila stays on its own kit version).

- **The Landing.** Linked from The Landing's own link (Horizon, This device, Copy the link, then Paste the link in
  the app). The key is sealed with an Android Keystore key and never shown, logged or backed up. The app reads today's
  edition and the relay as The Landing's phone app does (`landing/`, the same envelopes and the same tap rules), and
  its taps go out sealed for the morning pass to collect.
- **On the Display.** A Today card on the Briefing: what's left and what's next, and in its detail every line, a tap
  to check one off or put it back (`glasses/TodayCard.kt`).
- **Claude's tools.** Visor's assistant ("Hey Meta", with Josh's own Anthropic key) gets five tools while the app is
  connected: `landing_today`, `landing_check_off`, `landing_add`, `sermon_show` and `sermon_close`
  (`glasses/Tools.kt`).
- **Rehearse, the sermon reader.** As before: paste, open or share a manuscript in; press Listen and read; the place
  keeps up. **On glasses** puts it on the Display's teleprompter, which scrolls as he reads (Visor's own follow-voice).
- **Mom.** The Mom tab opens on one line, "All set" or what is wrong with its one button (`mom/Verdict.kt`), and with the
  app closed serious trouble comes as a notification, once a day for each kind (`MomWatch.kt`); with this phone's
  notifications off, the tab has a button for that. Glasses that can't connect are never "All set": it says since when,
  or that Bluetooth is off. Under Everything else: her status in the page's words, the page's buttons, and her screen with taps, swipes, keys and
  typing (`mom/`, `Mom.kt`, `ui/MomScreens.kt`). Paired once with her code from his page, or by sharing that text to the
  app. The code is sealed with an Android Keystore key and never shown or backed up. A look ends when he leaves the
  tab or the app.
- **Connect to my glasses** (tests only: inside the glasses app it is always on, and has no page) runs the connection under a quiet notification (`GlassesService`), and brings it back
  after a restart. Visor asks once to allow "What the Display shows" and "Tools for the assistant's model".
- **Releases.** Push a tag such as `glasses-v0.1.0`. The **Josh's Glasses release** workflow builds
  `joshs-glasses-0.1.0.apk` and publishes it without marking it the latest release, so Super Twila's updates are
  unaffected. Run it by hand for a draft.
- **Testing.** Unit tests, six of them against the VDK's own FakeVisor (`GlassesLinkTest`), and the Mom tab's link
  on a pretend ntfy (`MomLinkTest`), sealing checked against Super Twila's own (`SealingTest`). At a desk, with The
  Landing's real page and morning-pass tools (`testphone/landing_check.py`) and with Claude itself
  (`testphone/claude_check.py`, needs the `ANTHROPIC_API_KEY` secret). On the test phone, the real app with a pretend
  Visor (`pretendvisor/`, never released) and a pretend Landing (`testphone/glasses_e2e.py`), and the reader "spoken"
  to over adb (`testphone/rehearse_e2e.py`). What the real Display draws, and Visor's own handling, need the glasses.

## Keeping up with Visor

GitHub's **Sync fork** brings in Visor's fixes. The files above are the only ones changed, so a conflict, if any, shows
up there. After a sync, push a new tag.

The fork's base is Visor of November 21 2026 (303b6803). Taken by hand since then: d40a2633, 390b9b3f, fb3d0c43, d9140612,
285042b5, 152d7acd, d839882c, b486e503, d940898b, 0aceffb3 and c5948ac0.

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
