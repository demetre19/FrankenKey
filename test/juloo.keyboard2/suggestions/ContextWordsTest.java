package juloo.keyboard2.suggestions;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Arrays;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class ContextWordsTest
{
  private static final String BUNDLED =
    "assets/language_packs/shared/context_words.bin";

  @Rule
  public TemporaryFolder temp = new TemporaryFolder();

  @Test
  public void two_word_context_leads_and_single_words_fill_in()
      throws Exception
  {
    ContextWords table = ContextWords.load(new File(BUNDLED));

    assertEquals("this is", "a", table.following("this", "is").get(0));
    assertEquals("the", table.following("this", "is").get(1));
    assertEquals("The pair must beat the single word.", "day",
        table.following("the", "next").get(0));
    assertEquals("An unknown earlier word falls back to the last word.",
        table.following(null, "next"), table.following("xqzzt", "next"));
    assertTrue(table.following("the", "xqzzt").isEmpty());
    assertTrue(table.following(null, null).isEmpty());
  }

  @Test
  public void completions_are_most_used_words_longer_than_the_prefix()
      throws Exception
  {
    ContextWords table = ContextWords.load(new File(BUNDLED));

    assertEquals("the", table.completions("th", 3).get(0));
    assertEquals(3, table.completions("th", 3).size());
    assertFalse(table.completions("the", 6).contains("the"));
    assertTrue(table.completions("xqz", 6).isEmpty());
    assertTrue(ContextWords.empty().completions("th", 3).isEmpty());
  }

  @Test
  public void rejects_truncated_extended_or_foreign_tables() throws Exception
  {
    byte[] valid = Files.readAllBytes(new File(BUNDLED).toPath());
    assertRejected(Arrays.copyOf(valid, valid.length - 1));
    assertRejected(Arrays.copyOf(valid, valid.length + 1));
    byte[] foreign = valid.clone();
    foreign[0] = 'X';
    assertRejected(foreign);
  }

  @Test
  public void editor_context_reads_the_words_before_the_cursor()
  {
    assertContext("this is ", "", "this", "is");
    assertContext("This is th", "th", "this", "is");
    assertContext("yes, I\u2019m ", "", "yes", "i'm");
    assertContext("done. ", "", null, null);
    assertContext("done. Next ", "", null, "next");
    assertContext("one\n", "", null, null);
    assertContext("", "", null, null);
    assertNull("Text that disagrees with the typed word is not trusted.",
        prose("this is").words_before("th"));
    assertNull("An unreadable editor keeps the tracked context.",
        EditorContext.EMPTY.words_before(""));
    assertNull("Commands and addresses are not sentences.",
        new EditorContext(EditorContext.EditorClass.TERMINAL, false,
          "git commit ", "", null).words_before(""));
    assertFalse(prose(" ").has_text_before(""));
    assertFalse(prose("th").has_text_before("th"));
    assertTrue(prose("Done. ").has_text_before(""));
  }

  private static void assertContext(String text, String typed, String prior,
      String previous)
  {
    assertArrayEquals(text, new String[] { prior, previous },
        prose(text).words_before(typed));
  }

  private static EditorContext prose(String text)
  {
    return new EditorContext(EditorContext.EditorClass.PROSE, false, text, "",
        null);
  }

  private void assertRejected(byte[] data) throws Exception
  {
    File file = temp.newFile();
    Files.write(file.toPath(), data);
    try
    {
      ContextWords.load(file);
      fail("A corrupt context word table must be refused.");
    }
    catch (IOException e) {}
  }
}
