# suggestions DOX

## Purpose

- Own shared decoding, request control, ranking/personalization, touch geometry, and candidate presentation.

## Ownership

- `Decoder` owns synchronous scoring; `SharedDecoder` owns worker serialization/resources/stale rejection/presentations; `CandidateRole`, `CandidateSource`, `EditorContext` and `SuggestionAcceptor` are the cross-lane seams; parent owns IME routing/session integration.

## Local Contracts

- Suggestions and separator autocorrect share one immutable request; no main-thread/commit-time decode. Preview is bounded; separators escalate the exact request to full nearby/Hunspell work.
- Three-code-point early correction requires complete evidence, same-length one-substitution Cdict winner, explicit frequency/literal/runner-up margins (any one-edit word is a runner-up, whatever its length), and equality with exhaustive output.
- Pending boundaries commit literal separators immediately. Late correction requires identical request/session/connection/cursor/source; unrelated or out-of-window mutation freezes literal text.
- Retain a bounded worker result queue. Parent may replace ≤48 preceding unchanged absolute ranges within ≤3 following sentences/768 UTF-16 units; unreadable/raw editors are excluded. Only the current request publishes visibly.
- Preserve touch traces only for identical normalized word/cursor/code-point count with complete readback.
- Native recall is bounded, Unicode-scalar/layout-coordinate aware, and completes nearby/Hunspell passes for unknown words. Resource/corruption failures fail closed.
- Truncation alone does not veto a clear recognized one-edit winner; two-edit repairs require complete evidence. Apply explicit omission/deletion ambiguity gates for short words and repeated letters.
- `CandidateRole` is the strip's public role enum. Roles with no display or accept handler render and read as plain words; no debug or source labels are shown.
- `SharedDecoder.register_source` adds worker-side `CandidateSource`s whose pinned candidates merge ahead of ranked words in READY, NFC-deduplicated, capped at six entries with the ranked remainder. Sources answer in ≤2 ms with no post-warm-up I/O.
- `DomainSuggestions` is the email-domain `CandidateSource`: in EMAIL-class editors only, text ending `@` + a valid partial domain suffix pins the static ranked domain list (bare `@` pins the top list). Its `EMAIL_DOMAIN` candidates replace the whole `@…` span with `local@domain ` in one commit via `KeyEventHandler.domain_suggestion_entered`; they never touch the learned-words store.
- `EditorContext` snapshots editor class, personalized-learning flag, bounded surrounding text, and locale on the main thread; each request carries the context captured when it was made.
- `CandidatesView` sends every tap, swipe-accept and learn gesture through `IKeyEventHandler.candidate_accepted(ticket, role, text)`, dispatched by `SuggestionAcceptor` role registrations; `candidate_long_pressed(ticket, role, text)` fires at the platform long-press without consuming the tap. Unregistered roles are dropped.
- `KeyEventHandler.BackspaceHook` (`isRepeat` flag) and `Pointers.SpaceGestureHook` (raw 16-way direction, pre-snap) are ordered hook lists that default empty.
- Only exact current `RequestKey` may publish, commit, learn/forget, or accept actions; PENDING/EMPTY are inert. Prepared tokens require valid captured session/domain.
- Prewarm exact resource descriptors; same-key worker resources survive sessions and changes advance by epochs.
- Treat matching Cdict or bundled Hunspell as installed; never show a false install banner.
- Edit costs follow LatinIME proportions (omission 6 Q8, extra tap about 9.3 Q8, repeated-letter variants cheaper, transposition 4 Q8, neighbour slip 1.5 + 5·d² Q8 with d in key widths, so an exact tap on the neighbour costs more than a missed letter but an edge tap does not). `Geometry` places keys from the left edge like `Keyboard2View`; its positions and these costs are tuned together. Personalization and `ContextRepair` share `Geometry.are_neighbours`. The 0–255 pack unigram (`WordFrequencies`, through `LanguageModel.with_unigrams`) scores 14 per step and repairs wrapped 4-bit levels; without it, ranking falls back to 128 per Cdict level. Check scoring changes with the offline Decoder evaluation against `androidTest/assets` oracles.
- The pack's `WordBigrams` (`LanguageModel.with_word_bigrams`) gives up to three ranked Cdict continuations of the previous word. In ranking they add context weight 3/2/1, below the decisive-context threshold of 8, so they never override a valid literal. In the empty-request strip they rank at 14.5/13.5/12.5 on the 1–15 short-word prior scale, after trigram context and personal pairs.
- `ContextWords` (`LanguageModel.with_context_words`) ranks what follows the last two words, else the last word. `decode_next_words` uses it first, then the older tables, then common words (capitalised starters after a sentence end), so running text always has at least three predictions. An empty field has none and keeps the Reader strip.
- The previous words come from the request's `EditorContext.words_before`, which covers taps, cursor moves and unknown words alike. Tracked context is only the fallback for unreadable, terminal, email and URI editors. `PersonalizationStore.set_context` is memory only.
- The strip orders unfinished words separately (`with_completions`): words that continue the typed letters cost little per missing letter, words that change them cost more. This never affects what a separator commits; a pending autocorrection, shortcut, or valid literal of three or more letters stays first. Running text gets suggestions from the first letter.
- For an unknown literal, an open choice goes to the one-edit word that usually follows the previous words, and a repair yields to a one-edit word at least `COMMON_REPAIR_GAP` more frequent (`lke`→`like`, not `lek`). Context never replaces a valid word with a less frequent one.
- `ContextRepair` finds typed real words that are slips (`one or the best`). It compares a word with the plain `ContextWords` words one slip away, using `WordModel` and the sentence around it, once a word that is not a filler (`the`, `my`…) follows. `SharedDecoder.check_context` runs it on the worker when no decode waits. `KeyEventHandler` only applies it to unchanged words finished by typing in this session, never to picked, hand-edited, taught or rule words, and undo rejects the pair like any correction. It also joins two typed parts split by a stray space (`everythi g`) when at least one is no word, using what was typed before autocorrect changed the parts. Names are only protected when capitalized. Keep its rules in step with `scripts/eval_real_word_typos.py`. Without a model the feature is off.
- A space pressed directly after a suggestion's automatic space is absorbed once, so it never becomes a full stop.
- Ranking deterministically combines dictionary, geometry, frequency, unigram, bounded bigram/trigram, and typo evidence; no debug labels. Retain up to six ranked single-line words: show ranks 1–3 first, let a left swipe bring ranks 4–6 in from the right, and let a right swipe return; keep the emoji slot separate.
- Credential-protected vocabulary stays reversible. Explicit Teach persists only after positive confirmation, including safe prose sessions whose host disabled passive personalization. Unknown-literal repetition uses a bounded session-only counter and requests review on the third exact commit without persisting passive observations. A user choice may keep the word, install a fixed exact replacement, or permanently delegate to the best safe recognized/learned candidate until that rule is edited/deleted. Fixed exact replacements reserve their candidate before every bounded dictionary, Hunspell, adaptive, and personal provider and the final explicit selection bypasses heuristic edit-distance gates.
- Correction IDs use NFC lowercase exact editor text, not accent-folded keys. Learned correction evidence is an exact previous/source/target triple; packaged locale priors may use one or two preceding words from corpus-derived high-confidence sequences, but code must not hardcode phrases or synthesize cross-products.
- Exact evidence outranks related evidence from first acceptance; four accepted exact corrections may override protected literals. Related adjacent-key evidence never unlocks override.
- No automatic learning. Words and corrections are saved only from the swipe-up review dialog, the third-repeat review dialog, the Learned Words screen, or a user-started contacts import. Typing, suggestion taps, automatic corrections and touch positions never write vocabulary, correction pairs, word pairs or calibration. Vocabulary policy v3 deletes whatever earlier builds stored that way, once.
- Learn and forget gestures always ask first, through `Utils.show_prompt_on_ime`: the dialog must not take focus, or the editor session ends and the answer is lost.
- Undoing an applied correction (editing it in place into something else, or deleting it and retyping the original) commits what the user typed and records a rejection. A pair whose doubled rejections reach its exact evidence stays in the strip but is never applied automatically; explicit replacement rules are exempt.
- Protect cold short all-caps tokens, valid/learned/technical/proper-name literals, ambiguous short repairs, and lowercase requests from improper casing.
- Narrow exceptions remain explicit: a Cdict shortcut alias (`index != original_index`, target differing beyond case/accents) autocorrects an unrecognized, untaught literal immediately (`wierd`→`weird`, `alot`→`a lot`) and otherwise only leads the strip (`cant`→`can't`); lowercase input matching only an all-caps entry yields to an adjacent transposition at least 50 unigram steps more frequent (`nad`→`and`, never `usb`→`sub`); shortcuts never rewrite cold short all-caps input; lowercase `j`→`I`; a unique nearby frequent Cdict substitution for unlearned lowercase 2–3-letter tokens absent from Cdict; decisive context repair; supported 3-letter adjacent transposition; validated contraction/apostrophe repairs; exact learned policy for `im`→`I'm`; validated deterministic English inflections.
- Changed replacements retain learning tokens only until the next accepted action. Backspace/cursor movement settle replacements and never restore source.
- Forgetting removes evidence where the word is source/target; clear-all also clears inactive prewarmed state.

## Work Guidance

- Keep bounds, constants, margins, merging, and ties explicit/deterministic; all Cdict/Hunspell/personalization access, including deliberate Teach writes from stateless sessions, stays on the `SharedDecoder` worker.

## Verification

- Run `ContextWordsTest`, `SuggestionPersonalizationTest`, `CdictSpatialQueryTest`, `SharedDecoderTest`, `CandidatesViewPresentationTest`, `AutocorrectScoringTest`, and relevant key-event tests.

## Child DOX Index

- None.
