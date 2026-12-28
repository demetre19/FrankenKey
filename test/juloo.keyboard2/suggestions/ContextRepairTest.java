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
    assertTrue("Neither is a name.",
        words.slip_sources("tom", KEYS).isEmpty());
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
    return ContextRepair.targets(new EditorContext(
          EditorContext.EditorClass.PROSE, false, text, "", null),
        text.length());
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
