package juloo.keyboard2.suggestions;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Finds typing slips that are real words ("one or the best"), which only the
 * words around them can show. scripts/eval_real_word_typos.py measures these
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
    /** As typed. */
    public final String word;
    /** From the start of the sentence, in lowercase. */
    final List<String> before;
    final List<String> after;

    private Target(int start_, String word_, List<String> before_,
        List<String> after_)
    {
      start = start_;
      word = word_;
      before = before_;
      after = after_;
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

  private ContextRepair() {}

  /** Words that the last finished word before the cursor helps to judge,
      farthest first. [cursor] is the cursor's offset in the editor. */
  public static List<Target> targets(EditorContext context, int cursor)
  {
    if (!context.readable || !context.holds_running_text())
      return Collections.emptyList();
    String text = context.textBeforeCursor;
    int end = text.length();
    while (end > 0 && EditorContext.is_word_char(text.charAt(end - 1)))
      end--;
    // {start, end} of the words of the last finished word's sentence.
    List<int[]> words = new ArrayList<int[]>();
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
    List<Target> out = new ArrayList<Target>(2);
    int last = words.size() - 1;
    if (last >= 2 && FILLERS.contains(lower(text, words.get(last - 1))))
      add_target(out, text, words, last - 2, complete, cursor);
    if (last >= 1 && !FILLERS.contains(lower(text, words.get(last))))
      add_target(out, text, words, last - 1, complete, cursor);
    return out;
  }

  /** What the user most likely meant by [target], or null to leave it. */
  static String repair(Target target, Model model, ContextWords words,
      Decoder.Geometry geometry, PersonalizationStore personalization)
  {
    String typed = target.word.toLowerCase(Locale.ROOT);
    if (!model.knows(typed) || personalization.is_learned(typed)
        || personalization.replacement_rule(typed) != null)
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
    if (best < 0)
      return null;
    String option = options.get(best);
    return Character.isUpperCase(target.word.charAt(0))
      ? Character.toUpperCase(option.charAt(0)) + option.substring(1)
      : option;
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
    String word = text.substring(span[0], span[1]);
    if (word.length() < 2)
      return;
    for (int i = 0; i < word.length(); i++)
    {
      char c = word.charAt(i);
      boolean capital = i == 0 && index == 0 && sentenceStart
        && c >= 'A' && c <= 'Z';
      if (!capital && (c < 'a' || c > 'z'))
        return;
    }
    List<String> after = new ArrayList<String>(2);
    for (int i = index + 1; i < words.size(); i++)
    {
      if (text.substring(words.get(i - 1)[1], words.get(i)[0]).trim()
          .length() > 0)
        return;
      after.add(lower(text, words.get(i)));
    }
    List<String> before = new ArrayList<String>();
    for (int i = Math.max(0, index - MAX_BEFORE); i < index; i++)
      before.add(lower(text, words.get(i)));
    out.add(new Target(cursor - text.length() + span[0], word, before,
          after));
  }

  private static String lower(String text, int[] span)
  {
    return Decoder.normalize_correction_text(
        text.substring(span[0], span[1]).replace('\u2019', '\''));
  }
}
