#!/usr/bin/env python3
"""Measure context correction of typos that are real words (or -> of) and of
words split by a stray space (everythi g -> everything).

Usage:
  eval_real_word_typos.py en.nwp.bin context_words.bin movie_lines.txt

movie_lines.txt is from the Cornell Movie-Dialogs Corpus, which the model was
not built from. Every slip is one nearby key, missed letter, extra letter or
swap that turns a word into another model word. Strictness is set on half the
lines and scored on the other half. Needs numpy.
"""

import collections
import math
import random
import re
import struct
import sys

import numpy as np

LINES = 4000
RATES = (0.0005, 0.001, 0.002)
# Words that say little about the word before them; the one after decides.
FILLERS = set("a an the my your his her its our their this that these those "
    "some any no".split())
MUST_FIX = """one or>of the best|most or>of the time|a cup or>of tea
one or>of my friends|i'm form>from london|this is fro>for you
she is one or>of the people|one or>of them|i want tot>to go home"""
MUST_KEEP = """one or>of the other|you can have one or>of the other
pick one or>of the other|tea or>of coffee|one or>of two
the colour>color of my car|in the centre>center of town|a grey>gray day
the theatre>theater was full|my favourite>favorite colour is red"""


class Model:
  def __init__(self, path):
    data = open(path, "rb").read()
    assert data[:8] == b"SWKBNWP1"
    _, _, v, d, h, size, _, _ = struct.unpack("<6I2f", data[8:40])
    self.words = data[40:40 + size].decode().split("\n")
    self.ids = {word: i + 3 for i, word in enumerate(self.words)}
    at = 40 + (size + 15) // 16 * 16

    def matrix(rows, columns):
      nonlocal at
      q = np.frombuffer(data, np.int8, rows * columns, at)
      at += (rows * columns + 15) // 16 * 16
      scale = np.frombuffer(data, np.float32, rows, at)
      at += rows * 4
      return (q.reshape(rows, columns) * scale[:, None]).astype(np.float32)

    self.d, self.h = d, h
    self.emb = matrix(v, d)
    self.out_bias = np.frombuffer(data, np.float32, v, at)
    at += v * 4
    self.wih, self.whh = matrix(4 * h, d), matrix(4 * h, d)
    self.bias = np.frombuffer(data, np.float32, 4 * h, at)
    at += 16 * h
    self.proj = matrix(d, h)

  def id(self, word):
    return self.ids.get(word.replace("'", ""), 0)

  def step(self, tokens, h, c):
    sigmoid = lambda x: 1 / (1 + np.exp(-x))
    z = self.emb[tokens] @ self.wih.T + h @ self.whh.T + self.bias
    i, f, cell, o = np.split(z, 4, 1)
    c = sigmoid(f) * c + sigmoid(i) * np.tanh(cell)
    return (sigmoid(o) * np.tanh(c)) @ self.proj.T, c

  def log_probs(self, h):
    logits = h @ self.emb.T + self.out_bias
    logits -= logits.max(1, keepdims=True)
    return logits - np.log(np.exp(logits).sum(1, keepdims=True))

  def scores(self, rows):
    """rows of equal-length token lists -> log-probability of each token."""
    rows = np.array(rows)
    h = np.zeros((len(rows), self.d), np.float32)
    c = np.zeros((len(rows), self.h), np.float32)
    out = []
    tokens = np.ones(len(rows), int)
    for column in rows.T:
      h, c = self.step(tokens, h, c)
      out.append(self.log_probs(h)[np.arange(len(rows)), column])
      tokens = column
    return np.array(out).T


def neighbour_keys():
  keys = {}
  for y, (row, offset) in enumerate((("qwertyuiop", 0), ("asdfghjkl", .5),
      ("zxcvbnm", 1.5))):
    for x, key in enumerate(row):
      keys[key] = (x + offset, y)
  return {a: [b for b in keys if a != b
      and math.dist(keys[a], keys[b]) < 1.3] for a in keys}


NEAR = neighbour_keys()


def slips(word, vocabulary):
  """Words in [vocabulary] that one typing slip turns [word] into."""
  out = set()
  for i, key in enumerate(word):
    out.update(word[:i] + c + word[i + 1:] for c in NEAR[key])
    out.update(word[:i] + c + word[i:] for c in NEAR[key] + [key])
    out.update(word[:i + 1] + c + word[i + 1:] for c in NEAR[key])
    out.add(word[:i] + word[i + 1:])
    if i + 1 < len(word):
      out.add(word[:i] + word[i + 1] + key + word[i + 2:])
  out.discard(word)
  return sorted(w for w in out if w in vocabulary)


def table_words(path):
  data = open(path, "rb").read()
  at, out = 8, set()
  for _ in range(struct.unpack(">H", data[6:8])[0]):
    size = data[at]
    out.add(data[at + 1:at + 1 + size].decode())
    at += size + 2
  return out


def split_sources(first, second, table, by_length):
  """ContextRepair.join without the model's choice between several words."""
  known = {"a", "i", "u", "r"}
  is_word = lambda w: w in known if len(w) == 1 else w in table
  one, two = is_word(first), is_word(second)
  if (one and two or len(first) == 1 and two or len(first + second) < 3
      or one and second in ("s", "t", "d", "m", "ll", "re", "ve")):
    return []
  size = len(first) + len(second) + 1
  limit = 0 if size < 5 or one and len(second) == 1 else 1 if size < 8 else 2
  found = {first + second: 0} if first + second in by_length[size - 1] else {}
  for word in by_length[size]:
    if word[len(first)] in "zxcvbnm":
      rest = word[:len(first)] + word[len(first) + 1:]
      pairs = [(a, b) for a, b in zip(rest, first + second) if a != b]
      if len(pairs) <= limit and all(a in NEAR[b] for a, b in pairs):
        found[word] = len(pairs)
  return [w for w in found if found[w] == min(found.values())]


def evaluate_splits(model, table, lines):
  known = {w.lower() for w in table} | {
      w.lower().replace("'", "") for w in table}
  by_length = collections.defaultdict(set)
  for word in table:
    if re.fullmatch("[a-z]{2,}", word) and model.id(word):
      by_length[len(word)].add(word)
  plain = set().union(*by_length.values())

  def join(before, first, second):
    if "'" in first + second:
      return None
    options = split_sources(first, second, known, by_length)
    if len(options) < 2:
      return options[0] if options else None
    tokens = [model.id(w) for w in before[-15:]]
    total = model.scores([tokens + [model.id(o)] for o in options])[:, -1]
    return options[int(np.argmax(total))]

  def slip(word):
    i = random.randrange(len(word))
    return word[:i] + random.choice(NEAR[word[i]]) + word[i + 1:]

  print("Words split by a stray space")
  joined = [(a, b, join(line[:i], a, b)) for line in lines
      for i, (a, b) in enumerate(zip(line, line[1:]))]
  joined = [j for j in joined if j[2]]
  print(f"  {len(joined)} joins in {sum(map(len, lines))} correct words:",
      ", ".join(f"{a} {b} > {w}" for a, b, w in joined))
  typos = [(line[:i], slip(a), b) for line in lines
      for i, (a, b) in enumerate(zip(line, line[1:]))
      if a in plain and len(a) > 2]
  wrong = [(a, b, join(before, a, b)) for before, a, b in typos]
  wrong = [j for j in wrong if j[2]]
  print(f"  {len(wrong)} joins of {len(typos)} other typos to the next word:",
      ", ".join(f"{a} {b} > {w}" for a, b, w in wrong[:30]))
  for slips_ in (0, 1, 2):
    counts = collections.Counter()
    for line in lines:
      for i, word in enumerate(line):
        spots = [j for j in range(1, len(word) - 1) if word[j] in "cvbnm"]
        if word not in plain or len(word) < (4, 5, 8)[slips_] or not spots:
          continue
        j = random.choice(spots)
        typed = list(word)
        for k in random.sample([k for k in range(len(word)) if k != j],
            slips_):
          typed[k] = random.choice(NEAR[typed[k]])
        typed = "".join(typed)
        found = join(line[:i], typed[:j], typed[j + 1:])
        counts["fixed" if found == word else "wrong" if found
            else "missed"] += 1
    total = sum(counts.values())
    print(f"  space for a letter and {slips_} more slips:", ", ".join(
        f"{k} {100 * counts[k] / total:.1f}%"
        for k in ("fixed", "wrong", "missed")), f"of {total}")


def main(model_path, table_path, corpus_path):
  random.seed(7)
  model = Model(model_path)
  table = table_words(table_path)
  contractions = {w.lower().replace("'", "") for w in table if "'" in w} - {
      w for w in table if "'" not in w}
  vocabulary = {w for w in model.words if re.fullmatch("[a-z]{2,}", w)
      and w not in contractions}
  # Only words the app may suggest are offered as corrections; no names.
  sources = {w: slips(w, vocabulary) for w in vocabulary & table}
  targets = collections.defaultdict(list)
  for word, typed in sources.items():
    for slip in typed:
      targets[slip].append(word)
  lines = []
  for line in open(corpus_path, encoding="latin1"):
    for part in re.split(r"[.?!]+", line.split("+++$+++")[-1]):
      words = re.findall(r"[a-z]+(?:'[a-z]+)?", part.lower())
      if 4 <= len(words) <= 15:
        lines.append(words)
  random.shuffle(lines)
  lines = lines[:LINES]
  evaluate_splits(model, table, lines)
  items = []
  for k, line in enumerate(lines):
    for i, word in enumerate(line):
      if targets.get(word):
        items.append((k, i, word, word))
      if sources.get(word):
        items.append((k, i, random.choice(sources[word]), word))
  rows = [(q, word) for q, item in enumerate(items)
      for word in [item[2]] + targets[item[2]]]

  # Token scores of the changed word and up to two words after it.
  scored = np.zeros((len(rows), 3), np.float32)
  groups = collections.defaultdict(list)
  for r, (q, word) in enumerate(rows):
    k, i = items[q][:2]
    sentence = lines[k][:i] + [word] + lines[k][i + 1:i + 3]
    groups[len(sentence)].append((r, i, [model.id(w) for w in sentence]))
  for group in groups.values():
    for start in range(0, len(group), 2048):
      batch = group[start:start + 2048]
      s = model.scores([tokens for _, _, tokens in batch])
      for (r, i, tokens), row in zip(batch, s):
        tail = row[i:]
        scored[r, :len(tail)] = tail
  by_item = collections.defaultdict(list)
  for r, (q, _) in enumerate(rows):
    by_item[q].append(r)
  words = [sum(len(l) for k, l in enumerate(lines) if k % 2 == half)
      for half in (0, 1)]
  print(f"{len(lines)} lines, {sum(words)} words, "
      f"{sum(i[2] != i[3] for i in items)} slips, {len(vocabulary)} model words")

  def evaluate(name, span):
    results = []
    for q, (k, i, typed, truth) in enumerate(items):
      n = span(lines[k], i)
      if n is None:
        results.append((k % 2, -99, typed == truth, None, q))
        continue
      total = scored[by_item[q], :n + 1].sum(1)
      best = 1 + int(np.argmax(total[1:]))
      results.append((k % 2, float(total[best] - total[0]), typed == truth,
          rows[by_item[q][best]][1], q))
    tune = sorted((r[1] for r in results if r[0] == 0 and r[2]), reverse=True)
    test = [r for r in results if r[0] == 1]
    typed = [r for r in test if not r[2]]
    print(name)
    for rate in RATES:
      limit = tune[int(rate * words[0])]
      hit = [r for r in typed if r[1] > limit]
      right = sum(r[3] == items[r[4]][3] for r in hit)
      spoiled = [r for r in test if r[2] and r[1] > limit]
      print(f"  margin > {limit:4.1f}: fixed {100 * right / len(typed):.1f}%, "
          f"wrong word {100 * (len(hit) - right) / len(typed):.1f}%, "
          f"spoiled {1000 * len(spoiled) / words[1]:.2f} per 1,000 words")
    return results

  def one(line, i):
    return 1 if i + 1 < len(line) else None

  def two(line, i):
    return 2 if i + 2 < len(line) else one(line, i)

  def filler(line, i):
    if i + 1 < len(line) and line[i + 1] in FILLERS:
      return 2 if i + 2 < len(line) else None
    return one(line, i)

  evaluate("One word after", one)
  evaluate("Always two words after", two)
  results = evaluate("One word after, two past a filler", filler)
  print("Strongest spoiled words:")
  for _, margin, _, best, q in sorted((r for r in results if r[2]),
      key=lambda r: -r[1])[:25]:
    k, i, typed, _ = items[q]
    print(f"  {margin:4.1f} {typed} > {best}: {' '.join(lines[k])}")

  for title, cases in (("Must fix", MUST_FIX), ("Must keep", MUST_KEEP)):
    print(title)
    for case in re.split(r"[|\n]", cases):
      line = case.split()
      i = next(j for j, w in enumerate(line) if ">" in w)
      typed, intended = line[i].split(">")
      line[i] = typed
      n = filler(line, i) or 1
      options = [typed] + [w for w in targets.get(typed, []) + [intended]]
      total = model.scores([[model.id(w) for w in line[:i] + [o]
          + line[i + 1:i + 1 + n]] for o in options])[:, i:].sum(1)
      best = 1 + int(np.argmax(total[1:]))
      print(f"  {total[best] - total[0]:5.1f} {options[best]:5} {case}")


if __name__ == "__main__":
  main(*sys.argv[1:])
