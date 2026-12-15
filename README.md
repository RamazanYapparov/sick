# sick

Desktop quiz game host for SIQ question packs, the format made for [SIGame](https://github.com/VladimirKhil/SI).

## Modules

- `composeApp` - desktop host UI and shared display UI
- `core` - game engine, models, scoring, timer
- `siq` - SIQ pack extraction and mapping into domain models
- `siq/xml` - raw XML parsing models
- `server` - embedded HTTP/WebSocket server for the phone page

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

The app starts:

- a `host` window for the operator
- a separate `display` window for the shared screen
- an embedded buzzer server at `http://localhost:8080`

## Basic Host Flow

1. Start the app.
2. In the host window, click `Load Pack` and choose a `.siq` file.
3. Add players in the `Players` section.
4. Open the buzzer page on player phones:
   `http://<host-machine-ip>:8080`
5. Click `Start Game`.
6. Name the Chooser from the players with the lowest score.
7. The Chooser taps a price on their phone, or the host selects it on the board.
8. Use the host controls to:
   - choose the answering player manually if needed
   - mark answers `Correct` or `Wrong`
   - `Skip Question`
   - adjust scores manually
   - advance to the next round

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
Buzz and Skip buttons appear as the question is revealed and stay visible while
a player answers. Players answer aloud. Question content and answers remain on
the desktop windows. The host engine decides whether each Buzz or Skip is eligible,
including Late Buzzes while another player answers. Reaction Time is measured
at the host, as described in [ADR 0001](docs/adr/0001-reaction-time-measured-at-host.md).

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
same name share one player's eligibility. All phone assets are served locally;
internet access is unnecessary during play.

Transport, limits, and JSON messages are documented in
[ADR 0005](docs/adr/0005-reactive-phone-websocket.md) and the
[phone protocol](docs/phone-protocol.md).

## SIQ packs

sick plays `.siq` packs made for [SIGame](https://github.com/VladimirKhil/SI) by Vladimir Khil, for example in SIQuester. sick is a separate project, not affiliated with SIGame, and contains none of its code. The format is described by `siq_5.xsd` in that repository. sick does not include any packs: a pack's content belongs to its authors.

Support for the format is partial. sick plays the regular rounds of a pack with:

- regular questions: players buzz, answer aloud, and the host judges
- text, image, audio and video content, from the pack or from a URL
- answers with options (`answerType="select"`) and Point Answers on an image (`answerType="point"`)

Everything else is left out when the pack loads:

- final rounds
- bet (stake) questions, cat-in-the-bag (secret) questions and no-risk questions
- question types it does not know, and questions whose media file is missing from the pack

"For all" questions are played as regular questions: the first to buzz answers. HTML content is not rendered. A pack with no regular round left does not load.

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
.\gradlew.bat :core:test :server:test :composeApp:desktopTest --console=plain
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

## License

sick is licensed under the GNU General Public License, version 3 (`LICENSE`). Packaged builds include libVLC, vlcj and other third-party components. Their licences and source code links are in `THIRD-PARTY-NOTICES.md`, which goes into every package together with `LICENSE` and VLC's `COPYING.txt`. A release that ships `sick.exe` must come with this repository's source code at the release tag. GitHub's release page attaches it automatically.
