# Hold the mic to type on the TV

**Status:** approved by Bae and built 2027-01-01 (v1.7.8). Not yet tried by voice on a remote.

## Why
Typing on the TV with arrow keys is slow, in Plex search most of all. The
remote already has a mic and gets text back from Home Assistant.

## Behaviour (Bae's choice: hold, talk, release)
- **Tap mic:** Assist, as now. It starts on release, so the app can tell a tap from a hold.
- **Hold mic (0.4 s):** small buzz, overlay says "Type on Club TV" (or Bedroom TV).
  Talk while holding.
- **Release:** recording stops and the text goes to the TV. Pauses while holding
  don't end it. The existing 30 s cap stays.
- **Nothing heard:** says so, sends nothing.
- **Failure:** overlay shows what was heard and "Couldn't type it on the TV".
- The text never reaches the assistant, so it can't control the house.

## Where the text goes
- The TV is `TvFocus.activeProfile`, fixed when the hold starts.
- **Plex's search page:** taps the letters on its grid (fixed positions, tested on
  the Club TV: "the matrix" in 0.7 s). Clears the old search first.
  The SEARCH intent was tried and dropped: it opens Plex's phone-style search and
  loses the text. `input text` does nothing there either.
- **Anywhere else in Plex:** the remote's own Plex search opens with the words
  filled in, so a film that's playing isn't interrupted.
- **Other apps:** `input text`, only while the TV's keyboard is up, otherwise
  "Select a text box on the Club TV first". It doesn't press OK.
- The TV's answer comes back in the adb entity's `adb_response`, matched by a token.
- Both go through `androidtv.adb_command`. No adb means a plain failure message
  (true of the bedroom TV on 2027-01-01).

## Approaches
1. **Hold to type, tap for the house. Picked.** Predictable, keeps both uses.
2. Tap detects an open TV keyboard. No hold, but Plex may not report its own
   keyboard, and a wrong guess sends a film title to the assistant.
3. Mic only types. Simplest, loses Assist on the button.

## Build notes
- `VoiceSession`: a dictation run with `start_stage` and `end_stage` both `stt`,
  `no_vad: true`, ended by `stopListening()` on release. A release before
  `run-start` arrives must still end the run.
- `InputViewModel`: mic press, hold and release effects in place of the single
  toggle on key-down. Guide text gains the hold.
- Speech is untrusted shell input: keep letters, digits, spaces and basic
  punctuation, then quote it. Unit-test quotes, `;`, `$`, backticks and `%s`.

## Done when
- Unit tests pass for tap, hold, early release and text cleaning.
- On .141: Plex search and one ordinary app's text box both work, a mid-sentence
  pause doesn't cut off, and tap still talks to the house.

## Not included
Dictating passwords, voice commands such as "delete", the wake word, other remotes
until .141 is proven.
