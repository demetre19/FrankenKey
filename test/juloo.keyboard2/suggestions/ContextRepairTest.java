package juloo.keyboard2.suggestions;

import java.io.File;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class ContextRepairTest
{
  private static final Decoder.Geometry KEYS = Decoder.Geometry.from(null);

  @Test
  public void one_slip_covers_each_kind_and_nothing_else()
  {
    assertTrue("nearby key", slip("of", "or"));
    assertTrue("swap", slip("from", "form"));
    assertTrue("missed letter", slip("for", "fr"));
    assertTrue("missed last letter", slip("they", "the"));
    assertTrue("doubled letter", slip("to", "too"));
    assertTrue("nearby extra letter", slip("he", "her"));
    assertTrue("extra first letter", slip("and", "sand"));
    assertFalse("distant key", slip("of", "oz"));
    assertFalse("distant extra letter", slip("of", "ofz"));
    assertFalse("two slips", slip("from", "firn"));
    assertFalse("same word", slip("of", "of"));
    assertFalse("prefix", slip("offer", "of"));
  }

  @Test
  public void candidates_are_ordinary_words() throws Exception
  {
    ContextWords words = ContextWords.load(new File(
          "assets/language_packs/shared/context_words.bin"));
    assertTrue(words.slip_sources("or", KEYS).contains("of"));
    assertTrue(words.slip_sources("form", KEYS).contains("from"));
    for (String word : words.slip_sources("in", KEYS))
      assertTrue(word, word.matches("[a-z]{2,}"));
    assertTrue("A contraction without its apostrophe is not judged.",
        words.slip_sources("dont", KEYS).isEmpty());
    assertTrue("A name in lowercase may be a slip.",
        words.slip_sources("js", KEYS).contains("is"));
    assertTrue(words.is_name("Tom"));
    assertFalse(words.is_name("tom"));
    assertFalse(words.is_name("Is"));
  }

  @Test
  public void stray_spaces_are_joined_only_when_a_part_is_no_word()
      throws Exception
  {
    assertJoined("everything", "everyrhj g");
    assertJoined("everything", "everythi g");
    assertJoined("everything", "everythi ng");
    assertJoined("Everything", "Everythi g");
    assertJoined("time", "ti e");
    assertJoined("and", "a d");
    for (String kept : new String[] { "in to", "every thing", "e mail",
        "t shirt", "you d", "it s", "i m", "u to", "plan b", "the d",
        "dont u", "vitamin c", "js is" })
      assertJoined(null, kept);
  }

  @Test
  public void splits_are_neighbouring_words_of_a_sentence()
  {
    assertSplits("gets everythi g ", "5 everythi g [gets]",
        "0 gets everythi []");
    assertSplits("Everythi g.", "0 Everythi g []");
    assertSplits("everythi g", new String[0]);
    assertSplits("everythi. g ");
    assertSplits("everythi, g ");
    assertSplits("everythi  g ");
    assertSplits("the Everythi g ");
    assertSplits("everythi 8 ");
  }

  private static void assertSplits(String text, String... expected)
  {
    List<String> found = new java.util.ArrayList<String>();
    for (ContextRepair.Target split : ContextRepair.splits(context(text),
          text.length()))
      found.add(split.start + " " + split.word + " " + split.before);
    assertEquals(text, java.util.Arrays.asList(expected), found);
  }

  private static void assertJoined(String expected, String typed)
      throws Exception
  {
    ContextWords words = ContextWords.load(new File(
          "assets/language_packs/shared/context_words.bin"));
    ContextRepair.Model model = new ContextRepair.Model()
      {
        @Override public boolean knows(String word) { return true; }

        @Override public int better_option(List<String> before, String word,
            List<String> options, List<String> after, float margin)
        {
          return options.indexOf("time");
        }
      };
    ContextRepair.Target split =
      ContextRepair.splits(context(typed + " "), typed.length() + 1).get(0);
    assertEquals(typed, expected, ContextRepair.repair(split, model, words,
          KEYS, PersonalizationStore.empty()));
  }

  @Test
  public void targets_wait_past_fillers_and_stop_at_sentences()
  {
    assertTargets("one or the ");
    assertTargets("one or the best ", "4 or [one] [the, best]",
        "7 the [one, or] [best]");
    assertTargets("one or them ", "4 or [one] [them]");
    assertTargets("one or them no", "4 or [one] [them]");
    assertTargets("Done. Or them ", "6 Or [] [them]");
    assertTargets("one Or them ");
    assertTargets("i don\u2019t (or) them ");
    assertTargets("don\u2019t or them ", "6 or [don't] [them]");
    assertTargets("one or/them ");
    assertTargets("one\nor them ", "4 or [] [them]");
    assertTargets("");
    assertTargets("one ");
  }

  @Test
  public void clipped_text_is_not_a_sentence_start()
  {
    StringBuilder text = new StringBuilder("Ann or them ");
    while (text.length() < EditorContext.BEFORE_LIMIT)
      text.insert(0, 'x');
    List<ContextRepair.Target> targets = targets(text.toString());
    assertEquals(1, targets.size());
    assertTrue("A word cut in half says nothing.",
        targets.get(0).before.isEmpty());
  }

  private static boolean slip(String intended, String typed)
  {
    return ContextRepair.is_one_slip(intended, typed, KEYS);
  }

  private static List<ContextRepair.Target> targets(String text)
  {
    return ContextRepair.targets(context(text), text.length());
  }

  private static EditorContext context(String text)
  {
    return new EditorContext(EditorContext.EditorClass.PROSE, false, text, "",
        null);
  }

  private static void assertTargets(String text, String... expected)
  {
    List<String> found = new java.util.ArrayList<String>();
    for (ContextRepair.Target target : targets(text))
      found.add(target.start + " " + target.word + " " + target.before + " "
          + target.after);
    assertEquals(text, java.util.Arrays.asList(expected), found);
  }
}
