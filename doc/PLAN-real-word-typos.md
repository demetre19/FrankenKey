# Plan: fix typos that are real words

Status: built in 2.0.222, without step 6. Follows `PRD-typing-intelligence.md` Part 7.

## Problem

`or` typed for `of` is a valid word, so `Decoder.choose_autocorrection`
keeps it. Only surrounding words can show it is wrong, and the word after it
says as much as the words before it.

## Outcome

Once the words after a slip make it clear, FrankenKey corrects it:
`one or the best` + space → `one of the best`, while `one or the other` stays.
It changes a word only when the evidence
is strong, and undoing the change stops that correction from being repeated.

## Evidence

Offline test on 4,000 film-dialogue lines (28,291 words), which neither model
was knowingly trained on. Each slip is one random nearby key, missed letter,
extra letter or swap that produces another common word. The strictness was
set on half the lines and scored on the other half.

| Method | Slips fixed | Changed to another wrong word | Correct words spoiled, per 1,000 |
|---|---|---|---|
| Word counts, words before only | 31.0 % | 1.9 % | 1.34 |
| Word counts, plus next word | 48.0 % | 1.5 % | 1.41 |
| Neural model, words before only | 55.3 % | 3.2 % | 1.06 |
| **Neural model, plus next word** | **72.3 %** | **2.3 %** | **0.78** |
| Same, stricter | 62.1 % | 1.7 % | 0.35 |
| **As built: waits past fillers, app word list** | **60.3 %** | **1.6 %** | **0.35** |

- "Word counts" used every Tatoeba pair and triple (4.5 million triples), far
  more than the app could ship, so a table in the app would do worse.
- Averaging both methods did not beat the neural model alone.
- Next word in the top 3, same lines: current table 26.6 %, model 30.0 %,
  simple mix 30.3 %.
- One following word is not always enough. Model margin for `or` → `of`, where
  the strict setting changes a word above 7.3:

  | Typed | After `the` | After the next word |
  |---|---|---|
  | `one or the other` | 8.8 (wrongly changed) | 4.3 (kept) |
  | `one or the best` | 8.8 | 11.0 (fixed) |

  So a filler word such as `the`, `a` or `my` must not settle it alone. The
  last row of the table uses this rule; the others use one following word.
- Limits: slips are generated, not recorded from a person, and phone speed is
  unmeasured. Several "spoiled" words were slang or names (`em`, `tim`).

## Model

[`youcoded/next-word-english`](https://huggingface.co/youcoded/next-word-english),
file `en.nwp.bin`, SHA-256
`d0fd7da65f8b9f12f2375f329e764d74db7556878097709def424b1dd79f710b`.

- One-layer LSTM, 23,775 words, 8-bit, 4.66 MB (4.27 MB compressed).
- ODC-By 1.0 and CC BY 2.0 FR: redistribution allowed with credit.
- Runs offline and keeps nothing between sentences.
- Published in October 2026 by one developer with almost no users. Pin the
  hash and keep our own copy.
- Its words have no apostrophes: `don't` is looked up as `dont`.

## Steps

1. **Repeatable test.** Add `scripts/eval_real_word_typos.py` with the method
   above, plus must-fix pairs (`or`/`of`, `form`/`from`, `fro`/`for`) and
   must-keep sentences (`one or the other`, `tea or coffee`, `one or two`).
   Measure the two-word rule here, before any app work.
2. **Model reader.** Add a small C++ reader through the existing
   `vendor/Android.mk` build. Check the header, sizes and checksum on load.
   Its scores must match the Python reader. If the model fails to load, the
   feature is off and typing is unaffected.
3. **Packaging.** Ship one copy for en_US, en_GB and en_AU, with a NOTICE.
   Share `context_words.bin` the same way, saving about 1.4 MB. Expected APK:
   17.7 MB → about 20.5 MB.
4. **Decision.** On the `SharedDecoder` worker, after a separator, compare the
   previous word with its one-slip neighbours using the words before it and
   the word just finished. If that word is a filler (`the`, `a`, `my`), wait
   for one more word. Replace only above the strict threshold.
5. **Editor change.** Reuse the delayed correction path in `KeyEventHandler`
   (`replace_latent_word`, `note_applied_correction`), extended to a word one
   or two places back. Check that the text is unchanged first; keep the cursor where
   it is.
6. **Better predictions.** Mix the model into `decode_next_words`, only if the
   on-device score improves and typing stays as responsive.
7. **Ship.** Changelog, README and help text, version bump, signed build,
   upload to the phone.

## Never changed

- Learned words, replacement rules, and words the user chose from the strip,
  kept through the swipe-up menu, or restored after a correction.
- Words with capitals inside a sentence, and words the model does not know.
- Password, email, web address and terminal fields; fields with autocorrect
  off.
- Text the user did not just type, or text edited since.

Nothing typed is stored, and nothing is learned automatically.

## Done when

- The on-device test fixes at least 55 % of slips and spoils at most 0.5
  correct words per 1,000. If it cannot, the feature does not ship.
- Each decision takes at most 20 ms on the Samsung phone and never delays a
  key press.
- Existing correction tests show no new failures.
- Checked on the emulator: fix, undo, fast typing, moving the cursor before
  the fix lands, and punctuation instead of a space.

## Decision

A confident match is changed automatically, with the same undo as normal
autocorrect (chosen 2026-12-28).

## Split words (2.0.224)

Space hit instead of a letter on the row above it (`everyrhj g`), or added
inside a word. Joined when at least one part is no word and the letters fit a
listed word, with up to one nearby slip from 5 letters and two from 8. Measured
by `scripts/eval_real_word_typos.py`:

| Case | Fixed | Wrong word | Missed |
|---|---:|---:|---:|
| Space for a letter | 82.7 % | 0.7 % | 16.6 % |
| and one more slip | 90.5 % | 2.4 % | 7.1 % |
| and two more slips | 99.7 % | 0.1 % | 0.2 % |

It joined 3 pairs in 28,291 correct words, and 11 of 15,630 other typos to the
word after them. The rows cover different word lengths, so they do not compare.
Judging lowercase names (`js`) left real-word results at 60.5 % / 1.7 % / 0.35.
