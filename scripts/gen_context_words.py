#!/usr/bin/env python3
"""Generate the packaged next-word context table from Tatoeba English.

Usage:
  gen_context_words.py eng_sentences.tsv.bz2 OUT.bin

Source: https://downloads.tatoeba.org/exports/per_language/eng/eng_sentences.tsv.bz2
(CC BY 2.0 FR; see assets/language_packs/NOTICE.context-words.txt). Only
aggregate rankings are written, never sentence text.

Output format (big-endian):
  "FKCW" magic, u8 version (1), u8 followers per row (N), u16 words,
  words x (u8 length, UTF-8 surface, u8 log-scaled frequency), sorted by
  lowercase surface,
  N x u16 sentence starters, N x u16 common mid-sentence words,
  u32 rows, rows x (u16 previous, N x u16), sorted by key,
  u32 rows, rows x (u16 prior, u16 previous, N x u16), sorted by key.
  Followers are strongest first; 0xFFFF = none.
"""

import bz2
import collections
import math
import re
import struct
import sys

VERSION = 1
FOLLOWERS = 6
NONE = 0xFFFF
MIN_BIGRAM_CONTEXT = 20
MIN_TRIGRAM_CONTEXT = 10
MAX_TRIGRAMS = 40000
MIN_WORD = 15
TOKEN_RE = re.compile(r"[A-Za-z]+(?:'[A-Za-z]+)?|[.!?;:]")
# People and topics the corpus reuses far more often than normal English.
CORPUS_NAMES = set("""
tom tom's mary mary's sami sami's ziri ziri's layla layla's yanni yanni's
skura skura's fadil fadil's mennad mennad's john john's alice bob bill jack
jane kate mike sam ann boston algeria algerian algiers kabylie kabyle berber
berbers esperanto tatoeba rima walid salima farid karim dan linda felix jonas
matthew gustavo ivan david martino antonio paul emily jim nancy ken marie
gabriel leonid rodrigo robert lorenzo carlos stefan donald claudio james
william oleg adriano igor michael vladimir diego santiago alberto damiano
edmundo jackson amanda mina rima's algeria's french australia australian
islam islamic muslim muslims cairo assange
""".split())
# Never offered as a prediction; typing them still works as usual.
NEVER_PREDICT = re.compile(r"(fuck|shit|bitch|cunt|faggot|nigg|whore|slut|porn"
    r"|rape|rapi|asshole|masturbat|penis|vagina|orgasm)|^(ass|asses|cock|cocks"
    r"|dick|dicks|tits|sex|sexy|sexual|suicide|retard|retarded)$")


def sentences(path):
  with bz2.open(path, "rt", encoding="utf-8") as lines:
    for line in lines:
      sentence = []
      text = line.rstrip("\n").split("\t")[-1].replace("\u2019", "'")
      for token in TOKEN_RE.findall(text):
        if token in ".!?;:":
          if sentence:
            yield sentence
          sentence = []
        else:
          sentence.append(token)
      if sentence:
        yield sentence


def main(source, out_path):
  unigrams = collections.Counter()
  casing = collections.defaultdict(collections.Counter)
  starters = collections.Counter()
  bigrams = collections.defaultdict(collections.Counter)
  trigrams = collections.defaultdict(collections.Counter)
  for sentence in sentences(source):
    words = [word.lower() for word in sentence]
    unigrams.update(words)
    if words[0] not in CORPUS_NAMES:
      starters[words[0]] += 1
    for i in range(1, len(words)):
      casing[words[i]][sentence[i]] += 1
      if words[i] in CORPUS_NAMES:
        continue
      bigrams[words[i - 1]][words[i]] += 1
      if i > 1:
        trigrams[words[i - 2], words[i - 1]][words[i]] += 1
  common = collections.Counter()
  for row in bigrams.values():
    common.update(row)

  known = set(w for w, n in unigrams.items()
      if n >= MIN_WORD and w not in CORPUS_NAMES
      and not NEVER_PREDICT.search(w))
  known = set(sorted(known, key=lambda w: (-unigrams[w], w))[:NONE])

  def ranked(counts):
    rows = [(w, n) for w, n in counts.items() if w in known]
    return [w for w, _ in sorted(rows, key=lambda r: (-r[1], r[0]))[:FOLLOWERS]]

  words = sorted(known)
  index = {word: i for i, word in enumerate(words)}
  top = max(unigrams[w] for w in words)

  def surface(word):
    forms = casing.get(word)
    return max(forms, key=lambda f: (forms[f], f)) if forms else word

  def row(followers):
    ids = [index[w] for w in followers] + [NONE] * FOLLOWERS
    return struct.pack(">%dH" % FOLLOWERS, *ids[:FOLLOWERS])

  bigram_rows = sorted((index[head], ranked(counts))
      for head, counts in bigrams.items()
      if head in index and sum(counts.values()) >= MIN_BIGRAM_CONTEXT)
  contexts = [(sum(counts.values()), key) for key, counts in trigrams.items()
      if key[0] in index and key[1] in index]
  contexts = [c for c in contexts if c[0] >= MIN_TRIGRAM_CONTEXT]
  contexts.sort(key=lambda c: (-c[0], c[1]))
  trigram_rows = sorted((index[a], index[b], ranked(trigrams[a, b]))
      for _, (a, b) in contexts[:MAX_TRIGRAMS])

  out = bytearray(b"FKCW")
  out += struct.pack(">BBH", VERSION, FOLLOWERS, len(words))
  for word in words:
    text = surface(word).encode("utf-8")
    level = round(255 * math.log1p(unigrams[word]) / math.log1p(top))
    out += struct.pack(">B", len(text)) + text + struct.pack(">B", level)
  out += row(ranked(starters)) + row(ranked(common))
  out += struct.pack(">I", len(bigram_rows))
  for head, followers in bigram_rows:
    out += struct.pack(">H", head) + row(followers)
  out += struct.pack(">I", len(trigram_rows))
  for prior, previous, followers in trigram_rows:
    out += struct.pack(">HH", prior, previous) + row(followers)
  with open(out_path, "wb") as f:
    f.write(out)
  print("%s: %d words, %d bigram and %d trigram contexts, %d bytes" % (
      out_path, len(words), len(bigram_rows), len(trigram_rows), len(out)))


if __name__ == "__main__":
  if len(sys.argv) != 3:
    sys.exit(__doc__)
  main(*sys.argv[1:])
