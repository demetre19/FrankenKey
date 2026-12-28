package juloo.keyboard2.suggestions;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Finds typing slips that only the words around them can show: real words
 * ("one or the best") and words split by a stray space ("everythi g"). scripts/eval_real_word_typos.py measures these
 * rules; keep both in step.
 */
public final class ContextRepair
{
  /** Scores words inside a sentence. */
  public static interface Model
  {
    boolean knows(String word);

    /** Index of the option that fits best, when its log-probability beats
        [typed] by more than [margin]; -1 otherwise. */
    int better_option(List<String> before, String typed, List<String> options,
        List<String> after, float margin);
  }

  /** A finished word with enough words after it to be judged. */
  public static final class Target
  {
    /** Offset in the editor. */
    public final int start;
    /** As it is in the editor. */
    public final String word;
    /** For a possible split word, its two parts as typed; null otherwise. */
    final String[] parts;
    /** From the start of the sentence, in lowercase. */
    final List<String> before;
    final List<String> after;

    private Target(int start_, String word_, String[] parts_,
        List<String> before_, List<String> after_)
    {
      start = start_;
      word = word_;
      parts = parts_;
      before = before_;
      after = after_;
    }

    public boolean is_split()
    {
      return parts != null;
    }

    /** Offset of the second part of a split word. */
    public int second_start()
    {
      return start + word.indexOf(' ') + 1;
    }

    public String first_part()
    {
      return word.substring(0, word.indexOf(' '));
    }

    public String second_part()
    {
      return word.substring(word.indexOf(' ') + 1);
    }

    /** This split word when the user typed [first] and [second], which
        autocorrect may since have changed. */
    public Target typed_as(String first, String second)
    {
      return new Target(start, word, new String[] { first, second }, before,
          after);
    }

    /** What the user typed, without a stray space. */
    public String literal()
    {
      return parts == null ? word : parts[0] + parts[1];
    }
  }

  /** Tuned to spoil about 0.35 of 1,000 correct words. */
  static final float MARGIN = 7.4f;
  private static final int MAX_BEFORE = 15;
  /** These say little about the word before them; the word after decides. */
  private static final Set<String> FILLERS = new HashSet<String>(
      Arrays.asList("a", "an", "the", "my", "your", "his", "her", "its",
        "our", "their", "this", "that", "these", "those", "some", "any",
        "no"));
  /** Single letters used as words. */
  private static final String LETTER_WORDS = "aiur";
  /** Ends of contractions, typed with a space for the apostrophe. */
  private static final Set<String> CONTRACTION_ENDS = new HashSet<String>(
      Arrays.asList("s", "t", "d", "m", "ll", "re", "ve"));

  private ContextRepair() {}

  /** Words that the last finished word before the cursor helps to judge,
      farthest first. [cursor] is the cursor's offset in the editor. */
  public static List<Target> targets(EditorContext context, int cursor)
  {
    if (!context.readable || !context.holds_running_text())
      return Collections.emptyList();
    String text = context.textBeforeCursor;
    List<int[]> words = new ArrayList<int[]>();
    boolean complete = sentence_words(text, words);
    List<Target> out = new ArrayList<Target>(2);
    int last = words.size() - 1;
    if (last >= 2 && FILLERS.contains(lower(text, words.get(last - 1))))
      add_target(out, text, words, last - 2, complete, cursor);
    if (last >= 1 && !FILLERS.contains(lower(text, words.get(last))))
      add_target(out, text, words, last - 1, complete, cursor);
    return out;
  }

  /** Add {start, end} of each word of the last finished word's sentence.
      Returns whether [text] holds the start of that sentence. */
  private static boolean sentence_words(String text, List<int[]> words)
  {
    int end = text.length();
    while (end > 0 && EditorContext.is_word_char(text.charAt(end - 1)))
      end--;
    boolean first = true;
    boolean complete = false;
    while (!complete)
    {
      int wordEnd = end;
      while (wordEnd > 0 && !EditorContext.is_word_char(
            text.charAt(wordEnd - 1))
          && (first || EditorContext.is_word_gap(text.charAt(wordEnd - 1))))
        wordEnd--;
      int start = wordEnd;
      while (start > 0 && EditorContext.is_word_char(text.charAt(start - 1)))
        start--;
      complete = start == wordEnd;
      // The captured text may begin inside a word.
      if (start == 0 && text.length() >= EditorContext.BEFORE_LIMIT)
      {
        complete = false;
        break;
      }
      if (!complete)
        words.add(0, new int[] { start, wordEnd });
      end = start;
      first = false;
    }
    return complete;
  }

  /** Pairs of words before the cursor that may be one word split by a stray
      space, nearest first. */
  public static List<Target> splits(EditorContext context, int cursor)
  {
    if (!context.readable || !context.holds_running_text())
      return Collections.emptyList();
    String text = context.textBeforeCursor;
    List<int[]> words = new ArrayList<int[]>();
    boolean complete = sentence_words(text, words);
    List<Target> out = new ArrayList<Target>(2);
    for (int i = words.size() - 1; i > 0 && out.size() < 2; i--)
    {
      int[] first = words.get(i - 1);
      int[] second = words.get(i);
      if (second[0] != first[1] + 1 || text.charAt(first[1]) != ' '
          || !is_plain(text, first, i == 1 && complete)
          || !is_plain(text, second, false))
        continue;
      Target split = new Target(cursor - text.length() + first[0],
          text.substring(first[0], second[1]), null,
          words_before(text, words, i - 1), Collections.<String>emptyList());
      out.add(split.typed_as(split.first_part(), split.second_part()));
    }
    return out;
  }

  /** What the user most likely meant by [target], or null to leave it. */
  static String repair(Target target, Model model, ContextWords words,
      Decoder.Geometry geometry, PersonalizationStore personalization)
  {
    if (target.is_split())
      return join(target, model, words, geometry, personalization);
    String typed = target.word.toLowerCase(Locale.ROOT);
    if (!model.knows(typed) || words.is_name(target.word)
        || is_users_word(typed, personalization))
      return null;
    List<String> options = new ArrayList<String>();
    for (String option : words.slip_sources(typed, geometry))
      if (model.knows(option)
          && !personalization.is_rejected_correction(typed, option))
        options.add(option);
    if (options.isEmpty())
      return null;
    int best = model.better_option(target.before, typed, options,
        target.after, MARGIN);
    return best < 0 ? null : with_case_of(target.word, options.get(best));
  }

  private static String join(Target target, Model model, ContextWords words,
      Decoder.Geometry geometry, PersonalizationStore personalization)
  {
    String first = target.parts[0].toLowerCase(Locale.ROOT);
    String second = target.parts[1].toLowerCase(Locale.ROOT);
    boolean firstIsWord = is_word(first, words);
    boolean secondIsWord = is_word(second, words);
    if ((firstIsWord && secondIsWord)
        || (firstIsWord && CONTRACTION_ENDS.contains(second))
        // e mail, t shirt
        || (first.length() == 1 && secondIsWord)
        || first.length() + second.length() < 3
        || is_users_word(first, personalization)
        || is_users_word(second, personalization))
      return null;
    List<String> options = new ArrayList<String>();
    // A letter alone may be meant (the d string), so it must fit exactly.
    for (String option : words.split_sources(first, second, geometry,
          !(firstIsWord && second.length() == 1)))
      if (model.knows(option)
          && !personalization.is_rejected_correction(first + second, option))
        options.add(option);
    if (options.isEmpty())
      return null;
    String option = options.remove(0);
    if (!options.isEmpty())
    {
      int best = model.better_option(target.before, option, options,
          target.after, 0f);
      if (best >= 0)
        option = options.get(best);
    }
    return with_case_of(target.word, option);
  }

  private static boolean is_word(String word, ContextWords words)
  {
    return word.length() == 1 ? LETTER_WORDS.contains(word)
      : words.contains(word);
  }

  private static boolean is_users_word(String word,
      PersonalizationStore personalization)
  {
    return personalization.is_learned(word)
      || personalization.replacement_rule(word) != null;
  }

  private static String with_case_of(String typed, String word)
  {
    return Character.isUpperCase(typed.charAt(0))
      ? Character.toUpperCase(word.charAt(0)) + word.substring(1) : word;
  }

  /** Whether one nearby key, missed letter, extra letter or swap turns
      [intended] into [typed]. */
  static boolean is_one_slip(String intended, String typed,
      Decoder.Geometry geometry)
  {
    int length = intended.length();
    int extra = typed.length() - length;
    if (extra < -1 || extra > 1)
      return false;
    int i = 0;
    while (i < Math.min(length, typed.length())
        && intended.charAt(i) == typed.charAt(i))
      i++;
    if (extra < 0)
      return intended.startsWith(typed.substring(i), i + 1);
    if (extra > 0)
    {
      // In a run of equal letters any of them may be the extra one, and the
      // comparison above stops after the run.
      if (!typed.startsWith(intended.substring(i), i + 1))
        return false;
      char added = typed.charAt(i);
      return (i > 0 && is_slip_key(intended.charAt(i - 1), added, geometry))
        || (i < length && is_slip_key(intended.charAt(i), added, geometry));
    }
    if (i == length)
      return false;
    if (intended.startsWith(typed.substring(i + 1), i + 1))
      return geometry.are_neighbours(intended.charAt(i), typed.charAt(i));
    return i + 1 < length && intended.charAt(i) == typed.charAt(i + 1)
      && intended.charAt(i + 1) == typed.charAt(i)
      && intended.startsWith(typed.substring(i + 2), i + 2);
  }

  private static boolean is_slip_key(char key, char added,
      Decoder.Geometry geometry)
  {
    return key == added || geometry.are_neighbours(key, added);
  }

  /** [sentenceStart] is false when the start of the sentence is unknown. */
  private static void add_target(List<Target> out, String text,
      List<int[]> words, int index, boolean sentenceStart, int cursor)
  {
    int[] span = words.get(index);
    if (span[1] - span[0] < 2
        || !is_plain(text, span, index == 0 && sentenceStart))
      return;
    List<String> after = new ArrayList<String>(2);
    for (int i = index + 1; i < words.size(); i++)
    {
      if (text.substring(words.get(i - 1)[1], words.get(i)[0]).trim()
          .length() > 0)
        return;
      after.add(lower(text, words.get(i)));
    }
    out.add(new Target(cursor - text.length() + span[0],
          text.substring(span[0], span[1]), null,
          words_before(text, words, index), after));
  }

  private static List<String> words_before(String text, List<int[]> words,
      int index)
  {
    List<String> before = new ArrayList<String>();
    for (int i = Math.max(0, index - MAX_BEFORE); i < index; i++)
      before.add(lower(text, words.get(i)));
    return before;
  }

  /** Only a-z, except for a capital that starts a sentence. */
  private static boolean is_plain(String text, int[] span,
      boolean sentenceStart)
  {
    for (int i = span[0]; i < span[1]; i++)
    {
      char c = text.charAt(i);
      boolean capital = i == span[0] && sentenceStart && c >= 'A' && c <= 'Z';
      if (!capital && (c < 'a' || c > 'z'))
        return false;
    }
    return true;
  }

  private static String lower(String text, int[] span)
  {
    return Decoder.normalize_correction_text(
        text.substring(span[0], span[1]).replace('\u2019', '\''));
  }
}
