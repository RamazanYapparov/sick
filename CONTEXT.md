# SICK

Desktop host for SIQ quiz games: the host runs the game, players buzz in from their phones, and the Shared Display shows the board and scores to the room.

## Language

### Room

**Shared Display**:
The window on the screen the whole room sees: the board, the question with its media, the timer and the scores. It shows an answer only once the answer is shown, and it is the only window that plays sound.
_Avoid_: Display, shared screen, projector

### Buzzing

**Buzz**:
A player's press of the buzzer button on their phone, claiming the right to answer the current question.
_Avoid_: Click, press, tap

**Buzz Window**:
The interval during which buzzes for the current question are accepted. It opens when the question is revealed, and reopens after a wrong answer leaves other players eligible or after the game resumes from a pause.
_Avoid_: First opportunity, buzz phase

**Reaction Time**:
Time from the opening of the current Buzz Window to the moment a Buzz reaches the host.
_Avoid_: Click time, buzz time, latency

**Answering Player**:
The player who currently has the right to answer through a Buzz, a Host Pick, a winning Bid or a direct special-question attempt.
_Avoid_: Buzzer, winner

**Late Buzz**:
A Buzz from an eligible player that arrives after the Answering Player has been determined in the same Buzz Window. It is recorded with its Reaction Time but grants no right to answer.
_Avoid_: Too slow, rejected buzz, queued buzz

**Host Pick**:
The host manually choosing the Answering Player instead of waiting for a Buzz. It counts as that player's Buzz at the moment of the pick, so it has a Reaction Time.
_Avoid_: Manual buzz

### Questions

**Chooser**:
The player who picks the next question on the board. At the start of each regular round the host names the Chooser from the players with the lowest score. A correct buzzer answer transfers the role, as do winning an Auction and receiving a Secret, even before answering. No risk and ordinary group questions retain the Chooser; a first-correct race transfers the role to its winner.
_Avoid_: Active player, board controller

**Answer Option**:
One labelled choice on a question with SIQ `answerType="select"`. An option's position identifies it even when text repeats. A player submits one option. Several options can each be correct. The engine scores the choice automatically at the effective x1 award using the Pack key. In a single-player attempt only the Answering Player may submit. If another Buzz Window is possible, a wrong choice appears on the Shared Display before it opens (two seconds by default). In private group collection each player's choice stays private until review; race verdicts stay private until collection closes.

**Point Answer**:
A spot on the first question image (SIQ `answerType="point"`). The Answering Player marks it on their phone or answers aloud. Submitting stops a single-player attempt's timer. In private group collection each participant submits independently, and only the current player’s point appears during review. The host judges every submitted point and sees a suggested verdict when the Pack supplies a positive radius (`answerDeviation`). The Shared Display marks the target only with the correct answer.
_Avoid_: Coordinates answer, map answer

**Media Replay**:
The host restarting the question's audio and video from the first one after the Media Hold has ended. The question timer keeps running: if it expires during a replay, the replay stops and the question ends. A Buzz pauses a replay the same way it pauses the first playback.
_Avoid_: Repeat, replay sound

**Media Hold**:
The stretch while the question's audio and video play for the first time, one after another in pack order, during which the question timer does not run. A failing media passes the turn to the next one. It ends after the first playback of the last media, or when the host skips it.
_Avoid_: Media pending, waiting for media

### Special questions

**No risk**:
One direct attempt by the Chooser. A correct answer earns twice the board price before any Score Multiplier. A wrong answer or timeout loses nothing but counts as a miss.

**Secret**:
A question the Chooser assigns to a recipient, who sets its price and immediately becomes the next Chooser. Ordinary Secret reveals the theme and price choices after assignment; Public Price Secret reveals them first. Secret without a question awards the resolved price without an attempt or accuracy entry.

**For all**:
A regular board question answered privately by the frozen roster at the board price. Ordinary collection uses saved text Drafts and reviews every player. A first-correct race counts explicit submissions in engine acceptance order, settling only misses before the winner and the winner; without a winner, only submitted misses count.

**Stakes for all**:
A regular board question with private stakes followed by ordinary For all collection and review. It consumes one cell and retains the Chooser, without Theme Elimination.

**Group Review**:
Review of private answers to a regular board question. Players appear in ascending score order frozen when collection closes, with roster order breaking ties. A name precedes the answer by one second by default; judgment reveals the base amount and signed score change. A race reviews only the submissions that count.

### Auctions

**Auction**:
A regular question for which players compete publicly for one exclusive attempt. The Chooser opens. The winner becomes the next Chooser and answers without a Buzz Window.

**Bid**:
A public offer to play for a particular amount instead of the board price. Unlike a private final Stake, a Bid must beat the previous one. Passing withdraws a player for this Auction only.

**All in**:
A voluntary Bid of the player's entire score frozen when bidding opened. Only a higher All in can beat it. A forced opening at the board price is not All in.

### Finals

**Final Round**:
A round with one shared question or one per theme, private stakes and written answers, Answer Options or Point Answers. Participation is fixed before each question: all players by default, or only positive scorers. There is no board Chooser or Buzz Window.

**Theme Elimination**:
Players take turns removing themes until one remains. Score groups freeze at round entry. The host resolves ties and may remove a theme on the current player's behalf.

**Final Theme Selection**:
When playing all themes, players choose the next theme directly instead of eliminating themes. Played and skipped themes leave the pool. Eligible players take turns from lowest score up, with score groups frozen for one cycle. The host breaks ties and may choose for the current player.

**Stake**:
The private base value of a Final Round or Stakes for all answer before any Score Multiplier. The limit freezes when betting opens. All in fills the maximum. A stake becomes final on confirmation or automatic assignment.

**Draft**:
The latest private text received by the engine for a player's final or regular group answer. A draft is editable until submission or the end of collection. Only a locked answer marks the player ready. Unsubmitted Answer Options and Point Answers stay on the phone and never count as Drafts. A race requires explicit Submit; a Draft alone does not enter it.

**Final Review**:
Players appear in ascending score order frozen at review entry. Each answer appears automatically after the player's introduction (one second by default). Judgment reveals the stake and applies the score change once. A missing answer settles as wrong on reveal.

### Judging

**Score Multiplier**:
The scale (x0.5, x1 or x2) the host applies to the effective correct award: the question price, twice the price for No risk, selected Secret price, winning Bid or private Stake. x0.5 rounds up. Only the host sees the multiplier controls. They are unavailable for Answer Options. The Shared Display shows the base amount and signed score change separately after judgment. A wrong answer costs the full applicable amount, except No risk.
_Avoid_: Bonus, coefficient

### Packs

**Pack**:
A SIQ quiz file the host runs a game from. A Pack is recognised by the id its author's editor wrote into it (by file name and size when it has none), so a re-downloaded copy under another file name is the same Pack. Whether it is Played or Finished belongs to the Pack, not the file: it outlives the file being deleted, and the Pack can be loaded from any folder.
_Avoid_: Package, quiz file, SIQ

**Played**:
A Pack is Played once the host starts a game with it. Its last played date is the most recent such start; loading a Pack without starting does not count.
_Avoid_: Used, opened

**Finished**:
A Pack is Finished once a game with it reaches the end of its last round, rounds the host skipped included. It stays Finished even if a later game with it is abandoned.
_Avoid_: Completed (that means an answered question on the board), done
