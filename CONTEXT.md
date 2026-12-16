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
The player who currently has the right to answer: the first eligible Buzz in the Buzz Window, or a Host Pick.
_Avoid_: Buzzer, winner

**Late Buzz**:
A Buzz from an eligible player that arrives after the Answering Player has been determined in the same Buzz Window. It is recorded with its Reaction Time but grants no right to answer.
_Avoid_: Too slow, rejected buzz, queued buzz

**Host Pick**:
The host manually choosing the Answering Player instead of waiting for a Buzz. It counts as that player's Buzz at the moment of the pick, so it has a Reaction Time.
_Avoid_: Manual buzz

### Questions

**Chooser**:
The player who picks the next question on the board. At the start of each regular round the host names the Chooser from the players with the lowest score; afterwards the role passes to the player who answers correctly. The Chooser keeps the role while the question plays and may buzz like anyone else.
_Avoid_: Active player, board controller

**Answer Option**:
One labelled choice on a question with SIQ `answerType="select"`. An option's position identifies it even when text repeats. A player submits one option. Several options can each be correct. The engine scores the choice automatically at full value using the Pack key. In a regular round only the Answering Player may submit. A wrong choice appears on the Shared Display for two seconds before a new Buzz Window opens. In a final each player's choice stays private until their turn in Final Review, when it settles automatically.

**Point Answer**:
A spot on the first question image (SIQ `answerType="point"`). The Answering Player marks it on their phone or answers aloud. Submitting stops the regular answer timer. In a final each finalist submits independently, and only the current player’s point appears during Final Review. The host judges every submitted point and sees a suggested verdict when the Pack supplies a positive radius (`answerDeviation`). The Shared Display marks the target only with the correct answer.
_Avoid_: Coordinates answer, map answer

**Media Replay**:
The host restarting the question's audio and video from the first one after the Media Hold has ended. The question timer keeps running: if it expires during a replay, the replay stops and the question ends. A Buzz pauses a replay the same way it pauses the first playback.
_Avoid_: Repeat, replay sound

**Media Hold**:
The stretch while the question's audio and video play for the first time, one after another in pack order, during which the question timer does not run. A failing media passes the turn to the next one. It ends after the first playback of the last media, or when the host skips it.
_Avoid_: Media pending, waiting for media

### Finals

**Final Round**:
A round with one shared question, private stakes and written answers, Answer Options or Point Answers. All players registered at entry take part. There is no Chooser or Buzz Window.

**Theme Elimination**:
Players take turns removing themes until one remains. Score groups freeze at round entry. The host resolves ties and may remove a theme on the current player's behalf.

**Stake**:
The base value of a final answer before any Score Multiplier. The limit freezes when betting opens. All in fills the maximum. A stake becomes final on confirmation or automatic assignment.

**Draft**:
The latest private text received by the engine for a player's final answer. A draft is editable until submission or the end of collection. Only a locked answer marks the player ready. Unsubmitted Answer Options and Point Answers stay on the phone and never count as Drafts.

**Final Review**:
Players appear in ascending score order frozen at review entry. Each answer appears automatically one second after the player's name. Judgment reveals the stake and applies the score change once. A missing answer settles as wrong on reveal.

### Judging

**Score Multiplier**:
The scale (x0.5, x1 or x2) the host applies to the question price or final stake when accepting an answer. x0.5 rounds up. Only the host sees the multiplier controls. They are unavailable for Answer Options. The Shared Display shows the original stake and signed score change after a final verdict. A wrong answer always costs the full price or stake.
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
