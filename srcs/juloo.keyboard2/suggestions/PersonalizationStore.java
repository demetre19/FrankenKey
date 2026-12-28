package juloo.keyboard2.suggestions;

import android.content.SharedPreferences;
import juloo.keyboard2.TouchTrace;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Bounded on-device model for words, next-word pairs, and typo corrections. */
public final class PersonalizationStore
{
  public static final class ScoredWord
  {
    public final String word;
    public final int count;

    private ScoredWord(String word_, int count_)
    {
      word = word_;
      count = count_;
    }
  }

  public static final class ScoredCorrection
  {
    public final String target;
    public final int exactCount;
    public final int relatedCount;

    private ScoredCorrection(String target_, int exactCount_, int relatedCount_)
    {
      target = target_;
      exactCount = exactCount_;
      relatedCount = relatedCount_;
    }
  }

  public static final class ScoredContextualCorrection
  {
    public final String target;
    public final int count;

    private ScoredContextualCorrection(String target_, int count_)
    {
      target = target_;
      count = count_;
    }
  }

  public static final class Stats
  {
    public final int learnedWords;
    public final int nextWordPairs;
    public final int correctionPatterns;
    public final int calibratedTouches;

    private Stats(int learnedWords_, int nextWordPairs_,
        int correctionPatterns_, int calibratedTouches_)
    {
      learnedWords = learnedWords_;
      nextWordPairs = nextWordPairs_;
      correctionPatterns = correctionPatterns_;
      calibratedTouches = calibratedTouches_;
    }
  }

  /** Explicit user-owned replacement for one exact typed source. */
  public static final class ReplacementRule
  {
    public final String source;
    /** Null means use the highest-ranked safe recognized candidate. */
    public final String target;

    private ReplacementRule(String source_, String target_)
    {
      source = source_;
      target = target_;
    }

    public boolean uses_best_match()
    {
      return target == null;
    }
  }

  /** One editable row on the Corrections settings surface. */
  public static final class CorrectionEntry
  {
    public final String source;
    /** Null means use the highest-ranked safe recognized candidate. */
    public final String target;
    public final boolean explicit;
    public final int count;

    private CorrectionEntry(String source_, String target_, boolean explicit_,
        int count_)
    {
      source = source_;
      target = target_;
      explicit = explicit_;
      count = count_;
    }
  }

  private static final class TopWords
  {
    private final String[] _values;
    private final int[] _offsets;
    private final int[] _counts;
    private int _size = 0;

    TopWords(int limit)
    {
      _values = new String[limit];
      _offsets = new int[limit];
      _counts = new int[limit];
    }

    void offer(String value, int offset, int count)
    {
      int index = 0;
      while (index < _size && !comes_before(value, offset, count,
            _values[index], _offsets[index], _counts[index]))
        index++;
      if (index >= _values.length)
        return;
      int last = Math.min(_size, _values.length - 1);
      for (int i = last; i > index; i--)
      {
        _values[i] = _values[i - 1];
        _offsets[i] = _offsets[i - 1];
        _counts[i] = _counts[i - 1];
      }
      _values[index] = value;
      _offsets[index] = offset;
      _counts[index] = count;
      if (_size < _values.length)
        _size++;
    }

    List<ScoredWord> scored_words()
    {
      List<ScoredWord> out = new ArrayList<ScoredWord>(_size);
      for (int i = 0; i < _size; i++)
      {
        String word = _offsets[i] == 0 ? _values[i]
          : _values[i].substring(_offsets[i]);
        out.add(new ScoredWord(word, _counts[i]));
      }
      return out;
    }
  }

  private static final class MutableCorrection
  {
    int exactCount;
    int relatedCount;
  }

  private static final class TopCorrections
  {
    private final String[] _targets;
    private final int[] _exactCounts;
    private final int[] _relatedCounts;
    private int _size = 0;

    TopCorrections(int limit)
    {
      _targets = new String[limit];
      _exactCounts = new int[limit];
      _relatedCounts = new int[limit];
    }

    void offer(String target, int exactCount, int relatedCount)
    {
      int index = 0;
      while (index < _size && !correction_comes_before(target, exactCount,
            relatedCount, _targets[index], _exactCounts[index],
            _relatedCounts[index]))
        index++;
      if (index >= _targets.length)
        return;
      int last = Math.min(_size, _targets.length - 1);
      for (int i = last; i > index; i--)
      {
        _targets[i] = _targets[i - 1];
        _exactCounts[i] = _exactCounts[i - 1];
        _relatedCounts[i] = _relatedCounts[i - 1];
      }
      _targets[index] = target;
      _exactCounts[index] = exactCount;
      _relatedCounts[index] = relatedCount;
      if (_size < _targets.length)
        _size++;
    }

    List<ScoredCorrection> scored_corrections()
    {
      List<ScoredCorrection> out = new ArrayList<ScoredCorrection>(_size);
      for (int i = 0; i < _size; i++)
        out.add(new ScoredCorrection(_targets[i], _exactCounts[i],
              _relatedCounts[i]));
      return out;
    }
  }

  private static final class CorrectionPair
  {
    final String source;
    final String target;
    final int[] sourceCodePoints;
    final int[] targetCodePoints;

    CorrectionPair(String source_, String target_)
    {
      source = source_;
      target = target_;
      sourceCodePoints = source.codePoints().toArray();
      targetCodePoints = target.codePoints().toArray();
    }

    @Override
    public boolean equals(Object other)
    {
      if (this == other)
        return true;
      if (!(other instanceof CorrectionPair))
        return false;
      CorrectionPair pair = (CorrectionPair)other;
      return source.equals(pair.source) && target.equals(pair.target);
    }

    @Override
    public int hashCode()
    {
      return source.hashCode() * 31 + target.hashCode();
    }
  }

  private static final class ContextualCorrection
  {
    final String previous;
    final String source;
    final String target;

    ContextualCorrection(String previous_, String source_, String target_)
    {
      previous = previous_;
      source = source_;
      target = target_;
    }

    @Override
    public boolean equals(Object other)
    {
      if (this == other)
        return true;
      if (!(other instanceof ContextualCorrection))
        return false;
      ContextualCorrection correction = (ContextualCorrection)other;
      return previous.equals(correction.previous)
        && source.equals(correction.source)
        && target.equals(correction.target);
    }

    @Override
    public int hashCode()
    {
      return (previous.hashCode() * 31 + source.hashCode()) * 31
        + target.hashCode();
    }
  }


  public PersonalizationStore(SharedPreferences prefs)
  {
    _prefs = prefs;
    _word_counts = prefs == null ? new HashMap<String, Integer>()
      : load_counts(PREF_WORDS);
    _word_surfaces = prefs == null ? new HashMap<String, String>()
      : load_word_surfaces();
    _taught_words = prefs == null ? new HashSet<String>()
      : load_taught_words();
    _bigram_counts = prefs == null ? new HashMap<String, Integer>()
      : load_counts(PREF_BIGRAMS);
    _correction_counts = prefs == null
      ? new HashMap<CorrectionPair, Integer>() : load_corrections();
    _contextual_correction_counts = prefs == null
      ? new HashMap<ContextualCorrection, Integer>()
      : load_contextual_corrections();
    _correction_rejection_counts = prefs == null
      ? new HashMap<CorrectionPair, Integer>()
      : load_corrections(PREF_CORRECTION_REJECTIONS);
    _replacement_rules = prefs == null ? new HashMap<String, String>()
      : load_replacement_rules();
    if (prefs != null)
    {
      _touch_samples = Math.max(0, Math.min(MAX_TOUCH_SAMPLES,
            prefs.getInt(PREF_TOUCH_SAMPLES, 0)));
      _touch_offset_x = clamp_touch_offset(
          prefs.getFloat(PREF_TOUCH_OFFSET_X, 0f));
      _touch_offset_y = clamp_touch_offset(
          prefs.getFloat(PREF_TOUCH_OFFSET_Y, 0f));
    }
    if (prefs != null)
      _decay_checkpoint = prefs.getLong(PREF_DECAY_CHECKPOINT, 0L);
    migrate_vocabulary_policy();
    decay_evidence(System.currentTimeMillis());
  }

  /* Periodic halving of adaptive evidence. Counts are monotonic without it,
     so a burst of mistakes from months ago would outweigh everything typed
     recently; halving makes the override thresholds measure sustained habits
     instead of ancient accidents. Taught words and replacement rules are
     explicit user intent and never decay. Package-visible and time-parameterized
     so tests drive it deterministically. */
  void decay_evidence(long nowMillis)
  {
    if (_decay_checkpoint == 0L)
    {
      /* Pre-decay data carries no timestamps, so its age is unknowable:
         establish the checkpoint without retroactively halting it. */
      _decay_checkpoint = nowMillis;
      if (_prefs != null)
        save();
      return;
    }
    long elapsed = nowMillis - _decay_checkpoint;
    if (elapsed < DECAY_PERIOD_MILLIS)
      return;
    int periods = (int)Math.min(MAX_DECAY_PERIODS_PER_PASS,
        elapsed / DECAY_PERIOD_MILLIS);
    for (int period = 0; period < periods; period++)
    {
      halve_counts(_word_counts, true);
      halve_counts(_bigram_counts, false);
      halve_pair_counts(_correction_counts);
      halve_pair_counts(_correction_rejection_counts);
      halve_contextual_counts();
    }
    _decay_checkpoint = nowMillis;
    _generation++;
    if (_prefs != null)
    {
      save();
      /* The running keyboard holds its own loaded model; without a revision
         bump it would never reload and its next save would resurrect the
         pre-decay counts and checkpoint. */
      notify_external_change(_prefs);
    }
  }

  private void halve_counts(Map<String, Integer> counts,
      boolean exemptTaught)
  {
    java.util.Iterator<Map.Entry<String, Integer>> it =
      counts.entrySet().iterator();
    while (it.hasNext())
    {
      Map.Entry<String, Integer> entry = it.next();
      if (exemptTaught && _taught_words.contains(entry.getKey()))
        continue;
      int halved = entry.getValue().intValue() / 2;
      if (halved <= 0)
        it.remove();
      else
        entry.setValue(Integer.valueOf(halved));
    }
  }

  private void halve_pair_counts(Map<CorrectionPair, Integer> counts)
  {
    java.util.Iterator<Map.Entry<CorrectionPair, Integer>> it =
      counts.entrySet().iterator();
    while (it.hasNext())
    {
      Map.Entry<CorrectionPair, Integer> entry = it.next();
      int halved = entry.getValue().intValue() / 2;
      if (halved <= 0)
        it.remove();
      else
        entry.setValue(Integer.valueOf(halved));
    }
  }

  private void halve_contextual_counts()
  {
    java.util.Iterator<Map.Entry<ContextualCorrection, Integer>> it =
      _contextual_correction_counts.entrySet().iterator();
    while (it.hasNext())
    {
      Map.Entry<ContextualCorrection, Integer> entry = it.next();
      int halved = entry.getValue().intValue() / 2;
      if (halved <= 0)
        it.remove();
      else
        entry.setValue(Integer.valueOf(halved));
    }
  }

  /**
   * Remove passive accepted-word history once, retaining only explicit
   * teaching and targets backed by deliberate correction evidence.
   */
  private void migrate_vocabulary_policy()
  {
    if (_prefs == null || _prefs.getInt(PREF_VOCABULARY_POLICY_VERSION, 0)
        >= VOCABULARY_POLICY_VERSION)
      return;
    Set<String> approved = new HashSet<String>(_taught_words);
    for (CorrectionPair correction : _correction_counts.keySet())
      approved.add(correction.target);
    for (ContextualCorrection correction
        : _contextual_correction_counts.keySet())
      approved.add(correction.target);
    _word_counts.keySet().retainAll(approved);
    for (String word : approved)
      if (!_word_counts.containsKey(word))
        _word_counts.put(word, Integer.valueOf(1));
    _word_surfaces.keySet().retainAll(_taught_words);
    _bigram_counts.clear();
    save();
  }

  public static PersonalizationStore empty()
  {
    return new PersonalizationStore(null);
  }

  public void record_word(String word)
  {
    record_commit(word, null);
  }
  /**
   * Add a word without creating typed-context or correction evidence.
   * Returns whether the learned-word model changed.
   */
  public boolean learn_word(String word)
  {
    String normalizedWord = normalize(word);
    if (!is_learnable(normalizedWord))
      return false;
    boolean changed = _taught_words.add(normalizedWord);
    if (!_word_counts.containsKey(normalizedWord))
    {
      _word_counts.put(normalizedWord, Integer.valueOf(1));
      changed = true;
    }
    String preferredSurface = explicit_short_surface(word, normalizedWord);
    if (preferredSurface != null
        && !preferredSurface.equals(_word_surfaces.get(normalizedWord)))
    {
      _word_surfaces.put(normalizedWord, preferredSurface);
      changed = true;
    }
    if (!changed)
      return false;
    _generation++;
    save();
    return true;
  }

  /** Return deliberate correction targets in deterministic alphabetical order. */
  public List<String> learned_words()
  {
    Set<String> adaptive = new HashSet<String>(_word_counts.keySet());
    adaptive.removeAll(_taught_words);
    return display_words(adaptive);
  }
  /** Return only words explicitly taught by the user. */
  public List<String> taught_words()
  {
    return display_words(_taught_words);
  }
  public boolean is_taught(String word)
  {
    return _taught_words.contains(normalize(word));
  }
  private List<String> display_words(Set<String> source)
  {
    List<String> words = new ArrayList<String>(source.size());
    for (String word : source)
    {
      String surface = _word_surfaces.get(word);
      words.add(surface == null ? word : surface);
    }
    Collections.sort(words, String.CASE_INSENSITIVE_ORDER);
    return words;
  }

  public ReplacementRule replacement_rule(String source)
  {
    source = normalize(source);
    if (!_replacement_rules.containsKey(source))
      return null;
    String target = _replacement_rules.get(source);
    return new ReplacementRule(source, target.length() == 0 ? null : target);
  }

  /**
   * Store an explicit exact-source replacement. A null or blank target means
   * "use the best safe recognized candidate".
   */
  public boolean set_replacement(String source, String target)
  {
    source = normalize(source);
    String normalizedTarget = target == null || target.trim().length() == 0
      ? "" : normalize(target);
    if (!is_learnable(source)
        || (normalizedTarget.length() != 0
          && (!is_learnable(normalizedTarget)
            || source.equals(normalizedTarget))))
      return false;
    if (!_replacement_rules.containsKey(source)
        && _replacement_rules.size() >= MAX_REPLACEMENT_RULES)
      return false;

    String previous = _replacement_rules.put(source, normalizedTarget);
    boolean changed = previous == null || !previous.equals(normalizedTarget);
    changed |= _word_counts.remove(source) != null;
    changed |= _word_surfaces.remove(source) != null;
    changed |= _taught_words.remove(source);
    changed |= remove_bigrams_containing(source);
    changed |= remove_corrections_from_source(source);
    if (!changed)
      return false;
    _generation++;
    save();
    return true;
  }

  public boolean remove_replacement(String source)
  {
    source = normalize(source);
    if (_replacement_rules.remove(source) == null)
      return false;
    _generation++;
    save();
    return true;
  }

  /**
   * Remove one adaptive source-to-target relationship without deleting an
   * unrelated taught target.
   */
  public boolean remove_correction(String source, String target)
  {
    source = normalize(source);
    target = normalize(target);
    if (!is_learnable(source) || !is_learnable(target))
      return false;
    boolean changed = _correction_counts.remove(
        new CorrectionPair(source, target)) != null;
    changed |= _correction_rejection_counts.remove(
        new CorrectionPair(source, target)) != null;
    List<ContextualCorrection> contextual =
      new ArrayList<ContextualCorrection>();
    for (ContextualCorrection correction
        : _contextual_correction_counts.keySet())
      if (correction.source.equals(source)
          && correction.target.equals(target))
        contextual.add(correction);
    for (ContextualCorrection correction : contextual)
    {
      Integer tripleCount = _contextual_correction_counts.get(correction);
      if (_contextual_correction_counts.remove(correction) != null)
      {
        changed = true;
        /* Every increment of the triple was paired with one of the context
           bigram; deleting the correction must not leave that prediction
           behind. */
        if (tripleCount != null)
          decrement_bigram_by(correction.previous, correction.target,
              tripleCount.intValue());
      }
    }
    if (!changed)
      return false;
    remove_orphan_adaptive_word(target);
    _generation++;
    save();
    return true;
  }

  /** Return explicit rules and adaptive source-to-target evidence. */
  public List<CorrectionEntry> correction_entries()
  {
    Map<String, CorrectionEntry> entries =
      new HashMap<String, CorrectionEntry>();
    for (Map.Entry<String, String> rule : _replacement_rules.entrySet())
      entries.put(correction_entry_key(rule.getKey(), rule.getValue()),
          new CorrectionEntry(rule.getKey(),
            rule.getValue().length() == 0 ? null : rule.getValue(), true, 0));
    for (Map.Entry<CorrectionPair, Integer> correction
        : _correction_counts.entrySet())
      if (!_replacement_rules.containsKey(correction.getKey().source))
        merge_correction_entry(entries, correction.getKey().source,
            correction.getKey().target, correction.getValue());
    for (Map.Entry<ContextualCorrection, Integer> correction
        : _contextual_correction_counts.entrySet())
      if (!_replacement_rules.containsKey(correction.getKey().source))
        merge_correction_entry(entries, correction.getKey().source,
            correction.getKey().target, correction.getValue());
    List<CorrectionEntry> out =
      new ArrayList<CorrectionEntry>(entries.values());
    Collections.sort(out, (left, right) -> {
        int sourceOrder = String.CASE_INSENSITIVE_ORDER.compare(
            left.source, right.source);
        if (sourceOrder != 0)
          return sourceOrder;
        String leftTarget = left.target == null ? "" : left.target;
        String rightTarget = right.target == null ? "" : right.target;
        return String.CASE_INSENSITIVE_ORDER.compare(leftTarget, rightTarget);
      });
    return out;
  }

  private static void merge_correction_entry(
      Map<String, CorrectionEntry> entries, String source, String target,
      int count)
  {
    String key = correction_entry_key(source, target);
    CorrectionEntry existing = entries.get(key);
    int total = existing == null ? count
      : saturating_count_add(existing.count, count);
    entries.put(key, new CorrectionEntry(source, target, false, total));
  }

  private static String correction_entry_key(String source, String target)
  {
    return source + "\t" + (target == null ? "" : target);
  }


  /**
   * Record transient context and eligible touch calibration for an ordinary
   * accepted word. Ordinary commits never create vocabulary or correction
   * evidence.
   */
  public void record_commit(String word, String correctedFrom)
  {
    record_commit(word, correctedFrom, null, null);
  }

  void record_commit(String word, String correctedFrom, String typedWord,
      TouchTrace.Snapshot touches)
  {
    String normalizedWord = normalize(word);
    if (!is_learnable(normalizedWord))
      return;
    String previousWord = _last_word;
    _prior_word = previousWord;
    _last_word = normalizedWord;
    // Ordinary commits only advance context and touch calibration; vocabulary
    // grows solely through explicit teaching or verified corrections.
    boolean changed = record_touch_calibration(typedWord, normalizedWord,
        normalize(correctedFrom), touches);
    _generation++;
    if (changed)
      save();
  }

  /**
   * Record vocabulary and typo evidence only for an editor-verified
   * backspace-then-suggestion correction.
   */
  public void record_selected_correction(String source, String target)
  {
    source = normalize(source);
    target = normalize(target);
    if (!is_correction_evidence(source, target))
      return;
    String previousWord = _last_word;
    boolean changed = increment(_word_counts, target);
    changed |= increment_correction(new CorrectionPair(source, target));
    if (previousWord != null
        && is_plausible_contextual_correction(source, target))
    {
      changed |= increment_contextual_correction(new ContextualCorrection(
            previousWord, source, target));
      changed |= increment_bigram(previousWord, target);
    }
    _prior_word = previousWord;
    _last_word = target;
    _generation++;
    if (changed)
      save();
  }

  /**
   * Record only editor-verified typo evidence. Unlike a normal accepted commit,
   * this does not teach an unrecognized target as a standalone word or phrase.
   */
  public void record_correction(String source, String target)
  {
    source = normalize(source);
    target = normalize(target);
    boolean changed = false;
    if (is_correction_evidence(source, target))
      changed |= increment_correction(new CorrectionPair(source, target));
    if (_last_word != null
        && is_plausible_contextual_correction(source, target))
    {
      changed |= increment_contextual_correction(new ContextualCorrection(
            _last_word, source, target));
      changed |= increment_bigram(_last_word, target);
    }
    if (!changed)
      return;
    _generation++;
    save();
  }

  /**
   * Record that the user reverted a correction the keyboard applied itself:
   * evidence AGAINST the pair, not for any reverse pair. A rejection weighs
   * twice a passive acceptance when counts are netted, because undoing a
   * correction is a deliberate act while accepting one is often inattention.
   */
  public void record_correction_rejection(String source, String target)
  {
    source = normalize(source);
    target = normalize(target);
    if (!is_plausible_correction(source, target))
      return;
    CorrectionPair pair = new CorrectionPair(source, target);
    Integer prev = _correction_rejection_counts.get(pair);
    if (prev != null && prev.intValue() >= MAX_CORRECTION_COUNT)
      return;
    _correction_rejection_counts.put(pair,
        Integer.valueOf(prev == null ? 1 : prev.intValue() + 1));
    if (_last_word != null)
      decrement_bigram(_last_word, target);
    _generation++;
    save();
  }

  /* Verified corrections are deliberate evidence, so the context they were
     verified in may attach as a bigram even though ordinary consecutive-word
     use never does. Bounded like the correction evidence it derives from. */
  private boolean increment_bigram(String previousWord, String word)
  {
    if (!is_learnable(word) || !is_learnable(previousWord))
      return false;
    String key = previousWord + " " + word;
    Integer existing = _bigram_counts.get(key);
    if (existing == null && _bigram_counts.size() >= MAX_BIGRAMS)
      return false;
    return increment(_bigram_counts, key);
  }

  private void decrement_bigram(String previousWord, String word)
  {
    decrement_bigram_by(previousWord, word, 1);
  }

  private void decrement_bigram_by(String previousWord, String word, int count)
  {
    String key = previousWord + " " + word;
    Integer existing = _bigram_counts.get(key);
    if (existing == null)
      return;
    if (existing.intValue() <= count)
      _bigram_counts.remove(key);
    else
      _bigram_counts.put(key, Integer.valueOf(existing.intValue() - count));
  }

  /* Pair-level netting subtracts reverse-direction evidence so contested
     pairs neutralize instead of oscillating. Rejection subtraction happens
     per target against the TYPED source in suggest_corrections_with_counts:
     a rejection means "don't correct what I typed into that", whether the
     applied correction drew on exact or inherited nearby-spelling evidence. */
  private int net_correction_count(CorrectionPair pair, int count)
  {
    int net = count;
    Integer reverse = _correction_counts.get(
        new CorrectionPair(pair.target, pair.source));
    if (reverse != null)
      net -= reverse.intValue();
    return net;
  }

  private int rejection_count(String source, String target)
  {
    Integer rejections = _correction_rejection_counts.get(
        new CorrectionPair(source, target));
    return rejections == null ? 0 : rejections.intValue();
  }

  public int correction_rejection_count(String source, String target)
  {
    Integer count = _correction_rejection_counts.get(
        new CorrectionPair(normalize(source), normalize(target)));
    return count == null ? 0 : count.intValue();
  }

  /** Whether the user undid this exact correction at least as strongly as they
      ever chose it. Such a pair may be suggested but never applied. */
  boolean is_rejected_correction(String source, String target)
  {
    int rejections = correction_rejection_count(source, target);
    return rejections > 0
      && 2 * rejections >= correction_count(source, target);
  }

  public boolean is_learned(String word)
  {
    word = normalize(word);
    return _word_counts.containsKey(word);
  }

  String preferred_surface(String word)
  {
    return _word_surfaces.get(normalize(word));
  }


  public boolean unlearn_word(String word)
  {
    word = normalize(word);
    boolean changed = _word_counts.remove(word) != null;
    changed |= _word_surfaces.remove(word) != null;
    changed |= _taught_words.remove(word);
    changed |= remove_bigrams_containing(word);
    changed |= remove_corrections_involving(word);
    changed |= remove_contextual_corrections_involving(word);
    changed |= remove_replacements_involving(word);
    if (word.equals(_last_word) || word.equals(_prior_word))
    {
      _prior_word = null;
      _last_word = null;
      changed = true;
    }
    if (!changed)
      return false;
    _generation++;
    save();
    return true;
  }

  int word_count(String normalizedWord)
  {
    Integer count = _word_counts.get(normalize(normalizedWord));
    return count == null ? 0 : count;
  }

  int bigram_count(String previousWord, String normalizedWord)
  {
    previousWord = normalize(previousWord);
    normalizedWord = normalize(normalizedWord);
    if (previousWord.length() == 0 || normalizedWord.length() == 0)
      return 0;
    Integer count = _bigram_counts.get(previousWord + " " + normalizedWord);
    return count == null ? 0 : count;
  }

  int correction_count(String source, String target)
  {
    Integer count = _correction_counts.get(new CorrectionPair(normalize(source),
          normalize(target)));
    return count == null ? 0 : count;
  }

  int contextual_correction_count(String previous, String source,
      String target)
  {
    ContextualCorrection correction = new ContextualCorrection(
        normalize(previous), normalize(source), normalize(target));
    Integer count = _contextual_correction_counts.get(correction);
    return count == null ? 0 : count;
  }

  public List<String> suggest_words(String prefix, int count)
  {
    return words_only(suggest_words_with_counts(prefix, count));
  }

  List<ScoredWord> suggest_words_with_counts(String prefix, int count)
  {
    if (count <= 0)
      return new ArrayList<ScoredWord>();
    prefix = normalize(prefix);
    TopWords matches = new TopWords(Math.min(count, _word_counts.size()));
    /* Whole-key prefix match covers email local parts too: the learned key
       "demetre19@gmail.com" starts with "demet", so no separate local-part
       scan is needed. */
    for (Map.Entry<String, Integer> entry : _word_counts.entrySet())
      if (entry.getKey().startsWith(prefix) && !entry.getKey().equals(prefix))
        matches.offer(entry.getKey(), 0, entry.getValue());
    return matches.scored_words();
  }

  public List<String> suggest_next_words(int count)
  {
    return words_only(suggest_next_words_with_counts(count));
  }

  List<ScoredWord> suggest_next_words_with_counts(int count)
  {
    if (_last_word == null || count <= 0)
      return new ArrayList<ScoredWord>();
    String prefix = _last_word + " ";
    TopWords matches = new TopWords(Math.min(count, _bigram_counts.size()));
    for (Map.Entry<String, Integer> entry : _bigram_counts.entrySet())
      if (entry.getKey().startsWith(prefix))
        matches.offer(entry.getKey(), prefix.length(), entry.getValue());
    return matches.scored_words();
  }

  List<ScoredCorrection> suggest_corrections_with_counts(String source,
      Decoder.Geometry geometry, int count)
  {
    if (count <= 0 || _correction_counts.isEmpty())
      return new ArrayList<ScoredCorrection>();
    source = normalize(source);
    if (!is_learnable(source))
      return new ArrayList<ScoredCorrection>();
    int[] sourceCodePoints = source.codePoints().toArray();

    Map<String, MutableCorrection> totals =
      new HashMap<String, MutableCorrection>();
    for (Map.Entry<CorrectionPair, Integer> entry
        : _correction_counts.entrySet())
    {
      CorrectionPair pair = entry.getKey();
      boolean exact = pair.source.equals(source);
      if (!exact && !is_related_source(sourceCodePoints, pair, geometry))
        continue;
      int net = net_correction_count(pair, entry.getValue());
      if (!exact)
        /* Rejections keyed by the borrowed pair's own source neutralize its
           inherited strength too: rejecting teh-to-the means that evidence
           must not keep correcting nearby spellings at full strength.
           Exact pairs leave rejection absorption to the target level so the
           typed source is not charged twice. */
        net -= 2 * rejection_count(pair.source, pair.target);
      if (net <= 0)
        continue;
      MutableCorrection total = totals.get(pair.target);
      if (total == null)
      {
        total = new MutableCorrection();
        totals.put(pair.target, total);
      }
      if (exact)
        total.exactCount = saturating_count_add(total.exactCount, net);
      else
        total.relatedCount = saturating_count_add(total.relatedCount, net);
    }

    TopCorrections top = new TopCorrections(Math.min(count, totals.size()));
    for (Map.Entry<String, MutableCorrection> entry : totals.entrySet())
    {
      MutableCorrection total = entry.getValue();
      int rejections = rejection_count(source, entry.getKey());
      if (rejections == 0)
      {
        top.offer(entry.getKey(), total.exactCount, total.relatedCount);
        continue;
      }
      /* Rejections weigh twice acceptances: undoing a correction is
         deliberate, while accepting one is often inattention. Exact evidence
         absorbs the rejection first, overflow spills into related. */
      int weight = 2 * rejections;
      int exact = Math.max(0, total.exactCount - weight);
      int spill = Math.max(0, weight - total.exactCount);
      int related = Math.max(0, total.relatedCount - spill);
      if (exact > 0 || related > 0)
        top.offer(entry.getKey(), exact, related);
    }
    return top.scored_corrections();
  }

  List<ScoredContextualCorrection>
      suggest_contextual_corrections_with_counts(String source, int count)
  {
    if (_last_word == null || count <= 0
        || _contextual_correction_counts.isEmpty())
      return new ArrayList<ScoredContextualCorrection>();
    source = normalize(source);
    if (!is_learnable(source))
      return new ArrayList<ScoredContextualCorrection>();
    TopWords matches = new TopWords(Math.min(count,
          _contextual_correction_counts.size()));
    for (Map.Entry<ContextualCorrection, Integer> entry
        : _contextual_correction_counts.entrySet())
    {
      ContextualCorrection correction = entry.getKey();
      if (!correction.previous.equals(_last_word)
          || !correction.source.equals(source))
        continue;
      /* One observation is noise: a contextual rewrite needs a net count of
         at least two after rejections and reverse evidence. */
      int net = net_correction_count(
          new CorrectionPair(correction.source, correction.target),
          entry.getValue())
        - 2 * rejection_count(correction.source, correction.target);
      if (net >= 2)
        matches.offer(correction.target, 0, net);
    }
    List<ScoredWord> scored = matches.scored_words();
    List<ScoredContextualCorrection> out =
      new ArrayList<ScoredContextualCorrection>(scored.size());
    for (ScoredWord word : scored)
      out.add(new ScoredContextualCorrection(word.word, word.count));
    return out;
  }

  long generation()
  {
    return _generation;
  }

  String previous_word()
  {
    return _last_word;
  }

  String previous_previous_word()
  {
    return _prior_word;
  }

  public void reset_context()
  {
    if (_last_word == null && _prior_word == null)
      return;
    _prior_word = null;
    _last_word = null;
    _generation++;
  }

  float touch_offset_x()
  {
    return _touch_samples >= MIN_TOUCH_SAMPLES ? _touch_offset_x : 0f;
  }

  float touch_offset_y()
  {
    return _touch_samples >= MIN_TOUCH_SAMPLES ? _touch_offset_y : 0f;
  }

  public static Stats stats(SharedPreferences prefs)
  {
    PersonalizationStore store = new PersonalizationStore(prefs);
    return new Stats(store._word_counts.size(), store._bigram_counts.size(),
        store._correction_counts.size()
          + store._contextual_correction_counts.size()
          + store._replacement_rules.size(),
        store._touch_samples);
  }
  public static long external_revision(SharedPreferences prefs)
  {
    return prefs == null ? 0L : prefs.getLong(PREF_EXTERNAL_REVISION, 0L);
  }

  /**
   * Signal that a settings surface changed personalization outside the
   * decoder worker so an active IME can reload the credential-protected model.
   */
  public static void notify_external_change(SharedPreferences prefs)
  {
    if (prefs == null)
      return;
    long current = external_revision(prefs);
    prefs.edit().putLong(PREF_EXTERNAL_REVISION,
        current == Long.MAX_VALUE ? 0L : current + 1L).apply();
  }


  private boolean record_touch_calibration(String typedWord,
      String normalizedWord, String normalizedCorrection,
      TouchTrace.Snapshot touches)
  {
    if (typedWord == null
        || normalizedCorrection.length() != 0
        || !normalize(typedWord).equals(normalizedWord))
      return false;
    if (touches != null)
    {
      for (int i = 0; i < touches.size(); ++i)
      {
        TouchTrace.Entry touch = touches.get(i);
        if (touch == null || touch.keyWidth <= 0f || touch.keyHeight <= 0f)
          continue;
        float x = (touch.touchX - touch.keyCenterX) / touch.keyWidth;
        float y = (touch.touchY - touch.keyCenterY) / touch.keyHeight;
        if (!finite(x) || !finite(y) || Math.abs(x) > 0.6f
            || Math.abs(y) > 0.6f)
          continue;
        int denominator = Math.min(_touch_samples + 1, 256);
        _touch_offset_x += (clamp_touch_offset(x) - _touch_offset_x)
          / denominator;
        _touch_offset_y += (clamp_touch_offset(y) - _touch_offset_y)
          / denominator;
        if (_touch_samples < MAX_TOUCH_SAMPLES)
          ++_touch_samples;
      }
    }
    return true;
  }
  private static float clamp_touch_offset(float value)
  {
    if (!finite(value))
      return 0f;
    return Math.max(-MAX_TOUCH_OFFSET, Math.min(MAX_TOUCH_OFFSET, value));
  }

  private static boolean finite(float value)
  {
    return !Float.isNaN(value) && !Float.isInfinite(value);
  }

  public void clear()
  {
    boolean changed = !_word_counts.isEmpty() || !_word_surfaces.isEmpty()
      || !_taught_words.isEmpty() || !_bigram_counts.isEmpty()
      || !_correction_counts.isEmpty()
      || !_correction_rejection_counts.isEmpty()
      || !_contextual_correction_counts.isEmpty()
      || !_replacement_rules.isEmpty() || _last_word != null
      || _touch_samples != 0 || has_data(_prefs);
    _word_counts.clear();
    _word_surfaces.clear();
    _taught_words.clear();
    _bigram_counts.clear();
    _correction_counts.clear();
    _correction_rejection_counts.clear();
    _contextual_correction_counts.clear();
    _replacement_rules.clear();
    _prior_word = null;
    _last_word = null;
    _touch_samples = 0;
    _touch_offset_x = 0f;
    _touch_offset_y = 0f;
    _decay_checkpoint = 0L;
    clear(_prefs);
    if (changed)
      _generation++;
  }

  public static void clear(SharedPreferences prefs)
  {
    if (prefs == null)
      return;
    prefs.edit()
      .remove(PREF_WORDS)
      .remove(PREF_WORD_SURFACES)
      .remove(PREF_TAUGHT_WORDS)
      .remove(PREF_BIGRAMS)
      .remove(PREF_CORRECTIONS)
      .remove(PREF_CORRECTION_REJECTIONS)
      .remove(PREF_CONTEXTUAL_CORRECTIONS)
      .remove(PREF_REPLACEMENTS)
      .remove(PREF_TOUCH_SAMPLES)
      .remove(PREF_TOUCH_OFFSET_X)
      .remove(PREF_TOUCH_OFFSET_Y)
      .remove(PREF_DECAY_CHECKPOINT)
      .apply();
  }

  public static boolean has_data(SharedPreferences prefs)
  {
    return prefs != null
      && (prefs.contains(PREF_WORDS) || prefs.contains(PREF_WORD_SURFACES)
        || prefs.contains(PREF_BIGRAMS) || prefs.contains(PREF_CORRECTIONS)
        || prefs.contains(PREF_CORRECTION_REJECTIONS)
        || prefs.contains(PREF_CONTEXTUAL_CORRECTIONS)
        || prefs.contains(PREF_REPLACEMENTS)
        || prefs.getInt(PREF_TOUCH_SAMPLES, 0) > 0);
  }

  public static boolean is_learnable(String word)
  {
    if (word == null)
      return false;
    if (is_email_token(word))
      return word.codePointCount(0, word.length()) <= 64;
    int count = word.codePointCount(0, word.length());
    if (count < 2 || count > 32)
      return false;
    boolean apostrophe = false;
    for (int offset = 0; offset < word.length();)
    {
      int codePoint = word.codePointAt(offset);
      int next = offset + Character.charCount(codePoint);
      if (Character.isLetter(codePoint))
      {
        offset = next;
        continue;
      }
      if ((codePoint != '\'' && codePoint != '’') || apostrophe
          || offset == 0 || next == word.length()
          || !Character.isLetter(word.codePointBefore(offset))
          || !Character.isLetter(word.codePointAt(next)))
        return false;
      apostrophe = true;
      offset = next;
    }
    return true;
  }

  /** Email addresses and bare domains are learnable so that typing their
      prefix offers them in the candidate strip, like Gboard's email LM. */
  public static boolean is_email_token(String word)
  {
    if (word == null)
      return false;
    int at = word.indexOf('@');
    if (at >= 0)
      return at > 0 && at == word.lastIndexOf('@')
          && at < word.length() - 1
          && is_email_local(word.substring(0, at))
          && is_domainish(word.substring(at + 1));
    return is_domainish(word);
  }

  static boolean is_email_local(String value)
  {
    if (value.length() == 0 || value.length() > 64)
      return false;
    for (int i = 0; i < value.length(); i++)
    {
      char c = value.charAt(i);
      if (!Character.isLetterOrDigit(c) && c != '.' && c != '_' && c != '%'
          && c != '+' && c != '-')
        return false;
    }
    return true;
  }

  static boolean is_domainish(String value)
  {
    if (value.length() < 4 || value.length() > 253
        || value.indexOf('.') < 0)
      return false;
    for (int i = 0; i < value.length(); i++)
    {
      char c = value.charAt(i);
      if (!Character.isLetterOrDigit(c) && c != '.' && c != '-')
        return false;
    }
    return true;
  }

  public static boolean is_plausible_correction(String source, String target)
  {
    return is_plausible_correction(source, target,
        MAX_EXACT_CORRECTION_EDITS);
  }

  /** Whether choosing [target] over [source] says [source] was a typo.
      Finishing a word from its prefix (the -> them) says nothing of the kind,
      and counting it would let completions rewrite the shorter valid word. */
  public static boolean is_correction_evidence(String source, String target)
  {
    return is_plausible_correction(source, target)
      && !normalize(target).startsWith(normalize(source));
  }

  static boolean is_plausible_contextual_correction(String source,
      String target)
  {
    return is_plausible_correction(source, target,
        MAX_CONTEXTUAL_CORRECTION_EDITS);
  }

  private static boolean is_plausible_correction(String source, String target,
      int editLimit)
  {
    source = normalize(source);
    target = normalize(target);
    if (!is_learnable(source) || !is_learnable(target)
        || source.equals(target))
      return false;
    int[] sourceCodePoints = source.codePoints().toArray();
    int[] targetCodePoints = target.codePoints().toArray();
    if (Math.abs(sourceCodePoints.length - targetCodePoints.length) > editLimit)
      return false;
    return within_exact_correction_distance(sourceCodePoints,
        targetCodePoints, editLimit);
  }

  /**
   * Bounded optimal-string-alignment distance for exact editor-verified pairs.
   * Geometry remains exclusive to weaker related-source generalization.
   */
  private static boolean within_exact_correction_distance(int[] source,
      int[] target, int limit)
  {
    final int overLimit = limit + 1;
    int[] previousPrevious = new int[target.length + 1];
    int[] previous = new int[target.length + 1];
    int[] current = new int[target.length + 1];
    for (int j = 0; j <= target.length; j++)
    {
      previousPrevious[j] = overLimit;
      previous[j] = j <= limit ? j : overLimit;
      current[j] = overLimit;
    }

    for (int i = 1; i <= source.length; i++)
    {
      int from = Math.max(1, i - limit);
      int to = Math.min(target.length, i + limit);
      current[0] = i <= limit ? i : overLimit;
      if (from > 1)
        current[from - 1] = overLimit;
      if (to < target.length)
        current[to + 1] = overLimit;

      for (int j = from; j <= to; j++)
      {
        int substitution = previous[j - 1]
          + (source[i - 1] == target[j - 1] ? 0 : 1);
        int value = Math.min(substitution,
            Math.min(previous[j] + 1, current[j - 1] + 1));
        if (i > 1 && j > 1
            && source[i - 1] == target[j - 2]
            && source[i - 2] == target[j - 1])
          value = Math.min(value, previousPrevious[j - 2] + 1);
        current[j] = Math.min(value, overLimit);
      }

      int[] swap = previousPrevious;
      previousPrevious = previous;
      previous = current;
      current = swap;
    }
    return previous[target.length] <= limit;
  }

  private Map<String, Integer> load_counts(String pref)
  {
    Map<String, Integer> out = new HashMap<String, Integer>();
    Set<String> entries = _prefs.getStringSet(pref, null);
    if (entries == null)
      return out;
    for (String entry : entries)
    {
      int sep = entry.lastIndexOf('\t');
      if (sep <= 0)
        continue;
      try
      {
        String key = normalize(entry.substring(0, sep));
        int wordSep = key.indexOf(' ');
        boolean valid = PREF_WORDS.equals(pref) ? is_learnable(key)
          : PREF_BIGRAMS.equals(pref) && wordSep > 0
            && wordSep == key.lastIndexOf(' ')
            && is_learnable(key.substring(0, wordSep))
            && is_learnable(key.substring(wordSep + 1));
        int count = Integer.parseInt(entry.substring(sep + 1));
        Integer previous = out.get(key);
        if (valid && count > 0 && count <= MAX_COUNT
            && (previous == null || count > previous))
          out.put(key, Integer.valueOf(count));
      }
      catch (NumberFormatException e) {}
    }
    return out;
  }

  private Map<String, String> load_word_surfaces()
  {
    Map<String, String> out = new HashMap<String, String>();
    Set<String> entries = _prefs.getStringSet(PREF_WORD_SURFACES, null);
    if (entries == null)
      return out;
    for (String entry : entries)
    {
      if (entry == null)
        continue;
      int sep = entry.indexOf('\t');
      if (sep <= 0 || sep != entry.lastIndexOf('\t')
          || sep == entry.length() - 1)
        continue;
      String canonical = normalize(entry.substring(0, sep));
      String surface = explicit_short_surface(
          entry.substring(sep + 1), canonical);
      if (surface != null && _word_counts.containsKey(canonical))
        out.put(canonical, surface);
    }
    return out;
  }

  private Set<String> load_taught_words()
  {
    Set<String> out = new HashSet<String>();
    Set<String> entries = _prefs.getStringSet(PREF_TAUGHT_WORDS, null);
    if (entries != null)
      for (String entry : entries)
      {
        String word = normalize(entry);
        if (is_learnable(word) && _word_counts.containsKey(word))
          out.add(word);
      }
    // Exact short-word surfaces were only stored for explicit teaching before
    // the dedicated taught-word set existed, so preserve that known history.
    out.addAll(_word_surfaces.keySet());
    return out;
  }

  private Map<CorrectionPair, Integer> load_corrections()
  {
    return load_corrections(PREF_CORRECTIONS);
  }

  private Map<CorrectionPair, Integer> load_corrections(String preference)
  {
    Map<CorrectionPair, Integer> out =
      new HashMap<CorrectionPair, Integer>();
    Set<String> entries = _prefs.getStringSet(preference, null);
    if (entries == null)
      return out;
    for (String entry : entries)
    {
      if (entry == null)
        continue;
      int first = entry.indexOf('\t');
      int second = first < 0 ? -1 : entry.indexOf('\t', first + 1);
      if (first <= 0 || second <= first + 1
          || entry.indexOf('\t', second + 1) >= 0)
        continue;
      String source = normalize(entry.substring(0, first));
      String target = normalize(entry.substring(first + 1, second));
      if (!is_plausible_correction(source, target)
          // Earlier builds stored completion taps as typo corrections.
          || (PREF_CORRECTIONS.equals(preference)
            && !is_correction_evidence(source, target)))
        continue;
      try
      {
        int count = Integer.parseInt(entry.substring(second + 1));
        if (count <= 0 || count > MAX_CORRECTION_COUNT)
          continue;
        CorrectionPair pair = new CorrectionPair(source, target);
        if (out.containsKey(pair))
        {
          if (count > out.get(pair))
            out.put(pair, Integer.valueOf(count));
        }
        else if (out.size() < MAX_CORRECTION_PAIRS)
          out.put(pair, Integer.valueOf(count));
        else
        {
          CorrectionPair weakest = weakest_correction(out);
          int weakestCount = out.get(weakest);
          if (count > weakestCount || (count == weakestCount
                && compare_pairs(pair, weakest) < 0))
          {
            out.remove(weakest);
            out.put(pair, Integer.valueOf(count));
          }
        }
      }
      catch (NumberFormatException e) {}
    }
    return out;
  }

  private Map<ContextualCorrection, Integer> load_contextual_corrections()
  {
    Map<ContextualCorrection, Integer> out =
      new HashMap<ContextualCorrection, Integer>();
    Set<String> entries = _prefs.getStringSet(
        PREF_CONTEXTUAL_CORRECTIONS, null);
    if (entries == null)
      return out;
    for (String entry : entries)
    {
      if (entry == null)
        continue;
      int first = entry.indexOf('\t');
      int second = first < 0 ? -1 : entry.indexOf('\t', first + 1);
      int third = second < 0 ? -1 : entry.indexOf('\t', second + 1);
      if (first <= 0 || second <= first + 1 || third <= second + 1
          || entry.indexOf('\t', third + 1) >= 0)
        continue;
      String previous = normalize(entry.substring(0, first));
      String source = normalize(entry.substring(first + 1, second));
      String target = normalize(entry.substring(second + 1, third));
      if (!is_learnable(previous)
          || !is_plausible_contextual_correction(source, target))
        continue;
      try
      {
        int count = Integer.parseInt(entry.substring(third + 1));
        if (count <= 0 || count > MAX_CORRECTION_COUNT)
          continue;
        ContextualCorrection correction =
          new ContextualCorrection(previous, source, target);
        Integer existing = out.get(correction);
        if (existing != null)
        {
          if (count > existing)
            out.put(correction, Integer.valueOf(count));
        }
        else if (out.size() < MAX_CONTEXTUAL_CORRECTIONS)
          out.put(correction, Integer.valueOf(count));
        else
        {
          ContextualCorrection weakest =
            weakest_contextual_correction(out);
          int weakestCount = out.get(weakest);
          if (count > weakestCount || (count == weakestCount
                && compare_contextual_corrections(correction, weakest) < 0))
          {
            out.remove(weakest);
            out.put(correction, Integer.valueOf(count));
          }
        }
      }
      catch (NumberFormatException e) {}
    }
    return out;
  }

  private Map<String, String> load_replacement_rules()
  {
    Map<String, String> out = new HashMap<String, String>();
    Set<String> entries = _prefs.getStringSet(PREF_REPLACEMENTS, null);
    if (entries == null)
      return out;
    for (String entry : entries)
    {
      if (entry == null)
        continue;
      int separator = entry.indexOf('\t');
      if (separator <= 0 || separator != entry.lastIndexOf('\t'))
        continue;
      String source = normalize(entry.substring(0, separator));
      String target = normalize(entry.substring(separator + 1));
      if (!is_learnable(source)
          || (target.length() != 0
            && (!is_learnable(target) || source.equals(target))))
        continue;
      if (out.size() >= MAX_REPLACEMENT_RULES && !out.containsKey(source))
        continue;
      out.put(source, target);
    }
    return out;
  }

  private void save()
  {
    if (_prefs == null)
      return;
    SharedPreferences.Editor editor = _prefs.edit();
    editor.putInt(PREF_VOCABULARY_POLICY_VERSION,
        VOCABULARY_POLICY_VERSION);
    if (_decay_checkpoint != 0L)
      editor.putLong(PREF_DECAY_CHECKPOINT, _decay_checkpoint);
    save_counts(editor, PREF_WORDS, _word_counts);
    if (_word_surfaces.isEmpty())
      editor.remove(PREF_WORD_SURFACES);
    else
      editor.putStringSet(PREF_WORD_SURFACES,
          encode_word_surfaces(_word_surfaces));
    if (_taught_words.isEmpty())
      editor.remove(PREF_TAUGHT_WORDS);
    else
      editor.putStringSet(PREF_TAUGHT_WORDS,
          new HashSet<String>(_taught_words));
    save_counts(editor, PREF_BIGRAMS, _bigram_counts);
    if (_correction_counts.isEmpty())
      editor.remove(PREF_CORRECTIONS);
    else
      editor.putStringSet(PREF_CORRECTIONS,
          encode_corrections(_correction_counts));
    if (_correction_rejection_counts.isEmpty())
      editor.remove(PREF_CORRECTION_REJECTIONS);
    else
      editor.putStringSet(PREF_CORRECTION_REJECTIONS,
          encode_corrections(_correction_rejection_counts));
    if (_contextual_correction_counts.isEmpty())
      editor.remove(PREF_CONTEXTUAL_CORRECTIONS);
    else
      editor.putStringSet(PREF_CONTEXTUAL_CORRECTIONS,
          encode_contextual_corrections(_contextual_correction_counts));
    if (_replacement_rules.isEmpty())
      editor.remove(PREF_REPLACEMENTS);
    else
      editor.putStringSet(PREF_REPLACEMENTS,
          encode_replacement_rules(_replacement_rules));
    if (_touch_samples == 0)
    {
      editor.remove(PREF_TOUCH_SAMPLES);
      editor.remove(PREF_TOUCH_OFFSET_X);
      editor.remove(PREF_TOUCH_OFFSET_Y);
    }
    else
    {
      editor.putInt(PREF_TOUCH_SAMPLES, _touch_samples);
      editor.putFloat(PREF_TOUCH_OFFSET_X, _touch_offset_x);
      editor.putFloat(PREF_TOUCH_OFFSET_Y, _touch_offset_y);
    }
    editor.apply();
  }

  private static void save_counts(SharedPreferences.Editor editor,
      String preference, Map<String, Integer> counts)
  {
    if (counts.isEmpty())
      editor.remove(preference);
    else
      editor.putStringSet(preference, encode_counts(counts));
  }

  private static Set<String> encode_counts(Map<String, Integer> counts)
  {
    Set<String> out = new HashSet<String>();
    for (Map.Entry<String, Integer> entry : counts.entrySet())
      out.add(entry.getKey() + "\t" + entry.getValue());
    return out;
  }

  private static Set<String> encode_word_surfaces(
      Map<String, String> surfaces)
  {
    Set<String> out = new HashSet<String>();
    for (Map.Entry<String, String> entry : surfaces.entrySet())
      out.add(entry.getKey() + "\t" + entry.getValue());
    return out;
  }

  private static Set<String> encode_corrections(
      Map<CorrectionPair, Integer> counts)
  {
    Set<String> out = new HashSet<String>();
    for (Map.Entry<CorrectionPair, Integer> entry : counts.entrySet())
      out.add(entry.getKey().source + "\t" + entry.getKey().target + "\t"
          + entry.getValue());
    return out;
  }

  private static Set<String> encode_contextual_corrections(
      Map<ContextualCorrection, Integer> counts)
  {
    Set<String> out = new HashSet<String>();
    for (Map.Entry<ContextualCorrection, Integer> entry : counts.entrySet())
    {
      ContextualCorrection correction = entry.getKey();
      out.add(correction.previous + "\t" + correction.source + "\t"
          + correction.target + "\t" + entry.getValue());
    }
    return out;
  }

  private static Set<String> encode_replacement_rules(
      Map<String, String> replacements)
  {
    Set<String> out = new HashSet<String>();
    for (Map.Entry<String, String> entry : replacements.entrySet())
      out.add(entry.getKey() + "\t" + entry.getValue());
    return out;
  }

  private static boolean increment(Map<String, Integer> counts, String key)
  {
    Integer prev = counts.get(key);
    if (prev != null && prev >= MAX_COUNT)
      return false;
    counts.put(key, prev == null ? 1 : prev + 1);
    return true;
  }

  private boolean increment_correction(CorrectionPair pair)
  {
    Integer previous = _correction_counts.get(pair);
    if (previous != null)
    {
      if (previous >= MAX_CORRECTION_COUNT)
        return false;
      _correction_counts.put(pair, previous + 1);
      return true;
    }
    if (_correction_counts.size() >= MAX_CORRECTION_PAIRS)
      _correction_counts.remove(weakest_correction());
    _correction_counts.put(pair, 1);
    return true;
  }

  private boolean increment_contextual_correction(
      ContextualCorrection correction)
  {
    Integer previous = _contextual_correction_counts.get(correction);
    if (previous != null)
    {
      if (previous >= MAX_CORRECTION_COUNT)
        return false;
      _contextual_correction_counts.put(correction, previous + 1);
      return true;
    }
    if (_contextual_correction_counts.size() >= MAX_CONTEXTUAL_CORRECTIONS)
      _contextual_correction_counts.remove(
          weakest_contextual_correction(_contextual_correction_counts));
    _contextual_correction_counts.put(correction, 1);
    return true;
  }

  private CorrectionPair weakest_correction()
  {
    return weakest_correction(_correction_counts);
  }

  private static CorrectionPair weakest_correction(
      Map<CorrectionPair, Integer> counts)
  {
    CorrectionPair weakest = null;
    int weakestCount = Integer.MAX_VALUE;
    for (Map.Entry<CorrectionPair, Integer> entry : counts.entrySet())
    {
      int count = entry.getValue();
      if (count < weakestCount || (count == weakestCount
            && (weakest == null
              || compare_pairs(entry.getKey(), weakest) > 0)))
      {
        weakest = entry.getKey();
        weakestCount = count;
      }
    }
    return weakest;
  }

  private static ContextualCorrection weakest_contextual_correction(
      Map<ContextualCorrection, Integer> counts)
  {
    ContextualCorrection weakest = null;
    int weakestCount = Integer.MAX_VALUE;
    for (Map.Entry<ContextualCorrection, Integer> entry : counts.entrySet())
    {
      int count = entry.getValue();
      if (count < weakestCount || (count == weakestCount
            && (weakest == null || compare_contextual_corrections(
                entry.getKey(), weakest) > 0)))
      {
        weakest = entry.getKey();
        weakestCount = count;
      }
    }
    return weakest;
  }

  private boolean remove_bigrams_containing(String word)
  {
    boolean changed = false;
    List<String> toRemove = new ArrayList<String>();
    for (String bigram : _bigram_counts.keySet())
    {
      int sep = bigram.indexOf(' ');
      if (sep <= 0)
        continue;
      if (bigram.substring(0, sep).equals(word)
          || bigram.substring(sep + 1).equals(word))
        toRemove.add(bigram);
    }
    for (String bigram : toRemove)
      changed |= _bigram_counts.remove(bigram) != null;
    return changed;
  }

  private boolean remove_corrections_from_source(String source)
  {
    boolean changed = false;
    Set<String> possibleOrphans = new HashSet<String>();
    List<CorrectionPair> pairs = new ArrayList<CorrectionPair>();
    for (CorrectionPair pair : _correction_counts.keySet())
      if (pair.source.equals(source))
      {
        pairs.add(pair);
        possibleOrphans.add(pair.target);
      }
    for (CorrectionPair pair : pairs)
      changed |= _correction_counts.remove(pair) != null;
    List<ContextualCorrection> contextual =
      new ArrayList<ContextualCorrection>();
    for (ContextualCorrection correction
        : _contextual_correction_counts.keySet())
      if (correction.source.equals(source))
      {
        contextual.add(correction);
        possibleOrphans.add(correction.target);
      }
    for (ContextualCorrection correction : contextual)
      changed |= _contextual_correction_counts.remove(correction) != null;
    for (String target : possibleOrphans)
      remove_orphan_adaptive_word(target);
    return changed;
  }

  private boolean remove_replacements_involving(String word)
  {
    boolean changed = false;
    List<String> sources = new ArrayList<String>();
    for (Map.Entry<String, String> replacement
        : _replacement_rules.entrySet())
      if (replacement.getKey().equals(word)
          || replacement.getValue().equals(word))
        sources.add(replacement.getKey());
    for (String source : sources)
      changed |= _replacement_rules.remove(source) != null;
    return changed;
  }

  private void remove_orphan_adaptive_word(String target)
  {
    if (_taught_words.contains(target) || has_correction_target(target))
      return;
    _word_counts.remove(target);
    _word_surfaces.remove(target);
  }

  private boolean has_correction_target(String target)
  {
    for (CorrectionPair pair : _correction_counts.keySet())
      if (pair.target.equals(target))
        return true;
    for (ContextualCorrection correction
        : _contextual_correction_counts.keySet())
      if (correction.target.equals(target))
        return true;
    return false;
  }

  private boolean remove_corrections_involving(String word)
  {
    boolean changed = false;
    List<CorrectionPair> toRemove = new ArrayList<CorrectionPair>();
    for (CorrectionPair pair : _correction_counts.keySet())
      if (pair.source.equals(word) || pair.target.equals(word))
        toRemove.add(pair);
    for (CorrectionPair pair : toRemove)
      changed |= _correction_counts.remove(pair) != null;
    List<CorrectionPair> rejectionsToRemove =
      new ArrayList<CorrectionPair>();
    for (CorrectionPair pair : _correction_rejection_counts.keySet())
      if (pair.source.equals(word) || pair.target.equals(word))
        rejectionsToRemove.add(pair);
    for (CorrectionPair pair : rejectionsToRemove)
      changed |= _correction_rejection_counts.remove(pair) != null;
    return changed;
  }

  private boolean remove_contextual_corrections_involving(String word)
  {
    boolean changed = false;
    List<ContextualCorrection> toRemove =
      new ArrayList<ContextualCorrection>();
    for (ContextualCorrection correction
        : _contextual_correction_counts.keySet())
      if (correction.previous.equals(word) || correction.source.equals(word)
          || correction.target.equals(word))
        toRemove.add(correction);
    for (ContextualCorrection correction : toRemove)
      changed |= _contextual_correction_counts.remove(correction) != null;
    return changed;
  }

  private static boolean is_related_source(int[] sourceCodePoints,
      CorrectionPair pair, Decoder.Geometry geometry)
  {
    if (geometry == null)
      return false;
    int current = single_substitution_index(sourceCodePoints,
        pair.targetCodePoints);
    if (current < 0)
      return false;
    int learned = single_substitution_index(pair.sourceCodePoints,
        pair.targetCodePoints);
    return current == learned
      && geometry.fixed_substitution_cost_q8(sourceCodePoints[current],
          pair.targetCodePoints[current]) <= RELATED_SUBSTITUTION_COST_Q8
      && geometry.fixed_substitution_cost_q8(
          pair.sourceCodePoints[learned], pair.targetCodePoints[learned])
        <= RELATED_SUBSTITUTION_COST_Q8;
  }

  private static int single_substitution_index(int[] source, int[] target)
  {
    if (source.length != target.length)
      return -1;
    int mismatch = -1;
    for (int i = 0; i < source.length; i++)
    {
      if (source[i] == target[i])
        continue;
      if (mismatch >= 0)
        return -1;
      mismatch = i;
    }
    return mismatch;
  }

  private static int saturating_count_add(int left, int right)
  {
    return (int)Math.min((long)left + right, MAX_COUNT);
  }

  private static String normalize(String word)
  {
    return Decoder.normalize_correction_text(word);
  }

  private static String explicit_short_surface(String word, String canonical)
  {
    if (word == null || canonical == null)
      return null;
    String surface = Normalizer.normalize(word, Normalizer.Form.NFC);
    int count = surface.codePointCount(0, surface.length());
    return count >= 2 && count <= 3 && is_learnable(surface)
      && normalize(surface).equals(canonical) ? surface : null;
  }

  private static boolean comes_before(String value, int offset, int count,
      String otherValue, int otherOffset, int otherCount)
  {
    if (count != otherCount)
      return count > otherCount;
    return compare_suffixes(value, offset, otherValue, otherOffset) < 0;
  }

  private static boolean correction_comes_before(String target, int exactCount,
      int relatedCount, String otherTarget, int otherExactCount,
      int otherRelatedCount)
  {
    boolean exact = exactCount > 0;
    boolean otherExact = otherExactCount > 0;
    if (exact != otherExact)
      return exact;
    int weight = correction_weight(exactCount, relatedCount);
    int otherWeight = correction_weight(otherExactCount, otherRelatedCount);
    if (weight != otherWeight)
      return weight > otherWeight;
    if (exactCount != otherExactCount)
      return exactCount > otherExactCount;
    if (relatedCount != otherRelatedCount)
      return relatedCount > otherRelatedCount;
    return compare_suffixes(target, 0, otherTarget, 0) < 0;
  }

  private static int correction_weight(int exactCount, int relatedCount)
  {
    return Math.min(CORRECTION_WEIGHT_CAP,
        exactCount * 2 + relatedCount);
  }

  private static int compare_pairs(CorrectionPair left, CorrectionPair right)
  {
    int source = compare_suffixes(left.source, 0, right.source, 0);
    return source != 0 ? source
      : compare_suffixes(left.target, 0, right.target, 0);
  }

  private static int compare_contextual_corrections(
      ContextualCorrection left, ContextualCorrection right)
  {
    int previous = compare_suffixes(left.previous, 0, right.previous, 0);
    if (previous != 0)
      return previous;
    int source = compare_suffixes(left.source, 0, right.source, 0);
    return source != 0 ? source
      : compare_suffixes(left.target, 0, right.target, 0);
  }

  private static int compare_suffixes(String value, int offset,
      String otherValue, int otherOffset)
  {
    int length = value.length() - offset;
    int otherLength = otherValue.length() - otherOffset;
    int commonLength = Math.min(length, otherLength);
    for (int i = 0; i < commonLength; i++)
    {
      int difference = value.charAt(offset + i)
        - otherValue.charAt(otherOffset + i);
      if (difference != 0)
        return difference;
    }
    return length - otherLength;
  }

  private static List<String> words_only(List<ScoredWord> words)
  {
    List<String> out = new ArrayList<String>(words.size());
    for (ScoredWord word : words)
      out.add(word.word);
    return out;
  }

  private final SharedPreferences _prefs;
  private final Map<String, Integer> _word_counts;
  private final Map<String, String> _word_surfaces;
  private final Set<String> _taught_words;
  private final Map<String, Integer> _bigram_counts;
  private final Map<CorrectionPair, Integer> _correction_counts;
  private final Map<CorrectionPair, Integer> _correction_rejection_counts;
  private final Map<ContextualCorrection, Integer>
    _contextual_correction_counts;
  private final Map<String, String> _replacement_rules;
  private String _prior_word = null;
  private String _last_word = null;
  private int _touch_samples = 0;
  private float _touch_offset_x = 0f;
  private float _touch_offset_y = 0f;
  private long _generation = 0;
  private long _decay_checkpoint = 0L;

  static final int MAX_EXACT_CORRECTION_EDITS = 2;
  static final int MAX_CONTEXTUAL_CORRECTION_EDITS = 3;
  private static final int MAX_COUNT = 10000;
  private static final int MAX_BIGRAMS = 1024;
  /** Adaptive evidence halves once per period when it is not reinforced;
      taught words and replacement rules are explicit intent and exempt. */
  static final long DECAY_PERIOD_MILLIS = 30L * 24 * 60 * 60 * 1000;
  private static final int MAX_DECAY_PERIODS_PER_PASS = 8;
  private static final int MAX_CORRECTION_COUNT = 15;
  private static final int MAX_CORRECTION_PAIRS = 512;
  private static final int MAX_CONTEXTUAL_CORRECTIONS = 512;
  private static final int MAX_REPLACEMENT_RULES = 512;
  private static final int CORRECTION_WEIGHT_CAP = 8;
  /** Fixed key-pair cost that still means "adjacent key": neighbours cost
      5.9 Q8 (side) and 6.9 Q8 (diagonal); the next ring costs 14.9 Q8+. */
  private static final int RELATED_SUBSTITUTION_COST_Q8 = 7 * 256;
  private static final int MIN_TOUCH_SAMPLES = 20;
  private static final int MAX_TOUCH_SAMPLES = 4096;
  private static final float MAX_TOUCH_OFFSET = 0.2f;
  private static final int VOCABULARY_POLICY_VERSION = 2;
  public static final String PREF_WORDS = "typing_model_words";
  public static final String PREF_WORD_SURFACES =
    "typing_model_word_surfaces_v1";
  public static final String PREF_TAUGHT_WORDS =
    "typing_model_taught_words_v1";
  public static final String PREF_BIGRAMS = "typing_model_bigrams";
  public static final String PREF_CORRECTIONS =
    "typing_model_corrections_v1";
  public static final String PREF_CONTEXTUAL_CORRECTIONS =
    "typing_model_contextual_corrections_v1";
  public static final String PREF_CORRECTION_REJECTIONS =
    "typing_model_correction_rejections_v1";
  public static final String PREF_REPLACEMENTS =
    "typing_model_replacements_v1";
  public static final String PREF_TOUCH_SAMPLES =
    "typing_model_touch_samples_v1";
  public static final String PREF_TOUCH_OFFSET_X =
    "typing_model_touch_offset_x_v1";
  public static final String PREF_TOUCH_OFFSET_Y =
    "typing_model_touch_offset_y_v1";
  public static final String PREF_VOCABULARY_POLICY_VERSION =
    "typing_model_vocabulary_policy_version";
  public static final String PREF_EXTERNAL_REVISION =
    "typing_model_external_revision_v1";
  public static final String PREF_DECAY_CHECKPOINT =
    "typing_model_decay_checkpoint_v1";
}
