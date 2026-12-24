# sick

Desktop quiz game host for SIQ question packs, the format made for [SIGame](https://github.com/VladimirKhil/SI).

## Modules

- `composeApp` - desktop host UI and shared display UI
- `core` - game engine, models, scoring, timer
- `siq` - SIQ pack extraction and mapping into domain models
- `siq/xml` - raw XML parsing models
- `server` - embedded HTTP/WebSocket server for phones and additional Shared Displays

## Requirements

- JDK 21

## Run

Start the desktop app:

```bash
./gradlew :composeApp:run
```

On Windows:

```powershell
.\gradlew.bat :composeApp:run
```

To load a Pack directly into the lobby, pass its path at startup. Relative
paths start in the directory where you run the command. For a path with
spaces, keep the inner quotes in Gradle's `--args` value.

```bash
./gradlew :composeApp:run --args=test-board.siq
./gradlew :composeApp:run --args='"My packs/Friday quiz.siq"'
```

On Windows with Gradle or the portable executable, use

```powershell
.\gradlew.bat :composeApp:run --args=test-board.siq
.\sick.exe "C:\My packs\Friday quiz.siq"
```

If the Pack cannot be opened, the host can choose another one in the lobby.

The app starts:

- a `host` window for the operator
- a separate `display` window for the shared screen
- an embedded buzzer server at `http://localhost:8080`

The interface starts in Russian. In the host window, choose **Язык / Language → English**
to switch both desktop windows. Each player can choose a language independently
on their phone. The app and browser remember their choices. Pack content and
player names stay in the original language.

## Shared Display in a browser

On another computer on the same trusted network, open the **Shared Display**
link from **Session** in the host window: `http://<host-machine-ip>:8080/display`.
Double-click for full screen. Both desktop windows stay open. The browser
shows the board, questions, media, revealed answers and scores without
joining as a player. Move the pointer and open **Settings → Sound on this device**
to hear audio clips and video soundtracks. Adjust **Volume** there. Each tab
starts muted to avoid echoes; the host computer keeps playing as usual.

Anyone who can reach the server can watch without signing in. The page
reconnects automatically when the host loads a Pack or resets the game.

## Basic Host Flow

1. Start the app.
2. In the host window, click `Open File...` and choose a `.siq` file.
3. Scan the QR code on the shared display or open the buzzer page on player phones:
   `http://<host-machine-ip>:8080`
4. Have each player enter a name and join.
5. Click `Start Game`.
6. In a regular round, name the Chooser from the players with the lowest score.
7. The Chooser taps a price on their phone, or the host selects it on the board.
8. Use the host controls to:
   - choose the answering player manually if needed
   - mark spoken answers, written answers and Point Answers `Correct` or `Wrong`
   - `Skip Question`
   - adjust scores manually
   - advance to the next round

## Game settings

Open **Game Settings** in the lobby or from the **Game** menu. **Apply**
keeps your choices across game resets and Pack changes until you quit the app.
**Defaults** resets the form; **Cancel** discards edits. Once the game starts
the settings are read-only.

**Timers** sets whole seconds for each countdown (1–600). Time to buzz
defaults to 30 seconds; each Answering Player gets 20 seconds after a Buzz.
Individual attempts, group collection and the final have separate limits.
Under **Advanced**, set a delay to 0–60 seconds; zero skips the delay.
An announcement precedes the question. The separate delay before the
question timer starts lets players Buzz immediately on reveal. It does
not apply after the first audio/video playback or after a wrong answer.
Gameplay times below are the defaults.

**Final** controls which themes are played, who participates and who
chooses or eliminates themes. These rules do not affect regular board questions.

## Auctions

An auction looks like any other price on the board. Bidding starts immediately
on selection. The Chooser opens at the board price or higher and cannot pass.
If their score cannot cover a higher bid, the game opens at the price for them.
Other players need more than the price. Scores freeze for bidding only.

Players take 30-second turns in ascending score order after the Chooser.
The host breaks ties (randomly on timeout) and can act for a player, even
when their phone disconnects. Enter an amount or use **−**, **+** or **All in**,
then press **Bid**. The step is the highest power of ten not exceeding the
round's lowest positive price. Only **All in** can go off step, and only a
larger **All in** can beat it. **Pass** withdraws you from this auction.
Timeout opens at the board price or, on later turns, passes.

The last bidder becomes Chooser even if they lose points. After three seconds
the winner alone can answer aloud, pick an option or submit a point. No Buzz
or Skip vote is needed or available. Answer during playback or within 25 seconds
after it ends or is skipped. Replay uses answer time. The host can pause or
skip the question without scoring before settlement.

A correct answer earns the winning bid (half rounded up or double if the host
chooses). Options score automatically at full value. A wrong answer or timeout
costs the whole bid. Both windows show the bid and signed score change.
Auction answers count towards accuracy but have no Reaction Time.

## Special questions on the regular board

Special questions look like ordinary prices until selected. A host selection
acts for the Chooser. Only that cell is consumed, and the roster stays fixed
until the question ends. There is no Buzz, Host Pick, player Skip vote or
**Skip Answer**. The host can pause clocks and media, adjust live scores, or
skip without scoring before settlement or group review.

| Type | Who answers | Correct at x1 | Wrong or timeout | Next Chooser |
| --- | --- | --- | --- | --- |
| No risk | Chooser alone | Twice the board price | No loss, one miss | Same Chooser |
| Secret | Assigned player alone | Selected price | Lose selected price | Assigned player |
| For all | Everyone privately | Board price each | Lose board price each | Same Chooser, or race winner |
| Stakes for all | Everyone privately | Own private stake | Lose own stake | Same Chooser |

**No risk.** After a three-second announcement, the Chooser has one
25-second attempt. Answer during the first media playback; the clock starts
when playback ends, fails or is skipped. Replay uses answer time. At a price
of 300, the host can award 300, 600 or 1200. An Answer Option scores
automatically for 600. A submitted Point Answer stops the clock for judgment.
A wrong answer or timeout ends the question even though no points are lost.

**Secret.** The Chooser has 30 seconds to assign the question. Normally they
must choose someone else; Packs may allow self-assignment. A sole candidate is
assigned automatically. In solo play, the game announces the exception and
assigns the Chooser. Timeout chooses an eligible recipient randomly.
Assignment immediately transfers the next choice, even after a loss or skip.

The recipient has 30 seconds to choose a price, independent of their score.
Fixed prices resolve automatically; timeout chooses the minimum. Without a
Pack price, use the lowest and highest positive prices in the round, including
played cells. A stepped range offers only `minimum + n × step` values within
its bounds; an unstepped range offers its endpoints.

Ordinary Secret hides its theme and price choices until assignment.
`secretPublicPrice` shows them first. `secretNoQuestion` hides the price until
assignment, then awards the resolved amount once, without an answer, multiplier
or accuracy entry. Its result stays visible until the host continues.
Other Secrets use the same announcement and single attempt as No risk,
playing for the selected price.

**For all.** A three-second announcement opens 45 seconds of private answers,
including for players at zero or below. Text drafts follow the same saved,
versioned rules as finals. Submit locks the full text; when collection closes,
the latest saved text counts. Options and points count only after Submit.
Only readiness is public during ordinary collection. Review starts with the
lowest score, frozen when collection closes, with roster order breaking ties.
A name appears for one second before its answer. Missing answers and options
score automatically; the host judges text and points and advances manually.
The Shared Display gets the solution only after all results.

In **first-correct races**, only explicit, nonblank submissions enter, in the
order the engine receives them. The host privately judges the earliest
unresolved answer while other players may still submit. Scores and verdicts
stay hidden until collection closes. The first confirmed correct answer wins:
only earlier misses and the winner count, and the winner chooses next.
Later submissions and non-submitters remain unchanged. If nobody wins, only
submitted misses count. Drafts alone never enter a race.

**Stakes for all.** Before the announcement, each player privately confirms a
stake within 30 seconds, limited to `max(1, score)` frozen when betting opens.
Scores of 1 or less get 1 automatically. **All in** only fills the field.
Timeout or early close assigns 1 to unconfirmed players. No host proxy is
available for private stakes. Collection and review then follow ordinary
For all rules, using each stake instead of the board price.

The host's x0.5 (rounded up), x1 and x2 apply to the effective correct award.
Answer Options always use x1. Wrong answers lose the full applicable amount,
except No risk. Both windows show the base amount separately from the signed
score change. Judged answers count towards accuracy, never Reaction Time.
Private stakes and answers are discarded on exit, reset or Pack replacement.
Regular question completion returns to the board or RoundEnd, not the final's
whole-round completion flow.

## Final rounds

A Pack can begin with a final or have several in any order. By default all
players participate. Turn off **Let everyone play in the final** to admit
only positive scorers. Other players watch on their phones. Eligibility is
fixed for one question, then checked again; if nobody qualifies, the round ends.

Each theme contributes its first question. By default, positive scorers
control themes, or everyone if nobody is positive. With everyone playing,
you can also let everyone choose or eliminate themes regardless of score.
The host resolves ties and may act on a player's behalf. Each turn lasts
30 seconds; timeout picks a random remaining theme.

1. In a classic final, remove themes until one remains. Turns follow ascending
   score order, rotated so a leader removes the last theme. With **Play all
   final themes**, tap a theme to play it directly instead. Players take
   turns from the lowest score up, skipping ineligible players. After each
   cycle, turn order is recalculated from current scores. The last theme
   opens automatically.
2. Confirm a private stake on the phone within 30 seconds. The maximum is
   the player's score when betting starts. **All in** fills the field and
   still needs confirmation. Scores of 1 or less and unconfirmed stakes
   automatically get a stake of 1.
3. After a three-second countdown, type a private answer, mark a spot
   for a Point Answer, or select one Answer Option. Players can answer during
   the first media playback. The 45 seconds start after it ends or the host
   skips it. Replaying media uses answer time.
4. Tap **Submit point** or **Submit answer** to lock a point or option.
   Unsubmitted points and options count as missing. For text,
   **Submit and lock answer** commits the current text. Otherwise the last draft saved on the host counts when
   time runs out or the host closes answers. Both windows show who has
   finished. Review starts early if everyone submits.
5. Review starts with the lowest score. Each player's name appears for one
   second, then their answer appears. The game scores an Answer Option at
   reveal, adding or subtracting the full stake. For written answers and points, use
   the **x0.5**, **Correct** or **x2** buttons to award half
   the stake (rounded up), the full stake or twice the stake. **Wrong** costs
   the full stake. Missing answers settle as wrong when revealed. Both
   windows show the original stake and score change after judgment.
6. Click **Next player** to start the next reveal. After the last result,
   click **Show correct answer**, then **Continue** to return to the unplayed
   themes or end the round when none remain.

The host can pause clocks and media, close either collection early, adjust
scores at any time, or skip the rest of the final before review. When playing
all themes, **Skip Question** discards just the selected question without
scoring it, from betting until review starts. Earlier scores are retained.
Final answers count towards accuracy and have no Reaction Time.

**Privacy limit.** Anyone joining with the same name can act as that player
and recover their saved draft. Use a trusted network. Reconnecting restores
only what reached the host. The game keeps private submissions in memory
and discards them at the end of the round or on reset.

## Final standings

After the last round, both windows show players ranked by score. Tied players
share a place and every first-place player gets a trophy. The host can still
adjust scores and the standings update immediately. Click `Finish Game` to
mark the pack as finished and keep the standings on screen until the next game.

Accuracy is the share of judged answers that were correct. Running out of
answer time counts as wrong. Skips count each player's votes to skip a question.
Average Reaction Time runs from the opening of the Buzz Window to the Buzz
that gave the player a judged answer, including a Host Pick. Late Buzzes and
answers dismissed with `Skip Answer` do not affect either average.

## Playing on phones

Join by name on the host's address (or scan the QR code on the Shared Display).
The Chooser sees the current round's themes and prices in stacked rows; tapping an
available price selects immediately. Other players see who is choosing. The host
can also select; the first valid selection wins. Accepting an answer transfers
the Chooser role to the Answering Player.

The phone header shows the player's name, score and connection status. Large
Buzz and Skip buttons appear for questions with a Buzz Window.
The host engine decides whether each Buzz or Skip is eligible,
including Late Buzzes while another player answers. Reaction Time is measured
at the host, as described in [ADR 0001](docs/adr/0001-reaction-time-measured-at-host.md).

For a buzzer question with Answer Options, the Answering Player gets the
options after a Buzz or Host Pick. Tap one, change it if needed and tap
**Submit answer**. Any one of the Pack's accepted options is enough.
The game immediately adds or subtracts the full price. The result appears
on the answering phone and both desktop windows. The host cannot judge a
choice or apply a multiplier. Before submission the host can pause or use
**Skip Answer** to dismiss the attempt without scoring. If the choice is
wrong and others can still Buzz, the Shared Display highlights it for two
seconds before the next Buzz Window opens.

For Answer Options, phones receive only IDs, labels and text in Shared
Display order while eligible to choose. The answer key stays on the desktop.
A pause preserves the local choice. Reconnecting restores submission
status or the result during reveal and discards unsubmitted choices.

For a **Point Answer**, the Answering Player gets the first question image
after a Buzz, Host Pick or auction win. In a final, each finalist gets a private copy.
Tap to place or move the blue ring, pinch or use **+** and **−** to zoom,
and drag to pan. **Fit** resets the view. Rotation and pause preserve the
marker. **Submit point** locks it. Reconnecting restores submission status
and clears any unsubmitted marker.

A regular submission stops the answer timer. The host sees the player's
point alongside the red target and decides the verdict. A positive radius
gives the host a suggestion based on the displayed image. If the player
cannot use their phone, they can answer aloud. A new Buzz Window starts
with a clean image.

In a final, **Retry loading image** leaves the shared timer running. If
collection ends without a submitted point, the player loses their stake
on reveal. Only the current player's point appears during Final Review.
The Shared Display shows the target with the correct answer.

**Keep screen on during play** is checked by default on the join page. Leave the
game tab visible. The phone uses the [Screen Wake Lock API](https://developer.mozilla.org/en-US/docs/Web/API/Screen_Wake_Lock_API)
where available. On a LAN HTTP address, it instead plays a muted video stream
generated on the phone from a solid colour. This relies on
[Chromium's video wake behaviour](https://chromium.googlesource.com/chromium/src/+/main/third_party/blink/renderer/core/html/media/video_wake_lock.cc)
and needs no camera, microphone or network traffic. It stops while the tab is
hidden and when the game ends. Browser or battery settings can still let the
screen turn off. Uncheck the option before joining to save battery.

The phone reconnects automatically after a temporary connection loss. Commands
are never saved or replayed: if an acknowledgement is lost, the page refreshes
game state. Removal, reset, or loading another Pack returns the phone to joining.
Refreshing the page also uses the name-based join flow; multiple tabs with the
same name share one player's eligibility and image access. Anyone with a
live image link can fetch it. Use a trusted network. The host serves all
phone assets locally and needs network access for remote Pack media.

Transport, limits, and JSON messages are documented in
[ADR 0005](docs/adr/0005-reactive-phone-websocket.md),
[ADR 0007](docs/adr/0007-phone-answer-options.md),
[ADR 0008](docs/adr/0008-phone-point-answers.md) and the
[phone protocol](docs/phone-protocol.md).

## SIQ packs

sick plays `.siq` packs made for [SIGame](https://github.com/VladimirKhil/SI) by Vladimir Khil, for example in SIQuester. sick is a separate project, not affiliated with SIGame, and contains none of its code. The format is described by `siq_5.xsd` in that repository. sick does not include any packs: a pack's content belongs to its authors.

Support for the format is partial. sick supports regular rounds and finals with the following content.

- regular questions: players buzz and answer aloud, mark a Point Answer or submit an automatically scored Answer Option
- public auctions in regular rounds (`type="stake"` or legacy `<type name="auction" />` with a scenario)
- No risk (`noRisk`, `forYourself`, legacy `sponsored`)
- Secret (`secret`, `secretPublicPrice`, `secretNoQuestion`, legacy `cat` and `bagcat`)
- private group answers (`forAll`, including `completionMode="firstCorrect"`) and private stakes (`stakeAll`) in regular rounds
- text, image, audio and video content, from the pack or from a URL
- answers with options (`answerType="select"`) and Point Answers on an image (`answerType="point"`)

For `final` and `themeList` rounds, only the first original question of
each named theme is eligible. It must have an absent or empty type, `simple`,
`stakeAll` or `forAll`. A broken first question removes the theme.

The loader skips unsupported content.

- question types it does not know, and questions whose media file is missing from the pack
- option questions without a matching key or with anything other than one text item per option

Legacy scenarios split question and answer at the first marker, including
ordinary questions and auctions. HTML content is not rendered. A Pack loads
if at least one playable round remains.

## Build

Build all modules:

```bash
./gradlew build
```

Build only the desktop app:

```bash
./gradlew :composeApp:build
```

Run core tests:

```bash
./gradlew :core:test
```

Run the feature suites on Windows:

```powershell
.\gradlew.bat :core:test :siq:test :server:test :composeApp:desktopTest --console=plain
```

Focused phone client checks use Node's built-in test runner (no dependencies):

```powershell
node --test server/src/test/js/phone.test.cjs
```

## Portable Windows exe

```powershell
.\gradlew.bat :composeApp:packagePortableExe
```

This writes `composeApp\build\compose\binaries\main\portable\sick.exe`, one file with the app, its Java runtime and libVLC inside. It needs nothing installed. The first start of a build unpacks it to `%LOCALAPPDATA%\sick\<build id>`. Later starts reuse that folder, and folders left by older builds are deleted. Logs go to `%LOCALAPPDATA%\sick\logs`.

On Windows, Gradle downloads and checks a pinned libVLC build (`vlcVersion` in `composeApp/build.gradle.kts`). The app loads that libVLC in `run` and in packaged builds, not an installed VLC.

## Portable macOS app for Apple Silicon

Unzip `sick-macos-arm64.zip` and double-click `sick.app`. You can move the app
to another folder. Java and libVLC are included. Logs go to
`~/Library/Logs/sick/sick.log`. The local build has an ad hoc signature.
Gatekeeper may block copies downloaded from the internet until the release
is signed with Developer ID and notarized by Apple.

Build on an Apple Silicon Mac with an ARM64 JDK 21 available to Gradle.

```bash
./gradlew :composeApp:packagePortableMac
```

Gradle downloads the pinned VideoLAN disk image, verifies its SHA-256 and
mounts it read-only to copy the libraries and plugins. The app and archive
are under `composeApp/build/compose/binaries/main/` in `app/sick.app` and
`portable/sick-macos-arm64.zip`. To test the archive, unzip it in a different
folder, play a Pack containing audio and video and check the
`MediaPlayerFactory ready` log entry for a path inside `sick.app`.

## Releases

Pushing a new SemVer tag such as `v1.6.0` runs the tests and publishes both
portable builds, licences and checksums on GitHub. See the [release guide](docs/releasing.md)
for tagging, pre-releases and verification.

## License

sick is licensed under the GNU General Public License, version 3 (`LICENSE`). Portable builds include libVLC, vlcj and other third-party components. Their licences and source code links are in `THIRD-PARTY-NOTICES.md`, which goes into every portable package together with `LICENSE` and VLC's `COPYING.txt`. A release that ships `sick.exe` or `sick.app` must come with this repository's source code at the release tag. GitHub's release page attaches it automatically.
