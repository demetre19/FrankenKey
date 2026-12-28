# scripts DOX

## Purpose

- Own source/resource generation and transformation scripts.

## Ownership

- `scripts/` owns implementations; destination subtrees own generated outputs.

## Local Contracts

- Same inputs must produce deterministic outputs.
- Prefer Python stdlib/project patterns; review supply-chain impact before adding dependencies.
- Behavior changes must update consumer contracts/docs.

- `gen_word_frequencies.py WORDLIST.combined DICT.dict OUT.bin` writes the 8-bit unigram table aligned to a Cdict (compiles `vendor/cdict/libcdict` with `cc`; output is deterministic).

- `gen_word_bigrams.py BIGRAM_WORDLIST.combined DICT.dict OUT.bin` writes ranked top-3 continuations for head words with frequency ≥ 80, aligned to a Cdict (deterministic).

- `gen_context_words.py` writes `language_packs/shared/context_words.bin` (own word list; ranked words after the last two words, the last word, a sentence start, and any word) from the pinned Tatoeba export; output is deterministic and leaves out profanity.

- `eval_real_word_typos.py` scores the rules and threshold of `ContextRepair` on film dialogue, plus must-fix and must-keep sentences. Run it when the model, the word table, the fillers or the threshold changes.

## Work Guidance

- Keep scripts simple and root-runnable unless documented otherwise.

## Verification

- Run the changed script on minimal/current input, or state why no safe invocation exists.

## Child DOX Index

- None.
