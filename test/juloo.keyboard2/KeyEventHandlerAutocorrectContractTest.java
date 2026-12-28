package juloo.keyboard2;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Resources;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.CorrectionInfo;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.ExtractedText;
import android.view.inputmethod.ExtractedTextRequest;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import juloo.keyboard2.suggestions.LanguageModel;
import juloo.keyboard2.suggestions.ContextRepair;
import juloo.keyboard2.suggestions.ContextWords;
import juloo.keyboard2.suggestions.Decoder;
import juloo.keyboard2.suggestions.PersonalizationStore;
import juloo.keyboard2.suggestions.SharedDecoder;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@org.robolectric.annotation.Config(sdk = 35)
public class KeyEventHandlerAutocorrectContractTest
{
  private final List<SharedDecoder> _decoders = new ArrayList<SharedDecoder>();

  @After
  public void tearDown()
  {
    for (SharedDecoder decoder : _decoders)
      decoder.close();
  }

  @Test
  public void space_and_punctuation_commit_the_decoder_correction_once()
      throws Exception
  {
    for (Boundary boundary : new Boundary[] {
        new Boundary("space", KeyValue.getSpecialKeyByName("space"), " "),
        new Boundary("period", KeyValue.getKeyByName("."), ".") })
    {
      Harness harness = harness("teh", true, true);
      installCorrection(harness.decoder, harness.key, "teh", "the");

      harness.handler.key_up(boundary.key, Pointers.Modifiers.EMPTY, null);

      assertEquals(boundary.name
          + " must commit the READY decoder correction and its exact separator as one visible replacement.",
          "the" + boundary.separator, harness.receiver.input.text.toString());
      assertEquals(boundary.name
          + " correction must perform exactly one replacement commit.",
          1, harness.receiver.input.commitTextCalls);
      assertEquals(boundary.name
          + " correction must remove the original typed word once.",
          1, harness.receiver.input.deleteSurroundingCalls);
      assertFalse(boundary.name
          + " commit must invalidate its request key so a second tap cannot reuse stale correction data.",
          harness.decoder.is_current(harness.key));
    }
  }

  @Test
  public void right_swipe_commits_the_decoder_correction_immediately()
      throws Exception
  {
    Harness harness = harness("teh", true, true);
    installCorrection(harness.decoder, harness.key, "teh", "the");

    harness.handler.keyboard_swiped_right();

    assertEquals("A right swipe must commit the READY correction and one space in a single replacement.",
        "the ", harness.receiver.input.text.toString());
    assertEquals(1, harness.receiver.input.commitTextCalls);
    assertFalse("The accepted request key must not be reusable.",
        harness.decoder.is_current(harness.key));
  }

  @Test
  public void right_swipe_accepts_the_top_suggestion_without_autocorrection()
      throws Exception
  {
    Harness harness = harness("teh", false, true);
    Decoder.Candidate literal = candidate("teh", "teh",
        Decoder.SOURCE_LITERAL, 8192, 0, 0, false, false,
        Decoder.Role.ENTERED_LITERAL);
    Decoder.Candidate top = candidate("tea", "tea",
        Decoder.SOURCE_CDICT_SPATIAL, 0, 1, Decoder.EDIT_SUBSTITUTION, true,
        false, Decoder.Role.WORD);
    installResult(harness.decoder, result(harness.key, "teh",
          new Decoder.Candidate[] { top, literal }, literal, null));

    harness.handler.keyboard_swiped_right();

    assertEquals("Without an autocorrection the right swipe accepts the first suggestion.",
        "tea ", harness.receiver.input.text.toString());
  }

  @Test
  public void right_swipe_keeps_a_valid_literal_unless_its_shortcut_leads()
      throws Exception
  {
    Harness harness = harness("hone", false, true);
    Decoder.Candidate literal = candidate("hone", "hone",
        Decoder.SOURCE_LITERAL | Decoder.SOURCE_CDICT_EXACT, 0, 0, 0, true,
        false, Decoder.Role.WORD);
    Decoder.Candidate home = candidate("home", "home",
        Decoder.SOURCE_CDICT_SPATIAL, -100, 1, Decoder.EDIT_SUBSTITUTION,
        true, false, Decoder.Role.WORD);
    installResult(harness.decoder, result(harness.key, "hone",
          new Decoder.Candidate[] { home, literal }, literal, null));
    harness.handler.keyboard_swiped_right();
    assertEquals("A valid word that autocorrect kept must not be swapped by the swipe.",
        "hone ", harness.receiver.input.text.toString());

    Harness cant = harness("cant", false, true);
    Decoder.Candidate valid = candidate("cant", "cant",
        Decoder.SOURCE_LITERAL | Decoder.SOURCE_HUNSPELL, 0, 0, 0, true,
        false, Decoder.Role.WORD);
    Decoder.Candidate shortcut = candidate("can't", "can't",
        Decoder.SOURCE_CDICT_EXACT | Decoder.SOURCE_WHITELIST, -100, 1,
        Decoder.EDIT_OMISSION, true, false, Decoder.Role.WORD);
    installResult(cant.decoder, result(cant.key, "cant",
          new Decoder.Candidate[] { shortcut, valid }, valid, null));
    cant.handler.keyboard_swiped_right();
    assertEquals("A leading dictionary shortcut is the explicit swipe target.",
        "can't ", cant.receiver.input.text.toString());
  }

  @Test
  public void right_swipe_without_a_word_or_result_acts_as_space()
      throws Exception
  {
    Harness empty = harness("", true, true);
    empty.handler.keyboard_swiped_right();
    assertEquals("No typed word: a right swipe inserts a plain space.",
        " ", empty.receiver.input.text.toString());

    Harness pending = harness("teh", false, true);
    clearResult(pending.decoder);
    pending.handler.keyboard_swiped_right();
    assertEquals("A pending result must never block: fall back to the space key.",
        "teh ", pending.receiver.input.text.toString());
  }

  @Test
  public void bare_enter_performs_the_editor_action_instead_of_inserting_a_newline()
      throws Exception
  {
    Harness harness = harness("message", true, true);
    harness.config.editor_config.has_editor_action = true;
    harness.config.editor_config.actionId = EditorInfo.IME_ACTION_SEND;

    harness.handler.key_up(KeyValue.getSpecialKeyByName("enter"),
        Pointers.Modifiers.EMPTY, null);

    assertEquals("Bare Enter must invoke the editor's advertised action.",
        1, harness.receiver.input.editorActionCalls);
    assertEquals(EditorInfo.IME_ACTION_SEND,
        harness.receiver.input.lastEditorAction);
    assertEquals("Bare Enter must not insert a line break when the action accepts it.",
        "message", harness.receiver.input.text.toString());
    assertEquals(0, harness.receiver.input.enterKeyEvents);
  }

  @Test
  public void bare_enter_falls_back_to_raw_key_events_when_the_action_rejects_it()
      throws Exception
  {
    Harness harness = harness("command", false, false);
    harness.config.editor_config.has_editor_action = true;
    harness.config.editor_config.actionId = EditorInfo.IME_ACTION_GO;
    harness.receiver.input.acceptEditorAction = false;

    harness.handler.key_up(KeyValue.getSpecialKeyByName("enter"),
        Pointers.Modifiers.EMPTY, null);

    assertEquals(1, harness.receiver.input.editorActionCalls);
    assertEquals("Rejected editor actions must fall back to Enter down/up for terminal-style editors.",
        2, harness.receiver.input.enterKeyEvents);
    assertEquals("Raw Enter fallback must not synthesize committed text.",
        "command", harness.receiver.input.text.toString());
  }

  @Test
  public void shift_enter_commits_a_literal_newline_without_sending()
      throws Exception
  {
    Harness harness = harness("first", false, true);
    harness.config.editor_config.has_editor_action = true;
    harness.config.editor_config.actionId = EditorInfo.IME_ACTION_SEND;
    Pointers.Modifiers shift = Pointers.Modifiers.EMPTY.with_extra_mod(
        KeyValue.getSpecialKeyByName("shift"));

    harness.handler.key_up(KeyValue.getSpecialKeyByName("enter"), shift, null);

    assertEquals("Shift+Enter must insert a literal line break.",
        "first\n", harness.receiver.input.text.toString());
    assertEquals("Shift+Enter must not invoke the editor's Send action.",
        0, harness.receiver.input.editorActionCalls);
    assertEquals(0, harness.receiver.input.enterKeyEvents);
  }

  @Test
  public void manual_shift_off_blocks_case_only_word_correction()
      throws Exception
  {
    Harness harness = harness("Done. ", true, true,
        TextUtils.CAP_MODE_SENTENCES, false, true);
    assertTrue("The phone-path fixture must begin with automatic sentence Shift enabled.",
        harness.handler._autocap._should_enable_shift);

    harness.handler.key_down(
        KeyValue.getSpecialKeyByName("shift"), false);
    assertFalse("The user's Shift tap must turn automatic sentence Shift off.",
        harness.handler._autocap._should_enable_shift);
    assertTrue(harness.handler.send_text("o"));
    assertTrue(harness.handler.send_text("m"));
    assertTrue(harness.handler.send_text("p"));
    Shadows.shadowOf(Looper.getMainLooper()).idle();

    assertEquals("Shift-off must survive actual sentence-start typing after a full stop.",
        "Done. omp", harness.receiver.input.text.toString());
    Decoder.RequestKey typedKey = harness.handler._current_request_key;
    assertNotNull(typedKey);
    installCorrection(harness.decoder, typedKey, "omp", "Omp");
    harness.handler.handle_space_bar();

    assertEquals("A deliberate lowercase sentence start must win over a case-only learned-word correction.",
        "Done. omp ", harness.receiver.input.text.toString());
  }

  @Test
  public void prose_punctuation_removes_a_plain_space_and_keeps_one_afterward()
      throws Exception
  {
    for (char punctuation : new char[] { '.', ',', '!', '?', ';', ':' })
    {
      Harness harness = harness("word", false, true);

      harness.handler.handle_space_bar();
      harness.handler.key_up(
          KeyValue.getKeyByName(String.valueOf(punctuation)),
          Pointers.Modifiers.EMPTY, null);
      harness.handler.handle_space_bar();
      harness.handler.handle_space_bar();

      assertEquals("Prose typing word Space " + punctuation
          + " Space must attach punctuation and retain exactly one following space.",
          "word" + punctuation + " ",
          harness.receiver.input.text.toString());
    }
  }

  @Test
  public void prose_double_space_inserts_period_and_following_space()
      throws Exception
  {
    Harness harness = harness("word", false, true);

    harness.handler.handle_space_bar();
    harness.handler.handle_space_bar();

    assertEquals("The enabled double-space setting must replace the first space with a full stop and one following space.",
        "word. ", harness.receiver.input.text.toString());
  }

  @Test
  public void disabled_double_space_period_preserves_the_second_space()
      throws Exception
  {
    Harness harness = harness("word", false, true);
    harness.config.double_space_period = false;

    harness.handler.handle_space_bar();
    harness.handler.handle_space_bar();

    assertEquals("Turning off double-space period must preserve both spaces.",
        "word  ", harness.receiver.input.text.toString());
  }

  @Test
  public void structured_fields_and_termux_keep_literal_spacing()
      throws Exception
  {
    for (int variation : new int[] {
        android.text.InputType.TYPE_TEXT_VARIATION_URI,
        android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS })
    {
      Harness harness = harness("word", false, true);
      harness.config.editor_config.should_use_sentence_assistance = false;
      harness.receiver.editorInfo.inputType =
        android.text.InputType.TYPE_CLASS_TEXT | variation;

      harness.handler.handle_space_bar();
      harness.handler.handle_space_bar();

      assertEquals("URI and email editors must preserve literal double spaces.",
          "word  ", harness.receiver.input.text.toString());
    }

    Harness termux = harness("word", false, true, 0, true);
    termux.handler.handle_space_bar();
    termux.handler.handle_space_bar();

    assertEquals("Termux raw input must preserve literal double spaces.",
        "word  ", termux.receiver.input.text.toString());
  }

  @Test
  public void sentence_case_unspaced_period_becomes_space_before_next_word()
      throws Exception
  {
    Harness harness = harness("Notive how many", true, true);
    clearResult(harness.decoder);

    harness.handler.key_up(KeyValue.getKeyByName("."),
        Pointers.Modifiers.EMPTY, null);
    assertTrue(harness.handler.send_text("spelling"));
    harness.handler.handle_space_bar();

    assertEquals("An unspaced period inside sentence-case prose must become the intended word boundary when the following word completes.",
        "Notive how many spelling ", harness.receiver.input.text.toString());
  }

  @Test
  public void lowercase_dotted_text_remains_literal()
      throws Exception
  {
    Harness harness = harness("notive how many", true, true);
    clearResult(harness.decoder);

    harness.handler.key_up(KeyValue.getKeyByName("."),
        Pointers.Modifiers.EMPTY, null);
    assertTrue(harness.handler.send_text("spelling"));
    harness.handler.handle_space_bar();

    assertEquals("Fully lowercase dotted text may be a URL or domain and must remain literal.",
        "notive how many.spelling ", harness.receiver.input.text.toString());
  }

  @Test
  public void period_repair_keeps_the_completed_word_eligible_for_late_correction()
      throws Exception
  {
    Harness harness = harness("This teh", true, true);
    clearResult(harness.decoder);

    harness.handler.key_up(KeyValue.getKeyByName("."),
        Pointers.Modifiers.EMPTY, null);
    assertTrue(harness.handler.send_text("x"));
    harness.handler.handle_space_bar();
    Decoder.Result late = correctionResult(harness.key, "teh", "the");
    installResult(harness.decoder, late);
    harness.handler.decoder_result_ready(late);

    assertEquals("Repairing the accidental period must preserve the prior word's exact delayed-correction request.",
        "This the x ", harness.receiver.input.text.toString());
  }

  @Test
  public void real_sentence_spacing_ellipses_and_structured_text_keep_periods()
      throws Exception
  {
    Harness sentence = harness("This ends", false, true);
    assertTrue(sentence.handler.send_text(". "));
    assertTrue(sentence.handler.send_text("next"));
    sentence.handler.handle_space_bar();
    assertEquals("A period followed by a real space is a sentence ending, not an accidental word boundary.",
        "This ends. next ", sentence.receiver.input.text.toString());

    Harness ellipsis = harness("This pauses", false, true);
    assertTrue(ellipsis.handler.send_text("..."));
    assertTrue(ellipsis.handler.send_text("next"));
    ellipsis.handler.handle_space_bar();
    assertEquals("An ellipsis must remain deliberate punctuation.",
        "This pauses...next ", ellipsis.receiver.input.text.toString());

    Harness structured = harness("Visit Domain", false, true);
    structured.config.editor_config.should_use_sentence_assistance = false;
    assertTrue(structured.handler.send_text("."));
    assertTrue(structured.handler.send_text("com"));
    structured.handler.handle_space_bar();
    assertEquals("Structured editors must never receive prose period repair.",
        "Visit Domain.com ", structured.receiver.input.text.toString());

    Harness domain = harness("Visit example", false, true);
    assertTrue(domain.handler.send_text("."));
    assertTrue(domain.handler.send_text("com"));
    domain.handler.handle_space_bar();
    assertEquals("A recognized domain in normal prose must remain dotted even when the sentence contains capitals.",
        "Visit example.com ", domain.receiver.input.text.toString());
  }

  @Test
  public void digit_adjacent_periods_survive_in_sentence_case_prose()
      throws Exception
  {
    Harness decimal = harness("Opus 5", false, true);
    assertTrue(decimal.handler.send_text("."));
    assertTrue(decimal.handler.send_text("5"));
    decimal.handler.handle_space_bar();
    assertEquals("A period between digits is a decimal or version number, never an accidental word boundary.",
        "Opus 5.5 ", decimal.receiver.input.text.toString());

    Harness version = harness("Opus v2", false, true);
    assertTrue(version.handler.send_text("."));
    assertTrue(version.handler.send_text("0"));
    version.handler.handle_space_bar();
    assertEquals("A period before a digit survives even after a letter token.",
        "Opus v2.0 ", version.receiver.input.text.toString());
  }

  @Test
  public void automatic_correction_reports_editor_metadata_for_platform_flash()
      throws Exception
  {
    Harness harness = harness("prefix teh", true, true);
    harness.receiver.input.extractedStartOffset = 100;
    installCorrection(harness.decoder, harness.key, "teh", "the");

    harness.handler.handle_space_bar();

    assertEquals("Autocorrection must still replace only the active word and append its separator.",
        "prefix the ", harness.receiver.input.text.toString());
    assertEquals("A changed automatic correction must notify the editor exactly once so Android can render its standard corrected-range fade.",
        1, harness.receiver.input.commitCorrectionCalls);
    CorrectionInfo info = harness.receiver.input.correctionInfo;
    assertNotNull("The editor notification must carry correction metadata.", info);
    assertEquals("The correction offset must be absolute, including ExtractedText.startOffset, so the editor highlights the replaced word.",
        107, info.getOffset());
    assertEquals("The correction metadata must identify the exact text replaced by autocorrect.",
        "teh", info.getOldText().toString());
    assertEquals("The correction metadata must exclude the separator and identify only the corrected word.",
        "the", info.getNewText().toString());
  }

  @Test
  public void pending_separator_correction_applies_only_when_exact_result_arrives()
      throws Exception
  {
    Harness harness = harness("prefix teh", true, true);
    harness.receiver.input.extractedStartOffset = 100;
    clearResult(harness.decoder);

    harness.handler.handle_space_bar();

    assertEquals("A slow decoder must never block the separator; the literal word and space must appear immediately.",
        "prefix teh ", harness.receiver.input.text.toString());
    assertTrue("The exact completed-word request must remain current while its nonblocking boundary correction is pending.",
        harness.decoder.is_current(harness.key));

    Decoder.Result result = correctionResult(harness.key, "teh", "the");
    installResult(harness.decoder, result);
    harness.handler.decoder_result_ready(result);

    assertEquals("The exact late READY result must safely replace the unchanged word boundary.",
        "prefix the ", harness.receiver.input.text.toString());
    assertEquals("A late automatic correction must emit one platform correction notification for the editor fade.",
        1, harness.receiver.input.commitCorrectionCalls);
    assertEquals("Late correction metadata must preserve the absolute pre-separator word offset.",
        107, harness.receiver.input.correctionInfo.getOffset());
    assertFalse("Resolving the boundary must invalidate its completed-word request before the next word.",
        harness.decoder.is_current(harness.key));

    harness.handler.handle_backspace();
    assertEquals("Backspace after a late accepted correction must delete only its separator.",
        "prefix the", harness.receiver.input.text.toString());
    harness.handler.key_up(KeyValue.getKeyByName("x"),
        Pointers.Modifiers.EMPTY, null);
    assertEquals("The next typed character must continue after the accepted correction.",
        "prefix thex", harness.receiver.input.text.toString());
  }

  @Test
  public void provisional_fast_result_keeps_boundary_pending_for_full_result()
      throws Exception
  {
    Harness harness = harness("prefix teh", true, true);
    clearResult(harness.decoder);
    harness.handler.handle_space_bar();

    Decoder.Candidate literal = candidate("teh", "teh",
        Decoder.SOURCE_LITERAL, 0, 0, 0, false, false,
        Decoder.Role.ENTERED_LITERAL);
    Decoder.Result provisional = result(harness.key, "teh",
        new Decoder.Candidate[] { literal }, literal, null, false);
    installResult(harness.decoder, provisional);
    harness.handler.decoder_result_ready(provisional);

    assertEquals("A provisional fast preview must leave the literal boundary pending instead of finalizing it.",
        "prefix teh ", harness.receiver.input.text.toString());

    Decoder.Result complete = correctionResult(harness.key, "teh", "the");
    installResult(harness.decoder, complete);
    harness.handler.decoder_result_ready(complete);
    assertEquals("The later full boundary result must still be able to correct the exact pending word.",
        "prefix the ", harness.receiver.input.text.toString());
  }

  @Test
  public void late_boundary_correction_survives_fast_following_word()
      throws Exception
  {
    Harness harness = harness("prefix teh", true, true);
    clearResult(harness.decoder);

    harness.handler.handle_space_bar();
    harness.handler.key_up(KeyValue.getKeyByName("x"),
        Pointers.Modifiers.EMPTY, null);

    assertEquals("Typing the next word must remain immediate while the prior completed-word request finishes.",
        "prefix teh x", harness.receiver.input.text.toString());
    assertTrue("The completed-word request must remain current briefly so decoder speed cannot decide correctness.",
        harness.decoder.is_current(harness.key));

    Decoder.Result result = correctionResult(harness.key, "teh", "the");
    installResult(harness.decoder, result);
    harness.handler.decoder_result_ready(result);

    assertEquals("A late result must repair only the previous word while preserving the following word exactly.",
        "prefix the x", harness.receiver.input.text.toString());
    assertEquals("The delayed previous-word repair must report one editor correction.",
        1, harness.receiver.input.commitCorrectionCalls);
    assertFalse("After resolving the old boundary, decoding must advance to the current following word.",
        harness.decoder.is_current(harness.key));
  }
  @Test
  public void late_boundary_correction_survives_several_fast_following_letters()
      throws Exception
  {
    Harness harness = harness("prefix teh", true, true);
    clearResult(harness.decoder);

    harness.handler.handle_space_bar();
    for (String letter : new String[] { "n", "e", "x", "t" })
      harness.handler.key_up(KeyValue.getKeyByName(letter),
          Pointers.Modifiers.EMPTY, null);

    Decoder.Result result = correctionResult(harness.key, "teh", "the");
    installResult(harness.decoder, result);
    harness.handler.decoder_result_ready(result);

    assertEquals("Decoder latency must not decide correctness while a short following word is typed at full speed.",
        "prefix the next", harness.receiver.input.text.toString());
  }

  @Test
  public void next_separator_retains_old_boundary_for_latent_correction()
      throws Exception
  {
    Harness harness = harness("prefix teh", true, true);
    clearResult(harness.decoder);

    harness.handler.handle_space_bar();
    harness.handler.key_up(KeyValue.getKeyByName("x"),
        Pointers.Modifiers.EMPTY, null);
    harness.handler.handle_space_bar();

    assertEquals("A second completed word must appear immediately without overwriting the prior pending boundary.",
        "prefix teh x ", harness.receiver.input.text.toString());
    assertFalse("The prior request no longer owns the current suggestion strip after the next boundary.",
        harness.decoder.is_current(harness.key));

    Decoder.Result latent = correctionResult(harness.key, "teh", "the");
    installResult(harness.decoder, latent);
    harness.handler.decoder_result_ready(latent);
    assertEquals("A completed full spellcheck may repair the exact previous word after the next separator.",
        "prefix the x ", harness.receiver.input.text.toString());
  }

  @Test
  public void latent_correction_revalidates_two_following_words()
      throws Exception
  {
    Harness harness = harness("prefix teh", true, true);
    clearResult(harness.decoder);

    harness.handler.handle_space_bar();
    harness.handler.key_up(KeyValue.getKeyByName("x"),
        Pointers.Modifiers.EMPTY, null);
    harness.handler.handle_space_bar();
    harness.handler.key_up(KeyValue.getKeyByName("y"),
        Pointers.Modifiers.EMPTY, null);

    Decoder.Result latent = correctionResult(harness.key, "teh", "the");
    installResult(harness.decoder, latent);
    harness.handler.decoder_result_ready(latent);

    assertEquals("A full spellcheck may repair an exact word while preserving two subsequently typed words.",
        "prefix the x y", harness.receiver.input.text.toString());
  }

  @Test
  public void latent_correction_reaches_back_across_three_recent_sentences()
      throws Exception
  {
    Harness harness = harness("prefix teh", true, true);
    clearResult(harness.decoder);

    harness.handler.handle_space_bar();
    assertTrue(harness.handler.send_text("x"));
    harness.handler.handle_space_bar();
    String following = "one two. three four. five six. seven";
    assertTrue(harness.handler.send_text(following));
    int cursorBeforeCorrection = harness.receiver.input.cursor;

    Decoder.Result latent = correctionResult(harness.key, "teh", "the");
    installResult(harness.decoder, latent);
    harness.handler.decoder_result_ready(latent);

    assertEquals("A completed full spellcheck may repair an unchanged word up to three recent sentences behind the cursor.",
        "prefix the x " + following,
        harness.receiver.input.text.toString());
    assertEquals("A backward correction must restore the cursor after the complete following text.",
        cursorBeforeCorrection, harness.receiver.input.cursor);
  }

  @Test
  public void latent_correction_stays_bounded_beyond_three_sentences()
      throws Exception
  {
    Harness harness = harness("prefix teh", true, true);
    clearResult(harness.decoder);

    harness.handler.handle_space_bar();
    assertTrue(harness.handler.send_text("x"));
    harness.handler.handle_space_bar();
    String following = "one. two. three. four. five";
    assertTrue(harness.handler.send_text(following));

    Decoder.Result latent = correctionResult(harness.key, "teh", "the");
    installResult(harness.decoder, latent);
    harness.handler.decoder_result_ready(latent);

    assertEquals("The backward scanner must fail closed after its three-sentence safety window.",
        "prefix teh x " + following,
        harness.receiver.input.text.toString());
  }

  @Test
  public void latent_correction_uses_absolute_extracted_text_offsets()
      throws Exception
  {
    Harness harness = harness("prefix teh", true, true);
    harness.receiver.input.extractedStartOffset = 100;
    clearResult(harness.decoder);

    harness.handler.handle_space_bar();
    harness.handler.key_up(KeyValue.getKeyByName("x"),
        Pointers.Modifiers.EMPTY, null);
    harness.handler.handle_space_bar();

    Decoder.Result latent = correctionResult(harness.key, "teh", "the");
    installResult(harness.decoder, latent);
    harness.handler.decoder_result_ready(latent);

    assertEquals("A latent correction must translate extracted-text-local indices to absolute editor selection offsets.",
        "prefix the x ", harness.receiver.input.text.toString());
    assertEquals("Latent correction metadata must retain the absolute word offset.",
        107, harness.receiver.input.correctionInfo.getOffset());
  }

  @Test
  public void cursor_move_after_following_character_rejects_late_boundary()
      throws Exception
  {
    Harness harness = harness("prefix teh", true, true);
    clearResult(harness.decoder);
    harness.handler.handle_space_bar();
    harness.handler.key_up(KeyValue.getKeyByName("x"),
        Pointers.Modifiers.EMPTY, null);

    int oldCursor = harness.receiver.input.cursor;
    harness.receiver.input.setSelection(0, 0);
    harness.handler.selection_updated(oldCursor, 0, 0);

    Decoder.Result stale = correctionResult(harness.key, "teh", "the");
    installResult(harness.decoder, stale);
    harness.handler.decoder_result_ready(stale);

    assertEquals("Moving the cursor must fail closed rather than rewrite an old word boundary.",
        "prefix teh x", harness.receiver.input.text.toString());
    assertEquals("Rejecting a stale result must not emit correction metadata.",
        0, harness.receiver.input.commitCorrectionCalls);
  }

  @Test
  public void backspace_in_following_word_keeps_late_accepted_correction()
      throws Exception
  {
    Harness harness = harness("prefix teh", true, true);
    clearResult(harness.decoder);
    harness.handler.handle_space_bar();
    harness.handler.key_up(KeyValue.getKeyByName("x"),
        Pointers.Modifiers.EMPTY, null);

    Decoder.Result result = correctionResult(harness.key, "teh", "the");
    installResult(harness.decoder, result);
    harness.handler.decoder_result_ready(result);
    harness.handler.handle_backspace();

    assertEquals("Backspace in the following word must keep the accepted prior correction and delete only the current character.",
        "prefix the ", harness.receiver.input.text.toString());
  }



  @Test
  public void stale_replacement_selection_callbacks_preserve_accepted_correction()
      throws Exception
  {
    Harness harness = harness("prefix teh", true, true);
    clearResult(harness.decoder);
    harness.handler.handle_space_bar();
    Decoder.Result result = correctionResult(harness.key, "teh", "the");
    installResult(harness.decoder, result);
    harness.handler.decoder_result_ready(result);

    harness.handler.selection_updated(11, 0, 0);
    harness.handler.selection_updated(0, 11, 11);
    harness.handler.handle_backspace();

    assertEquals("Delayed selection callbacks from the editor's internal replacement must not make Backspace restore the source.",
        "prefix the", harness.receiver.input.text.toString());
  }

  @Test
  public void moving_back_into_corrected_word_cancels_stale_undo()
      throws Exception
  {
    for (int cursor : new int[] { 7, 9, 10 })
    {
      Harness harness = harness("prefix teh", true, true);
      clearResult(harness.decoder);
      harness.handler.handle_space_bar();
      Decoder.Result result = correctionResult(harness.key, "teh", "the");
      installResult(harness.decoder, result);
      harness.handler.decoder_result_ready(result);

      harness.receiver.input.setSelection(cursor, cursor);
      harness.receiver.input.staleReadCursor = 11;
      harness.handler.selection_updated(11, cursor, cursor);
      harness.handler.handle_backspace();

      String expected = cursor == 7 ? "prefixthe "
        : cursor == 9 ? "prefix te " : "prefix th ";
      assertEquals("Returning the cursor to the start, inside, or immediately after the corrected word must settle correction undo before Backspace, even while editor readback still reports the old insertion point.",
          expected, harness.receiver.input.text.toString());
    }
  }

  @Test
  public void pointer_up_modifier_refresh_preserves_accepted_correction()
      throws Exception
  {
    Harness harness = harness("prefix teh", true, true);
    clearResult(harness.decoder);
    harness.handler.handle_space_bar();
    Decoder.Result result = correctionResult(harness.key, "teh", "the");
    installResult(harness.decoder, result);
    harness.handler.decoder_result_ready(result);

    harness.handler.mods_changed(Pointers.Modifiers.EMPTY);
    harness.handler.handle_backspace();

    assertEquals("A neutral pointer-up modifier refresh must not make Backspace restore the source.",
        "prefix the", harness.receiver.input.text.toString());
  }

  @Test
  public void verified_stale_pre_separator_selection_callback_keeps_late_result_safe()
      throws Exception
  {
    Harness harness = harness("prefix teh", true, true);
    clearResult(harness.decoder);
    harness.handler.handle_space_bar();
    harness.handler.mods_changed(Pointers.Modifiers.EMPTY);

    harness.handler.selection_updated(9, 0, 0);
    harness.handler.selection_updated(10, 11, 11);
    harness.handler.currently_typed_word(snapshot(999, "", false));
    Decoder.Result result = correctionResult(harness.key, "teh", "the");
    installResult(harness.decoder, result);
    harness.handler.decoder_result_ready(result);

    assertEquals("A delayed pre-separator selection notification must not cancel correction when the live editor still proves the exact post-separator cursor and suffix.",
        "prefix the ", harness.receiver.input.text.toString());
  }

  @Test
  public void key_down_keeps_unchanged_separator_boundary_live_for_ready_result()
      throws Exception
  {
    Harness harness = harness("teh", true, true);
    clearResult(harness.decoder);
    harness.handler.handle_space_bar();
    Decoder.Result late = correctionResult(harness.key, "teh", "the");
    harness.handler.key_down(KeyValue.getKeyByName("x"), false);
    installResult(harness.decoder, late);
    harness.handler.decoder_result_ready(late);
    assertEquals("A key press alone must not discard a correction while the captured word, separator, cursor, and editor connection are still exact.",
        "the ", harness.receiver.input.text.toString());
    assertEquals("The accepted late result must report correction metadata before the next key mutates the editor.",
        1, harness.receiver.input.commitCorrectionCalls);
  }

  @Test
  public void editor_change_rejects_pending_separator_correction()
      throws Exception
  {
    Harness moved = harness("teh", true, true);
    clearResult(moved.decoder);
    moved.handler.handle_space_bar();
    Decoder.Result movedLate = correctionResult(moved.key, "teh", "the");
    moved.receiver.input.setSelection(0, 0);
    installResult(moved.decoder, movedLate);
    moved.handler.decoder_result_ready(movedLate);

    assertEquals("A moved cursor must prevent a late decoder result from rewriting the old boundary.",
        "teh ", moved.receiver.input.text.toString());

    Harness changed = harness("teh", true, true);
    clearResult(changed.decoder);
    changed.handler.handle_space_bar();
    Decoder.Result changedLate = correctionResult(changed.key, "teh", "the");
    changed.receiver.input.commitText("x", 1);
    installResult(changed.decoder, changedLate);
    changed.handler.decoder_result_ready(changedLate);

    assertEquals("A changed editor suffix must prevent stale late correction even when the captured request itself completed.",
        "teh x", changed.receiver.input.text.toString());
    assertEquals("Rejected late results must not emit misleading editor correction metadata.",
        0, changed.receiver.input.commitCorrectionCalls);
  }

  @Test
  public void termux_never_stages_late_separator_correction()
      throws Exception
  {
    Harness harness = harness("teh", true, true, 0, true);
    clearResult(harness.decoder);

    harness.handler.handle_space_bar();
    Decoder.Result late = correctionResult(harness.key, "teh", "the");
    installResult(harness.decoder, late);
    harness.handler.decoder_result_ready(late);

    assertEquals("TYPE_NULL terminal input must keep its immediate literal boundary when no result was READY at separator time.",
        "teh ", harness.receiver.input.text.toString());
    assertEquals("Termux must never receive late editor correction metadata.",
        0, harness.receiver.input.commitCorrectionCalls);
  }

  @Test
  public void suggestion_commit_replaces_everything_typed_even_when_cursor_relative_drifts()
      throws Exception
  {
    Harness harness = harness("demet", true, true);
    installCorrection(harness.decoder, harness.key, "demet",
        "demetre19@gmail.com");
    // Simulate a transient editor selection echo that shifted the tracked
    // cursor one code point into the word without a refresh.
    java.lang.reflect.Field cursorField = CurrentlyTypedWord.class
      .getDeclaredField("_w_cursor");
    cursorField.setAccessible(true);
    cursorField.setInt(getTypedWord(harness.handler), -1);

    harness.handler.suggestion_entered(harness.key, "demetre19@gmail.com");

    assertEquals("A suggestion tap must replace the whole typed word even"
        + " when the tracked cursor drifted inside it.",
        "demetre19@gmail.com ", harness.receiver.input.text.toString());
  }

  @Test
  public void suggestion_commit_replaces_everything_typed_when_tracker_lost_first_char()
      throws Exception
  {
    Harness harness = harness("demet", true, true);
    installCorrection(harness.decoder, harness.key, "demet",
        "demetre19@gmail.com");
    // Simulate the tracker having dropped the first typed character.
    java.lang.reflect.Field wordField = CurrentlyTypedWord.class
      .getDeclaredField("_w");
    wordField.setAccessible(true);
    StringBuilder w = (StringBuilder)wordField.get(getTypedWord(harness.handler));
    w.delete(0, 1);

    harness.handler.suggestion_entered(harness.key, "demetre19@gmail.com");

    assertEquals("A suggestion tap must still replace the whole editor word"
        + " when the tracker lost the first character.",
        "demetre19@gmail.com ", harness.receiver.input.text.toString());
  }

  @Test
  public void predictions_continue_after_every_kind_of_word() throws Exception
  {
    Harness harness = predictionHarness("this is ");
    assertPredicts(harness, "a");
    for (int i = 0; i < 8; i++)
    {
      Decoder.Result shown = predictions(harness);
      harness.handler.suggestion_entered(shown.key, shown.words()[0].surface);
      assertTrue("Tapping a prediction must bring up the next ones after \""
          + harness.receiver.input.text + "\".",
          predictions(harness).words().length >= 3);
    }
    assertTrue("An unknown word must not empty the strip.",
        predictions(predictionHarness("xqzzt ")).words().length >= 3);
  }

  @Test
  public void predictions_follow_the_editor_not_the_typing_history()
      throws Exception
  {
    Harness sentence = predictionHarness("we are done");
    type(sentence, ". ");
    assertEquals("A new sentence starts with a capital.", "The",
        predictions(sentence).words()[1].surface);

    Harness moved = predictionHarness("this is  morning");
    moved.receiver.input.setSelection(8, 8);
    moved.handler.selection_updated(16, 8, 8);
    assertPredicts(moved, "a");

    Harness emptied = predictionHarness("this is ");
    emptied.receiver.input.text.setLength(0);
    emptied.receiver.input.setSelection(0, 0);
    emptied.handler.selection_updated(8, 0, 0);
    assertEquals("An empty field keeps its own controls.", 0,
        predictions(emptied).words().length);
  }

  @Test
  public void space_after_a_suggestion_is_not_a_double_space()
      throws Exception
  {
    Harness harness = harness("wor", false, true);
    harness.handler.suggestion_entered(harness.key, "word");

    harness.handler.handle_space_bar();
    assertEquals("The suggestion already added this space.", "word ",
        harness.receiver.input.text.toString());

    harness.handler.handle_space_bar();
    assertEquals("A second press is a deliberate double space.", "word. ",
        harness.receiver.input.text.toString());

    Harness typed = harness("wor", false, true);
    typed.handler.suggestion_entered(typed.key, "word");
    type(typed, "a");
    typed.handler.handle_space_bar();
    assertEquals("Later spaces are ordinary spaces.", "word a ",
        typed.receiver.input.text.toString());
  }

  @Test
  public void later_words_correct_a_typo_that_is_a_real_word()
      throws Exception
  {
    assertTyped("one of the best ", "", "one or the best ");
    assertTyped("One of the best.", "", "One or the best.");
    assertTyped("Of the best ", "", "Or the best ");
    assertTyped("one or the other ", "", "one or the other ");
    // The two words that settle it must directly follow in one sentence.
    assertTyped("one or. the best ", "", "one or. the best ");
    assertTyped("one or, the best ", "", "one or, the best ");
    // Shouted words and words from before this session are left alone.
    assertTyped("one OR the best ", "", "one OR the best ");
    assertTyped("one or the best ", "one or ", "the best ");
  }

  @Test
  public void context_repair_keeps_the_cursor_and_further_typing()
      throws Exception
  {
    Harness harness = repairHarness("");
    type_words(harness, "one or the best ");
    harness.handler.key_up(KeyValue.makeCharKey('d'),
        Pointers.Modifiers.EMPTY, null);
    settle();
    assertEquals("one of the best d", harness.receiver.input.text.toString());
    assertEquals(17, harness.receiver.input.cursor);
    type_words(harness, "ay or the best ");
    assertEquals("one of the best day of the best ",
        harness.receiver.input.text.toString());
  }

  @Test
  public void words_split_by_a_stray_space_are_joined() throws Exception
  {
    assertTyped("gets everything ", "", "gets everyrhj g ");
    assertTyped("Everything.", "", "Everyrhj g.");
    assertTyped("gets everything this one ", "", "gets everythi g this one ");
    // Text from before this session is left alone.
    assertTyped("everyrhj g ", "everyrhj ", "g ");

    Harness later = repairHarness("");
    type_words(later, "everyrhj g or the best ");
    assertEquals("Offsets of later words follow the join.",
        "everything of the best ", later.receiver.input.text.toString());

    Harness undone = repairHarness("");
    type_words(undone, "everythi g ");
    for (int i = 0; i < 3; i++)
    {
      undone.handler.handle_backspace();
      settle();
    }
    type_words(undone, " g everythi g ");
    assertEquals("everythi g everythi g ",
        undone.receiver.input.text.toString());
  }

  @Test
  public void undone_context_repair_is_not_repeated() throws Exception
  {
    Harness harness = repairHarness("");
    type_words(harness, "one or the best ");
    assertEquals("one of the best ", harness.receiver.input.text.toString());

    for (int i = 0; i < 10; i++)
    {
      harness.handler.handle_backspace();
      settle();
    }
    assertEquals("one of", harness.receiver.input.text.toString());
    harness.handler.handle_backspace();
    settle();
    type_words(harness, "r the best or the best ");
    assertEquals("one or the best or the best ",
        harness.receiver.input.text.toString());
  }

  @Test
  public void context_repair_leaves_deliberate_words() throws Exception
  {
    Harness picked = repairHarness("one o");
    picked.handler.suggestion_entered(picked.decoder.current_key(), "or");
    type_words(picked, "the best ");
    assertEquals("A picked word is final.", "one or the best ",
        picked.receiver.input.text.toString());

    Harness edited = repairHarness("");
    type_words(edited, "one on");
    edited.handler.handle_backspace();
    settle();
    type_words(edited, "r the best ");
    assertEquals("A hand-corrected word is final.", "one or the best ",
        edited.receiver.input.text.toString());

    Harness learned = repairHarness("");
    learned.decoder.learn_word(learned.session, "or");
    type_words(learned, "one or the best ");
    assertEquals("A taught word is final.", "one or the best ",
        learned.receiver.input.text.toString());
  }

  private void assertTyped(String expected, String existing, String typed)
      throws Exception
  {
    Harness harness = repairHarness(existing);
    type_words(harness, typed);
    assertEquals(expected, harness.receiver.input.text.toString());
  }

  /** Type at a pace that lets each word be checked before the next. */
  private static void type_words(Harness harness, String text)
      throws Exception
  {
    for (String word : text.split("(?<= )"))
    {
      type(harness, word);
      settle();
    }
  }

  /** The bundled model only loads on Android. This one reads "or" as a slip
      for "of" unless "other" follows. */
  private Harness repairHarness(String text) throws Exception
  {
    Harness harness = predictionHarness(text);
    Field field = SharedDecoder.class.getDeclaredField("_workerResources");
    field.setAccessible(true);
    Object resources = field.get(harness.decoder);
    Field model = resources.getClass().getDeclaredField("wordModel");
    model.setAccessible(true);
    model.set(resources, new ContextRepair.Model()
        {
          @Override public boolean knows(String word) { return true; }

          @Override public int better_option(List<String> before,
              String typed, List<String> options, List<String> after,
              float margin)
          {
            return typed.equals("or") && !after.contains("other")
              ? options.indexOf("of") : -1;
          }
        });
    return harness;
  }

  /** Let the worker and the editor callbacks finish. */
  private static void settle() throws Exception
  {
    for (int i = 0; i < 30; i++)
    {
      Shadows.shadowOf(Looper.getMainLooper()).idleFor(
          java.time.Duration.ofMillis(10));
      Thread.sleep(5L);
    }
  }

  private Harness predictionHarness(String text) throws Exception
  {
    Harness harness = harness(text, true, true);
    harness.receiver.editorInfo.inputType =
      android.text.InputType.TYPE_CLASS_TEXT;
    install_predictions(harness.decoder);
    harness.handler.update_editor_context();
    harness.handler._current_request_key = harness.decoder.request(
        harness.session, getTypedWord(harness.handler).snapshot());
    return harness;
  }

  /** Loads the bundled table directly: a language pack also loads the spelling
      library, which only exists on Android. */
  private static void install_predictions(SharedDecoder decoder)
      throws Exception
  {
    Field field = SharedDecoder.class.getDeclaredField("_workerResources");
    field.setAccessible(true);
    Object resources = field.get(decoder);
    Field model = resources.getClass().getDeclaredField("languageModel");
    model.setAccessible(true);
    model.set(resources, LanguageModel.load(new java.io.File(
            "assets/language_packs/en_AU/next_words.tsv")).with_context_words(
          ContextWords.load(new java.io.File(
              "assets/language_packs/shared/context_words.bin"))));
  }

  private static void type(Harness harness, String text) throws Exception
  {
    for (char c : text.toCharArray())
    {
      harness.handler.key_up(c == ' ' ? KeyValue.getSpecialKeyByName("space")
          : KeyValue.makeCharKey(c), Pointers.Modifiers.EMPTY, null);
      // A space waits for the finished word to be checked.
      long deadline = System.nanoTime() + 3_000_000_000L;
      while (!harness.receiver.input.text.toString().endsWith("" + c)
          && System.nanoTime() < deadline)
      {
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        Thread.sleep(2L);
      }
    }
  }

  private static Decoder.Result predictions(Harness harness) throws Exception
  {
    // The typed word is re-read shortly after the editor changes.
    Shadows.shadowOf(Looper.getMainLooper()).idleFor(
        java.time.Duration.ofMillis(100));
    return awaitResult(harness.decoder, harness.decoder.current_key());
  }

  private static void assertPredicts(Harness harness, String expected)
      throws Exception
  {
    Decoder.Candidate[] words = predictions(harness).words();
    assertTrue("Expected predictions after \"" + harness.receiver.input.text
        + "\".", words.length > 0);
    assertEquals(expected, words[0].surface);
  }

  private static CurrentlyTypedWord getTypedWord(KeyEventHandler handler)
      throws Exception
  {
    java.lang.reflect.Field field = KeyEventHandler.class
      .getDeclaredField("_typedword");
    field.setAccessible(true);
    return (CurrentlyTypedWord)field.get(handler);
  }

  @Test
  public void explicit_candidate_tap_does_not_report_automatic_correction()
      throws Exception
  {
    Harness harness = harness("teh", true, true);
    installCorrection(harness.decoder, harness.key, "teh", "the");

    harness.handler.suggestion_entered(harness.key, "the");

    assertEquals("A deliberate candidate selection must not masquerade as automatic editor feedback.",
        0, harness.receiver.input.commitCorrectionCalls);
  }

  @Test
  public void termux_autocorrect_and_candidate_tap_use_raw_del_events()
      throws Exception
  {
    for (boolean candidateTap : new boolean[] { false, true })
    {
      Harness harness = harness("teh", true, true, 0, true);
      installCorrection(harness.decoder, harness.key, "teh", "the");
      harness.receiver.input.rejectSurroundingReplacement = true;

      if (candidateTap)
        harness.handler.suggestion_entered(harness.key, "the");
      else
        harness.handler.handle_space_bar();

      String origin = candidateTap ? "candidate tap" : "autocorrect";
      assertEquals("Termux " + origin
          + " must replace the tracked typo and commit its separator.",
          "the ", harness.receiver.input.text.toString());
      assertEquals("Termux " + origin
          + " must not use unsupported surrounding-text deletion.",
          0, harness.receiver.input.deleteSurroundingCalls);
      assertEquals("Replacing teh through " + origin
          + " must send one raw DEL key-down per code point.",
          3, harness.receiver.input.delKeyDowns);
      assertEquals("The corrected word and separator must be one text commit.",
          1, harness.receiver.input.commitTextCalls);
      assertEquals("Termux raw-event replacement must not invoke editor correction metadata that its terminal InputConnection cannot honor.",
          0, harness.receiver.input.commitCorrectionCalls);
      assertCountsRemain(harness.prefs, "the", "teh", 0, 0);
    }
  }

  @Test
  public void termux_pending_undo_requires_unchanged_local_word_state()
      throws Exception
  {
    Harness harness = harness("teh", true, true, 0, true);
    installCorrection(harness.decoder, harness.key, "teh", "the");
    harness.handler.handle_space_bar();
    harness.receiver.input.commitText("x", 1);
    harness.handler._typedword.typed("x");

    harness.handler.handle_backspace();

    assertEquals("A later Termux Backspace must delete only the current character, not blindly rewrite an older correction.",
        "the ", harness.receiver.input.text.toString());
  }

  @Test
  public void changed_candidate_and_autocorrect_backspace_accepts_correction()
      throws Exception
  {
    for (boolean candidateClick : new boolean[] { false, true })
    {
      Harness harness = harness("teh", true, true);
      commitChangedReplacement(harness, candidateClick);

      harness.handler.key_up(KeyValue.getSpecialKeyByName("backspace"),
          Pointers.Modifiers.EMPTY, null);

      String origin = candidateClick ? "candidate click" : "separator autocorrect";
      assertEquals("Backspace after a changed " + origin
          + " must accept the correction and delete only its separator.",
          "the", harness.receiver.input.text.toString());
      assertEquals("Accepting the changed " + origin
          + " must not perform a source-restoration commit.",
          1, harness.receiver.input.commitTextCalls);
      assertCountsRemain(harness.prefs, "the", "teh", 0, 0);

      harness.handler.key_up(KeyValue.getKeyByName("x"),
          Pointers.Modifiers.EMPTY, null);
      assertEquals("The next typed character after " + origin
          + " must continue after the accepted correction.",
          "thex", harness.receiver.input.text.toString());
    }
  }

  @Test
  public void backspace_never_restores_a_longer_typo()
      throws Exception
  {
    Harness harness = harness("keyas", true, true);
    installCorrection(harness.decoder, harness.key, "keyas", "keys");
    harness.handler.handle_space_bar();
    assertEquals("The fixture must first replace the longer typo.",
        "keys ", harness.receiver.input.text.toString());

    harness.handler.handle_backspace();

    assertEquals("Backspace must remove the separator normally instead of making the corrected text longer by restoring an extra source letter.",
        "keys", harness.receiver.input.text.toString());
    assertEquals("A rejected length-increasing undo must not perform a second replacement commit.",
        1, harness.receiver.input.commitTextCalls);
  }

  @Test
  public void backspace_after_same_length_correction_deletes_separator()
      throws Exception
  {
    Harness harness = harness("aa", true, true);
    installCorrection(harness.decoder, harness.key, "aa", "as");
    harness.handler.handle_space_bar();
    assertEquals("The fixture must first replace the same-length typo.",
        "as ", harness.receiver.input.text.toString());

    harness.handler.handle_backspace();

    assertEquals("Backspace after an accepted correction must delete the separator instead of restoring the typo.",
        "as", harness.receiver.input.text.toString());
    assertEquals("Deleting the separator must not perform a second replacement commit.",
        1, harness.receiver.input.commitTextCalls);
  }

  @Test
  public void accepted_thys_to_thus_then_manual_this_uses_corrected_source()
      throws Exception
  {
    Harness harness = harness("thys", true, true);
    installCorrection(harness.decoder, harness.key, "thys", "thus");

    harness.handler.handle_space_bar();
    assertEquals("The fixture must first reproduce the unwanted thys-to-thus autocorrection.",
        "thus ", harness.receiver.input.text.toString());
    harness.handler.key_up(KeyValue.getSpecialKeyByName("backspace"),
        Pointers.Modifiers.EMPTY, null);
    assertEquals("Backspace must accept the correction and delete only its separator before manual editing.",
        "thus", harness.receiver.input.text.toString());
    assertCountsRemain(harness.prefs, "thus", "thys", 0, 0);

    for (int i = 0; i < 2; i++)
      harness.handler.key_up(KeyValue.getSpecialKeyByName("backspace"),
          Pointers.Modifiers.EMPTY, null);
    harness.handler.send_text("is");
    assertEquals("Removing s and y then typing is must visibly produce this.",
        "this", harness.receiver.input.text.toString());
    harness.handler.handle_space_bar();

    assertEquals("The final user-approved correction and boundary must remain in the editor.",
        "this ", harness.receiver.input.text.toString());
    assertCountsRemain(harness.prefs, "thus", "thys", 0, 0);
    assertEquals("Typing over an unwanted correction must count against it.",
        1, new PersonalizationStore(harness.prefs)
          .correction_rejection_count("thys", "thus"));
    assertEquals("Manual editing after acceptance must not create source-literal undo learning.",
        0, wordCount(harness.prefs, "thys"));
  }

  @Test
  public void secondary_replacement_backspace_accepts_new_target()
      throws Exception
  {
    for (boolean candidateClick : new boolean[] { false, true })
    {
      Harness harness = harness("thus", true, true);
      harness.handler.key_up(KeyValue.getSpecialKeyByName("backspace"),
          Pointers.Modifiers.EMPTY, null);
      harness.handler.key_up(KeyValue.getSpecialKeyByName("backspace"),
          Pointers.Modifiers.EMPTY, null);
      harness.handler.send_text("is");
      assertEquals("The fixture must first create the editor-verified manual correction.",
          "this", harness.receiver.input.text.toString());

      Decoder.RequestKey correctedKey = harness.handler._current_request_key;
      assertNotNull(correctedKey);
      awaitResult(harness.decoder, correctedKey);
      installCorrection(harness.decoder, correctedKey, "this", "thit");
      if (candidateClick)
        harness.handler.suggestion_entered(correctedKey, "thit");
      else
        harness.handler.handle_space_bar();
      assertEquals("The secondary replacement must be visible before Backspace.",
          "thit ", harness.receiver.input.text.toString());

      harness.handler.key_up(KeyValue.getSpecialKeyByName("backspace"),
          Pointers.Modifiers.EMPTY, null);

      String origin = candidateClick ? "candidate click" : "separator autocorrect";
      assertEquals("Backspace after the secondary " + origin
          + " must accept the new target and delete only its separator.",
          "thit", harness.receiver.input.text.toString());
      assertCountsRemain(harness.prefs, "thit", "this", 0, 0);
    }
  }

  @Test
  public void disabled_or_unsafe_context_commits_literal_separator_not_available_correction()
      throws Exception
  {
    for (Gate gate : new Gate[] {
        new Gate("disabled autocorrect", false, true),
        new Gate("unsafe editor", true, false) })
    {
      Harness harness = harness("teh", gate.autocorrect, gate.safeEditor);
      installCorrection(harness.decoder, harness.key, "teh", "the");

      harness.handler.handle_space_bar();

      assertEquals(gate.name
          + " must preserve the literal token even if a correction object is otherwise available.",
          "teh ", harness.receiver.input.text.toString());
      assertEquals(gate.name
          + " must insert only the separator, not run a surrounding-word replacement.",
          0, harness.receiver.input.deleteSurroundingCalls);
    }
  }

  @Test
  public void stale_or_wrong_request_result_is_never_used_at_commit_boundary()
      throws Exception
  {
    Harness harness = harness("teh", true, true);
    Decoder.RequestKey stale = harness.key;
    Decoder.RequestKey current = harness.decoder.request(harness.session,
        snapshot(99, "tehx", false));
    awaitResult(harness.decoder, current);
    harness.handler._current_request_key = current;
    installCorrection(harness.decoder, stale, "teh", "the");

    harness.handler.handle_space_bar();

    assertEquals("A correction produced for an older request must not replace the current typed text.",
        "teh ", harness.receiver.input.text.toString());
  }

  @Test
  public void standalone_lower_i_is_promoted_once_at_whitespace_or_sentence_boundaries()
      throws Exception
  {
    String[] separators = new String[] { " ", "." };
    String[] boundaryNames = new String[] {
      "whitespace boundary", "sentence punctuation boundary"
    };

    for (int i = 0; i < separators.length; ++i)
    {
      Harness harness = harness("i", false, true);

      harness.handler.handle_word_separator(separators[i]);

      assertEquals("A standalone lower i must become I only when "
          + boundaryNames[i] + " commits the active word.",
          "I" + separators[i], harness.receiver.input.text.toString());
      assertEquals("The standalone-i rewrite must leave the cursor after its committed boundary.",
          2, harness.receiver.input.cursor);
      assertEquals("A standalone-i rewrite must remove exactly the active one-letter word.",
          1, harness.receiver.input.deleteSurroundingCalls);
      assertEquals("A standalone-i rewrite must commit one atomic replacement with its boundary.",
          1, harness.receiver.input.commitTextCalls);
    }
  }

  @Test
  public void standalone_i_field_policy_rewrites_only_exact_typed_token_at_boundary()
      throws Exception
  {
    Harness allowed = harness("word ", false, true);
    allowed.config.editor_config.autocapitalise_standalone_i = true;

    allowed.handler.send_text("i");
    allowed.handler.handle_space_bar();

    assertEquals("A non-sentence-caps field that enables standalone-I must visibly promote a typed boundary token.",
        "word I ", allowed.receiver.input.text.toString());
    assertEquals("The standalone-I replacement must leave the cursor after the user's committed space.",
        7, allowed.receiver.input.cursor);
    assertEquals("Typing i then committing its boundary must perform one atomic replacement beyond the initial typed-i commit.",
        2, allowed.receiver.input.commitTextCalls);
    assertEquals("The enabled field policy must replace exactly the typed standalone i.",
        1, allowed.receiver.input.deleteSurroundingCalls);

    Harness blocked = harness("word ", false, true);
    blocked.config.editor_config.autocapitalise_standalone_i = false;

    blocked.handler.send_text("i");
    blocked.handler.handle_space_bar();

    assertEquals("A password-style field policy must preserve the user's literal typed i and space.",
        "word i ", blocked.receiver.input.text.toString());
    assertEquals("A disabled standalone-I policy must leave the cursor after normal separator insertion.",
        7, blocked.receiver.input.cursor);
    assertEquals("A disabled standalone-I policy must not delete any surrounding user text.",
        0, blocked.receiver.input.deleteSurroundingCalls);
    assertEquals("A disabled standalone-I policy must commit the typed i and separator normally.",
        2, blocked.receiver.input.commitTextCalls);

    Harness suffix = harness("h", false, true);
    suffix.config.editor_config.autocapitalise_standalone_i = true;

    suffix.handler.send_text("i");
    suffix.handler.handle_space_bar();

    assertEquals("The editor guard must preserve hi rather than rewriting its final i as a standalone word.",
        "hi ", suffix.receiver.input.text.toString());
    assertEquals("A suffix i must keep the cursor after its normal committed space.",
        3, suffix.receiver.input.cursor);
    assertEquals("A suffix i must not delete surrounding word text for a standalone-I rewrite.",
        0, suffix.receiver.input.deleteSurroundingCalls);
    assertEquals("A suffix i must use normal typed text and separator commits.",
        2, suffix.receiver.input.commitTextCalls);
  }

  @Test
  public void nonstandalone_or_already_capital_i_is_not_rewritten_at_a_boundary()
      throws Exception
  {
    String[] words = new String[] { "in", "i'", "I" };

    for (String word : words)
    {
      Harness harness = harness(word, false, true);

      harness.handler.handle_space_bar();

      assertEquals("Only an exact active word i may be promoted; " + word
          + " must remain the user's original text.",
          word + " ", harness.receiver.input.text.toString());
      assertEquals("An unchanged word must keep the cursor after its normal separator.",
          word.length() + 1, harness.receiver.input.cursor);
      assertEquals("An unchanged word must not be deleted for a standalone-i rewrite.",
          0, harness.receiver.input.deleteSurroundingCalls);
      assertEquals("An unchanged word must use only its normal separator commit.",
          1, harness.receiver.input.commitTextCalls);
    }
  }

  @Test
  public void stale_lowercase_suffix_cannot_duplicate_a_capitalized_word()
      throws Exception
  {
    Harness harness = harness("Time", true, true);
    harness.handler._typedword.set_current_word("ime");
    Decoder.RequestKey staleKey = harness.handler._current_request_key;
    assertNotNull(staleKey);
    installCorrection(harness.decoder, staleKey, "ime", "time");

    harness.handler.handle_space_bar();
    Shadows.shadowOf(Looper.getMainLooper()).idle();

    assertEquals("Autocorrect must not leave the editor's capital T and append a replacement for only the stale lowercase suffix.",
        "Time ", harness.receiver.input.text.toString());
    assertEquals("Rejecting a tracker/editor mismatch must append only the requested separator.",
        1, harness.receiver.input.commitTextCalls);
    assertEquals("A tracker/editor mismatch must not delete any part of the visible capitalized word.",
        0, harness.receiver.input.deleteSurroundingCalls);
  }

  @Test
  public void short_all_caps_token_is_preserved_at_commit_boundary()
      throws Exception
  {
    Harness substitution = harness("STM", true, true);
    installResult(substitution.decoder, correctionResult(substitution.key,
          "stm", "Atm", Decoder.EDIT_SUBSTITUTION));

    substitution.handler.handle_space_bar();

    assertEquals("The editor-verified all-caps token must survive a one-letter substitution even when an earlier lowercase decoder request offered a correction.",
        "STM ", substitution.receiver.input.text.toString());
    assertEquals("Preserving a short all-caps token must not delete visible text.",
        0, substitution.receiver.input.deleteSurroundingCalls);

    Harness transposition = harness("TEH", true, true);
    installResult(transposition.decoder, correctionResult(transposition.key,
          "teh", "The", Decoder.EDIT_TRANSPOSITION));

    transposition.handler.handle_space_bar();

    assertEquals("The final commit guard must preserve any cold two- or three-letter all-caps token.",
        "TEH ", transposition.receiver.input.text.toString());
  }

  @Test
  public void capped_long_word_suffix_cannot_request_or_commit_correction()
      throws Exception
  {
    String visible = "abcdefghijklmnopqrstuvwxy";
    String cappedSuffix = visible.substring(
        visible.length() - CurrentlyTypedWord.EDITOR_CONTEXT_LENGTH);
    Harness harness = harness(visible, true, true);
    harness.handler._typedword.set_current_word(cappedSuffix);
    assertEquals("A context read capped inside a long token must remain explicitly incomplete.",
        CurrentlyTypedWord.WordCompleteness.INCOMPLETE,
        harness.handler._typedword.snapshot().completeness);
    assertNull("Publishing an incomplete editor suffix must invalidate its decoder request instead of exposing suffix candidates.",
        harness.handler._current_request_key);

    Decoder.RequestKey unsafeKey = harness.decoder.request(harness.session,
        harness.handler._typedword.snapshot());
    harness.handler._current_request_key = unsafeKey;
    installCorrection(harness.decoder, unsafeKey, cappedSuffix,
        "abcdefghijklmnopqrst");

    harness.handler.handle_space_bar();

    assertEquals("An incomplete suffix must never replace the tail of the complete visible editor word.",
        visible + " ", harness.receiver.input.text.toString());
    assertEquals("Failing closed on incomplete readback must not delete visible text.",
        0, harness.receiver.input.deleteSurroundingCalls);
    assertEquals("Failing closed must commit only the user's requested separator.",
        1, harness.receiver.input.commitTextCalls);
  }

  @Test
  public void correction_followed_by_period_refreshes_sentence_caps_after_replacement()
      throws Exception
  {
    Harness harness = harness("teh", true, true,
        TextUtils.CAP_MODE_SENTENCES);
    harness.receiver.input.cursorCapsMode = TextUtils.CAP_MODE_SENTENCES;
    installCorrection(harness.decoder, harness.key, "teh", "the");

    harness.handler.key_up(KeyValue.getKeyByName("."),
        Pointers.Modifiers.EMPTY, null);
    harness.receiver.resetShiftStateUpdates();
    harness.handler._autocap.delayed_callback.run();

    assertEquals("A correction followed by a period must leave the corrected sentence in the editor.",
        "the.", harness.receiver.input.text.toString());
    assertEquals("A correction followed by a period must leave the cursor after that new sentence boundary.",
        4, harness.receiver.input.cursor);
    assertEquals("Correcting a word at a period must still delete the old word exactly once.",
        1, harness.receiver.input.deleteSurroundingCalls);
    assertEquals("Correcting a word at a period must still commit the corrected word and period together once.",
        1, harness.receiver.input.commitTextCalls);
    assertTrue("The period inserted by a correction must schedule fresh sentence caps for the next letter.",
        harness.receiver.shiftState);
    assertEquals("The corrected period must produce one post-replacement caps update.",
        1, harness.receiver.shiftStateCalls);
  }

  @Test
  public void rejected_correction_replacement_commits_literal_separator_without_undo_claim()
      throws Exception
  {
    Harness harness = harness("teh", true, true);
    installCorrection(harness.decoder, harness.key, "teh", "the");
    harness.receiver.input.rejectSurroundingReplacement = true;

    harness.handler.key_up(KeyValue.getSpecialKeyByName("space"),
        Pointers.Modifiers.EMPTY, null);

    assertEquals("If the editor rejects correction replacement, the user's original word and literal separator must remain.",
        "teh ", harness.receiver.input.text.toString());
    assertEquals("Fallback separator insertion must leave the cursor after the user's original word and space.",
        4, harness.receiver.input.cursor);
    assertEquals("A rejected correction must make one failed surrounding-text replacement attempt.",
        1, harness.receiver.input.deleteSurroundingCalls);
    assertEquals("A rejected correction must commit only the literal separator.",
        1, harness.receiver.input.commitTextCalls);

    harness.receiver.input.rejectSurroundingReplacement = false;
    harness.handler.key_up(KeyValue.getSpecialKeyByName("backspace"),
        Pointers.Modifiers.EMPTY, null);

    assertEquals("Backspace after a rejected correction must normally remove the separator, not claim an autocorrect undo.",
        "teh", harness.receiver.input.text.toString());
    assertEquals("Normal backspace after fallback must leave the cursor at the literal word end.",
        3, harness.receiver.input.cursor);
    assertEquals("A rejected correction followed by normal backspace must not make an undo replacement commit.",
        1, harness.receiver.input.commitTextCalls);
  }

  @Test
  public void literal_boundary_records_once_after_empty_word_key_rollover()
      throws Exception
  {
    Harness harness = harness("cazoo", false, true);
    installLiteral(harness.decoder, harness.key, "cazoo", true, false);

    harness.handler.handle_space_bar();

    assertEquals("An ordinary literal boundary must remain visible while its typed-word request rolls to the empty word.",
        "cazoo ", harness.receiver.input.text.toString());
    assertFalse("The boundary must revoke the completed word key before its prepared learning record is consumed.",
        harness.decoder.is_current(harness.key));
    assertCountsRemain(harness.prefs, "cazoo", null, 0, 0);
    assertFalse("An ordinary literal boundary must never enter the learned vocabulary.",
        new PersonalizationStore(harness.prefs).is_learned("cazoo"));
  }

  @Test
  public void changed_candidate_and_autocorrect_commit_once_on_next_action_or_finish()
      throws Exception
  {
    for (boolean candidateClick : new boolean[] { false, true })
      for (boolean finish : new boolean[] { false, true })
      {
        Harness harness = harness("teh", true, true);
        commitChangedReplacement(harness, candidateClick);

        if (finish)
          harness.handler.finished();
        else
        {
          KeyValue next = KeyValue.getKeyByName("x");
          harness.handler.key_down(next, false);
          harness.handler.key_up(next, Pointers.Modifiers.EMPTY, null);
        }

        String origin = candidateClick ? "candidate click" : "separator autocorrect";
        String acceptance = finish ? "an accepted editor finish"
          : "the next non-Backspace key-down/key-up pair";
        assertCountsRemain(harness.prefs, "the", "teh", 0, 0);
        assertEquals("A changed " + origin + " followed by " + acceptance
            + " must not record the target: nothing is learned automatically.",
            0, wordCount(harness.prefs, "the"));
        assertEquals("A changed " + origin + " followed by " + acceptance
            + " must not record the typo pair: nothing is learned automatically.",
            0, correctionCount(harness.prefs, "teh", "the"));
      }
  }

  @Test
  public void pending_replacement_never_blindly_undoes_after_cursor_or_suffix_change()
      throws Exception
  {
    Harness moved = harness("teh", true, true);
    commitChangedReplacement(moved, false);
    moved.receiver.input.setSelection(0, 0);

    moved.handler.key_up(KeyValue.getSpecialKeyByName("backspace"),
        Pointers.Modifiers.EMPTY, null);

    assertEquals("Backspace at a moved cursor must not rewrite the corrected suffix at its old insertion point.",
        "the ", moved.receiver.input.text.toString());
    assertCountsRemain(moved.prefs, "the", "teh", 0, 0);

    Harness changed = harness("teh", true, true);
    commitChangedReplacement(changed, true);
    changed.receiver.input.text.replace(0, changed.receiver.input.text.length(),
        "xyz ");
    changed.receiver.input.cursor = 4;
    changed.receiver.input.selectionStart = 4;
    changed.receiver.input.selectionEnd = 4;

    changed.handler.key_up(KeyValue.getSpecialKeyByName("backspace"),
        Pointers.Modifiers.EMPTY, null);

    assertEquals("A same-position suffix mismatch must fail closed and perform only normal Backspace on the unrelated editor text.",
        "xyz", changed.receiver.input.text.toString());
    assertCountsRemain(changed.prefs, "the", "teh", 0, 0);
  }

  private static void commitChangedReplacement(Harness harness,
      boolean candidateClick)
      throws Exception
  {
    installCorrection(harness.decoder, harness.key, "teh", "the");
    if (candidateClick)
      harness.handler.suggestion_entered(harness.key, "the");
    else
      harness.handler.handle_space_bar();
  }

  private Harness harness(String text, boolean autocorrect,
      boolean safeEditor)
      throws Exception
  {
    return harness(text, autocorrect, safeEditor, 0);
  }

  private Harness harness(String text, boolean autocorrect,
      boolean safeEditor, int capsMode)
      throws Exception
  {
    return harness(text, autocorrect, safeEditor, capsMode, false, false);
  }

  private Harness harness(String text, boolean autocorrect,
      boolean safeEditor, int capsMode, boolean termux)
      throws Exception
  {
    return harness(text, autocorrect, safeEditor, capsMode, termux, false);
  }

  private Harness harness(String text, boolean autocorrect,
      boolean safeEditor, int capsMode, boolean termux,
      boolean capsInitiallyEnabled)
      throws Exception
  {
    Context context = RuntimeEnvironment.getApplication();
    SharedPreferences prefs = context.getSharedPreferences(
        "key_event_autocorrect_" + _decoders.size(), Context.MODE_PRIVATE);
    prefs.edit().clear().commit();
    Constructor<Config> constructor = Config.class.getDeclaredConstructor(
        SharedPreferences.class, Resources.class, Boolean.class,
        juloo.keyboard2.dict.Dictionaries.class);
    constructor.setAccessible(true);
    Config config = constructor.newInstance(prefs,
        new TestResources(context.getResources()), Boolean.FALSE, null);
    config.suggestions_enabled = true;
    config.autocorrect_enabled = autocorrect;
    config.autocapitalisation = true;
    config.editor_config.caps_mode = capsMode;
    config.editor_config.caps_initially_enabled = capsInitiallyEnabled;
    config.editor_config.caps_initially_updated = false;
    config.editor_config.should_show_candidates_view = true;
    config.editor_config.should_use_typing_assistance = safeEditor;
    config.editor_config.should_autocorrect_words = safeEditor;
    config.editor_config.should_use_personalization = !termux;
    config.editor_config.should_use_sentence_assistance = safeEditor && !termux;
    config.editor_config.initial_text_before_cursor = text;
    config.editor_config.initial_text_after_cursor = "";
    config.editor_config.initial_sel_start = text.length();
    config.editor_config.initial_sel_end = text.length();

    RecordingReceiver receiver = new RecordingReceiver(text);
    if (termux)
    {
      receiver.editorInfo.inputType = android.text.InputType.TYPE_NULL;
      receiver.editorInfo.packageName = "com.termux";
    }
    final SharedDecoder[] decoder_ref = new SharedDecoder[1];
    final KeyEventHandler[] handler_ref = new KeyEventHandler[1];
    SharedDecoder decoder = new SharedDecoder(receiver.handler,
        new SharedDecoder.Callback()
        {
          @Override
          public void decoder_state_changed(SharedDecoder.Presentation state) {}

          @Override
          public void decoder_result_completed(Decoder.Result completed)
          {
            KeyEventHandler active_handler = handler_ref[0];
            if (completed != null && active_handler != null)
              active_handler.decoder_result_ready(completed);
          }

          @Override
          public void context_repair_found(long session,
              ContextRepair.Target target, String replacement)
          {
            handler_ref[0].context_repair_found(session, target, replacement);
          }
        });
    decoder_ref[0] = decoder;
    _decoders.add(decoder);
    long session = decoder.start_session(
        new Decoder.DecoderConfig(true, autocorrect, true, safeEditor),
        SharedDecoder.ResourceSpec.empty("empty"), null,
        new SharedDecoder.PersonalizationSpec(
          "test-" + _decoders.size(), prefs));
    KeyEventHandler handler = new KeyEventHandler(receiver, decoder);
    handler_ref[0] = handler;
    config.handler = handler;
    handler.started(config, session);

    Decoder.RequestKey key = decoder.current_key();
    if (key == null)
    {
      key = decoder.request(session, snapshot(1, text, false));
      handler._current_request_key = key;
    }
    if (safeEditor)
      awaitResult(decoder, key);
    return new Harness(config, receiver, prefs, decoder, handler, session, key);
  }

  private static Decoder.Result correctionResult(Decoder.RequestKey key,
      String queried, String corrected)
      throws Exception
  {
    return correctionResult(key, queried, corrected,
        Decoder.EDIT_TRANSPOSITION);
  }

  private static Decoder.Result correctionResult(Decoder.RequestKey key,
      String queried, String corrected, int editMask)
      throws Exception
  {
    Decoder.Candidate literal = candidate(Decoder.normalize(queried), queried,
        Decoder.SOURCE_LITERAL, 8192, 0, 0, false, false,
        Decoder.Role.ENTERED_LITERAL);
    Decoder.Candidate correction = candidate(Decoder.normalize(corrected),
        corrected, Decoder.SOURCE_CDICT_SPATIAL, 0, 1,
        editMask, true, false, Decoder.Role.WORD);
    return result(key, queried,
        new Decoder.Candidate[] { correction, literal }, literal, correction);
  }

  private static void installCorrection(SharedDecoder decoder,
      Decoder.RequestKey key, String queried, String corrected)
      throws Exception
  {
    installResult(decoder, correctionResult(key, queried, corrected));
  }

  private static void installLiteral(SharedDecoder decoder,
      Decoder.RequestKey key, String word, boolean recognized, boolean learned)
      throws Exception
  {
    Decoder.Candidate literal = candidate(Decoder.normalize(word), word,
        Decoder.SOURCE_LITERAL, 0, 0, 0, recognized, learned,
        Decoder.Role.ENTERED_LITERAL);
    installResult(decoder, result(key, word,
          new Decoder.Candidate[] { literal }, literal, null));
  }

  private static Decoder.Result result(Decoder.RequestKey key, String queried,
      Decoder.Candidate[] words, Decoder.Candidate literal,
      Decoder.Candidate correction)
      throws Exception
  {
    return result(key, queried, words, literal, correction, true);
  }

  private static Decoder.Result result(Decoder.RequestKey key, String queried,
      Decoder.Candidate[] words, Decoder.Candidate literal,
      Decoder.Candidate correction, boolean autocorrectionComplete)
      throws Exception
  {
    Constructor<Decoder.Result> constructor = Decoder.Result.class
      .getDeclaredConstructor(Decoder.RequestKey.class, String.class,
          Decoder.Candidate[].class, String.class, Decoder.Candidate.class,
          Decoder.Candidate.class, boolean.class, boolean.class,
          Decoder.Failure.class);
    constructor.setAccessible(true);
    return constructor.newInstance(key, queried, words, null, literal,
        correction, autocorrectionComplete, true, Decoder.Failure.NONE);
  }

  private static void installResult(SharedDecoder decoder,
      Decoder.Result result)
      throws Exception
  {
    for (String fieldName : new String[] {
        "_acceptedResult", "_lastCompletedResult" })
    {
      Field field = SharedDecoder.class.getDeclaredField(fieldName);
      field.setAccessible(true);
      field.set(decoder, result);
    }
  }
  private static void clearResult(SharedDecoder decoder)
      throws Exception
  {
    for (String fieldName : new String[] {
        "_acceptedResult", "_lastCompletedResult" })
    {
      Field field = SharedDecoder.class.getDeclaredField(fieldName);
      field.setAccessible(true);
      field.set(decoder, null);
    }
  }


  private static Decoder.Candidate candidate(String canonical, String surface,
      int sourceMask, int totalQ8, int editCount, int editMask,
      boolean recognized, boolean learned, Decoder.Role role)
      throws Exception
  {
    Constructor<Decoder.Candidate> constructor = Decoder.Candidate.class
      .getDeclaredConstructor(String.class, String.class, int.class, int.class,
          int.class, int.class, int.class, int.class, int.class, int.class,
          int.class, int.class, int.class, int.class, int.class,
          Decoder.Role.class, boolean.class, boolean.class, boolean.class);
    constructor.setAccessible(true);
    return constructor.newInstance(canonical, surface, sourceMask, -1, 0, 0,
        learned ? 1 : 0, 0, 0, 0, 0, 0, editCount, editMask, totalQ8, role,
        recognized, learned, true);
  }

  private static CurrentlyTypedWord.Snapshot snapshot(long revision,
      String word, boolean selection)
      throws Exception
  {
    Constructor<CurrentlyTypedWord.Snapshot> constructor =
      CurrentlyTypedWord.Snapshot.class.getDeclaredConstructor(long.class,
          String.class, int.class, boolean.class, TouchTrace.Snapshot.class);
    constructor.setAccessible(true);
    return constructor.newInstance(revision, word, 0, selection,
        new TouchTrace().snapshot());
  }

  private static Decoder.Result awaitResult(SharedDecoder decoder,
      Decoder.RequestKey key)
      throws Exception
  {
    long deadline = System.nanoTime() + 3_000_000_000L;
    do
    {
      Shadows.shadowOf(Looper.getMainLooper()).idle();
      Decoder.Result result = decoder.current_result(key);
      if (result != null)
        return result;
      Thread.sleep(2L);
    }
    while (System.nanoTime() < deadline);
    fail("Timed out waiting for decoder fixture result");
    return null;
  }

  private static void awaitCounts(SharedPreferences prefs, String target,
      String source, int expectedWordCount, int expectedCorrectionCount)
      throws Exception
  {
    long deadline = System.nanoTime() + 3_000_000_000L;
    do
    {
      Shadows.shadowOf(Looper.getMainLooper()).idle();
      if (wordCount(prefs, target) == expectedWordCount
          && correctionCount(prefs, source, target) == expectedCorrectionCount)
        return;
      Thread.sleep(2L);
    }
    while (System.nanoTime() < deadline);
    fail("Timed out waiting for personalization counts target=" + target
        + " source=" + source + " expected=" + expectedWordCount + "/"
        + expectedCorrectionCount + " actual=" + wordCount(prefs, target)
        + "/" + correctionCount(prefs, source, target));
  }

  private static void assertCountsRemain(SharedPreferences prefs,
      String target, String source, int expectedWordCount,
      int expectedCorrectionCount)
      throws Exception
  {
    long deadline = System.nanoTime() + 100_000_000L;
    do
    {
      Shadows.shadowOf(Looper.getMainLooper()).idle();
      assertEquals("The accepted target count must remain stable.",
          expectedWordCount, wordCount(prefs, target));
      assertEquals("The typo-pair count must remain stable.",
          expectedCorrectionCount, correctionCount(prefs, source, target));
      Thread.sleep(2L);
    }
    while (System.nanoTime() < deadline);
  }

  private static int wordCount(SharedPreferences prefs, String word)
      throws Exception
  {
    PersonalizationStore store = new PersonalizationStore(prefs);
    Method method = PersonalizationStore.class.getDeclaredMethod(
        "word_count", String.class);
    method.setAccessible(true);
    return ((Integer)method.invoke(store, word)).intValue();
  }

  private static int correctionCount(SharedPreferences prefs, String source,
      String target)
      throws Exception
  {
    if (source == null)
      return 0;
    PersonalizationStore store = new PersonalizationStore(prefs);
    Method method = PersonalizationStore.class.getDeclaredMethod(
        "correction_count", String.class, String.class);
    method.setAccessible(true);
    return ((Integer)method.invoke(store, source, target)).intValue();
  }

  private static final class Harness
  {
    final Config config;
    final RecordingReceiver receiver;
    final SharedPreferences prefs;
    final SharedDecoder decoder;
    final KeyEventHandler handler;
    final long session;
    final Decoder.RequestKey key;

    Harness(Config config_, RecordingReceiver receiver_, SharedPreferences prefs_,
        SharedDecoder decoder_, KeyEventHandler handler_, long session_,
        Decoder.RequestKey key_)
    {
      config = config_;
      receiver = receiver_;
      prefs = prefs_;
      decoder = decoder_;
      handler = handler_;
      session = session_;
      key = key_;
    }
  }

  private static final class Gate
  {
    final String name;
    final boolean autocorrect;
    final boolean safeEditor;

    Gate(String name_, boolean autocorrect_, boolean safeEditor_)
    {
      name = name_;
      autocorrect = autocorrect_;
      safeEditor = safeEditor_;
    }
  }

  private static final class Boundary
  {
    final String name;
    final KeyValue key;
    final String separator;

    Boundary(String name_, KeyValue key_, String separator_)
    {
      name = name_;
      key = key_;
      separator = separator_;
    }
  }

  private static final class RecordingReceiver
      implements KeyEventHandler.IReceiver
  {
    final Handler handler = new Handler(Looper.getMainLooper());
    final RecordingInputConnection input;
    final EditorInfo editorInfo = new EditorInfo();
    boolean shiftState;
    int shiftStateCalls;

    RecordingReceiver(String text)
    {
      input = new RecordingInputConnection(text);
    }

    void resetShiftStateUpdates()
    {
      shiftStateCalls = 0;
    }

    @Override public void handle_event_key(KeyValue.Event event) {}
    @Override public void set_shift_state(boolean state, boolean lock)
    {
      shiftState = state;
      ++shiftStateCalls;
    }
    @Override public void set_compose_pending(boolean pending) {}
    @Override public void selection_state_changed(boolean ongoing) {}
    @Override public RecordingInputConnection getCurrentInputConnection()
    {
      return input;
    }
    @Override public EditorInfo getCurrentInputEditorInfo()
    {
      return editorInfo;
    }
    @Override public Handler getHandler()
    {
      return handler;
    }
  }

  private static final class RecordingInputConnection
      extends BaseInputConnection
  {
    final StringBuilder text = new StringBuilder();
    int cursor;
    int selectionStart;
    int selectionEnd;
    int extractedStartOffset;
    int staleReadCursor = -1;
    int cursorCapsMode;
    int commitTextCalls;
    int deleteSurroundingCalls;
    int commitCorrectionCalls;
    CorrectionInfo correctionInfo;
    boolean rejectSurroundingReplacement;
    int delKeyDowns;
    int editorActionCalls;
    int lastEditorAction = -1;
    int enterKeyEvents;
    boolean acceptEditorAction = true;

    RecordingInputConnection(String initial)
    {
      super(new View(RuntimeEnvironment.getApplication()), false);
      text.append(initial);
      cursor = text.length();
      selectionStart = cursor;
      selectionEnd = cursor;
    }

    @Override
    public ExtractedText getExtractedText(ExtractedTextRequest request,
        int flags)
    {
      ExtractedText out = new ExtractedText();
      out.text = text.toString();
      out.startOffset = extractedStartOffset;
      out.selectionStart = staleReadCursor >= 0
        ? staleReadCursor : selectionStart;
      out.selectionEnd = staleReadCursor >= 0
        ? staleReadCursor : selectionEnd;
      return out;
    }

    @Override
    public int getCursorCapsMode(int reqModes)
    {
      return cursorCapsMode & reqModes;
    }

    @Override public CharSequence getTextBeforeCursor(int length, int flags)
    {
      int readCursor = staleReadCursor >= 0 ? staleReadCursor : cursor;
      return text.substring(Math.max(0, readCursor - length), readCursor);
    }

    @Override public CharSequence getTextAfterCursor(int length, int flags)
    {
      return text.substring(cursor, Math.min(text.length(), cursor + length));
    }

    @Override public CharSequence getSelectedText(int flags)
    {
      return text.substring(Math.min(selectionStart, selectionEnd),
          Math.max(selectionStart, selectionEnd));
    }

    @Override public boolean setSelection(int start, int end)
    {
      int localStart = extractedStartOffset > 0 && start >= extractedStartOffset
        ? start - extractedStartOffset : start;
      int localEnd = extractedStartOffset > 0 && end >= extractedStartOffset
        ? end - extractedStartOffset : end;
      if (localStart < 0 || localEnd < 0
          || localStart > text.length() || localEnd > text.length())
        return false;
      selectionStart = localStart;
      selectionEnd = localEnd;
      cursor = localEnd;
      return true;
    }

    @Override
    public boolean deleteSurroundingText(int before, int after)
    {
      deleteSurroundingCalls++;
      if (rejectSurroundingReplacement)
        return false;
      int start = Math.max(0, cursor - before);
      int end = Math.min(text.length(), cursor + after);
      text.delete(start, end);
      cursor = start;
      selectionStart = cursor;
      selectionEnd = cursor;
      return true;
    }

    @Override
    public boolean deleteSurroundingTextInCodePoints(int before, int after)
    {
      return deleteSurroundingText(before, after);
    }

    @Override
    public boolean commitText(CharSequence value, int newCursorPosition)
    {
      commitTextCalls++;
      int start = Math.min(selectionStart, selectionEnd);
      int end = Math.max(selectionStart, selectionEnd);
      text.replace(start, end, value.toString());
      cursor = start + value.length();
      selectionStart = cursor;
      selectionEnd = cursor;
      return true;
    }

    @Override
    public boolean commitCorrection(CorrectionInfo info)
    {
      commitCorrectionCalls++;
      correctionInfo = info;
      return true;
    }

    @Override
    public boolean performEditorAction(int actionCode)
    {
      editorActionCalls++;
      lastEditorAction = actionCode;
      return acceptEditorAction;
    }

    @Override public boolean beginBatchEdit() { return true; }
    @Override public boolean endBatchEdit() { return true; }
    @Override public boolean finishComposingText() { return true; }
    @Override public boolean sendKeyEvent(KeyEvent event)
    {
      if (event.getKeyCode() == KeyEvent.KEYCODE_DEL
          && event.getAction() == KeyEvent.ACTION_DOWN && cursor > 0)
      {
        delKeyDowns++;
        int start = text.offsetByCodePoints(cursor, -1);
        text.delete(start, cursor);
        cursor = start;
        selectionStart = cursor;
        selectionEnd = cursor;
      }
      if (event.getKeyCode() == KeyEvent.KEYCODE_ENTER)
        enterKeyEvents++;
      return true;
    }
  }

  private static final class TestResources extends Resources
  {
    TestResources(Resources base)
    {
      super(base.getAssets(), base.getDisplayMetrics(), base.getConfiguration());
    }

    @Override public float getDimension(int id) { return 1f; }
  }
}
