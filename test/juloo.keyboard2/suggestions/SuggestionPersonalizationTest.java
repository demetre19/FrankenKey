package juloo.keyboard2.suggestions;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import juloo.keyboard2.TouchTrace;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@org.robolectric.annotation.Config(sdk = 35)
public class SuggestionPersonalizationTest
{
  private SharedPreferences _prefs;

  @Before
  public void setUp()
  {
    _prefs = RuntimeEnvironment.getApplication().getSharedPreferences(
        "decoder_personalization_test", Context.MODE_PRIVATE);
    _prefs.edit().clear().commit();
  }

  @After
  public void tearDown()
  {
    _prefs.edit().clear().commit();
  }

  @Test
  public void learned_emails_surface_by_local_part_prefix()
  {
    PersonalizationStore store = new PersonalizationStore(_prefs);
    assertTrue(store.learn_word("demetre19@gmail.com"));
    assertTrue(store.learn_word("contact@outlook.com"));
    assertTrue(store.learn_word("gmail.com"));

    PersonalizationStore reloaded = new PersonalizationStore(_prefs);

    assertEquals("A bare local-part prefix must surface the full learned email.",
        Arrays.asList("demetre19@gmail.com"),
        reloaded.suggest_words("demet", 3));
    assertTrue("A fragment after '@' must surface the learned domain.",
        reloaded.suggest_words("gma", 3).contains("gmail.com"));
  }

  @Test
  public void accepted_literal_touches_build_bounded_private_calibration()
  {
    PersonalizationStore store = new PersonalizationStore(_prefs);
    TouchTrace trace = new TouchTrace();
    for (int i = 0; i < 4; ++i)
      trace.add(TouchTrace.entry(70f, 46f, 50f, 50f, 100f, 80f));

    for (int i = 0; i < 5; ++i)
      store.record_commit("test", null, "test", trace.snapshot());

    PersonalizationStore reloaded = new PersonalizationStore(_prefs);
    PersonalizationStore.Stats stats = PersonalizationStore.stats(_prefs);
    assertEquals("Every complete accepted literal touch may contribute one calibration sample.",
        20, stats.calibratedTouches);
    assertEquals("The persisted horizontal bias must reflect the user's accepted touch center.",
        0.2f, reloaded.touch_offset_x(), 0.0001f);
    assertEquals("The persisted vertical bias must retain its normalized center.",
        -0.05f, reloaded.touch_offset_y(), 0.0001f);

    reloaded.record_commit("word", "wird", "wird", trace.snapshot());
    assertEquals("Corrected source touches are ambiguous and must never train key geometry.",
        20, PersonalizationStore.stats(_prefs).calibratedTouches);

    PersonalizationStore.clear(_prefs);
    PersonalizationStore cleared = new PersonalizationStore(_prefs);
    assertEquals(0, PersonalizationStore.stats(_prefs).calibratedTouches);
    assertEquals(0f, cleared.touch_offset_x(), 0f);
    assertFalse(PersonalizationStore.has_data(_prefs));
  }

  @Test
  public void deliberate_correction_targets_persist_and_order_by_count_then_text()
  {
    PersonalizationStore store = new PersonalizationStore(_prefs);
    record(store, "cazoo", 3);
    record(store, "cabin", 2);
    record(store, "camel", 2);

    PersonalizationStore reloaded = new PersonalizationStore(_prefs);

    assertEquals("Deliberate correction targets must survive a keyboard restart and use count-first, deterministic alphabetical tie-breaking.",
        Arrays.asList("cazoo", "cabin", "camel"),
        reloaded.suggest_words("CA", 3));
  }
  @Test
  public void settings_word_management_separates_explicit_teaching()
  {
    PersonalizationStore store = new PersonalizationStore(_prefs);
    store.record_commit("ordinary", null);

    assertTrue(store.learn_word("zebra"));
    assertTrue(store.learn_word("OMP"));
    assertTrue(store.learn_word("alpha"));
    assertFalse("Adding the same explicitly taught word twice must not inflate its adaptive weight.",
        store.learn_word("ALPHA"));
    assertFalse("The settings boundary must reject tokens the keyboard cannot safely learn.",
        store.learn_word("a"));

    PersonalizationStore reloaded = new PersonalizationStore(_prefs);
    assertEquals("The taught list must contain only explicit Teach entries.",
        Arrays.asList("alpha", "OMP", "zebra"), reloaded.taught_words());
    assertEquals("Ordinary typing and explicit Teach entries must not appear in Adaptive.",
        Collections.emptyList(), reloaded.learned_words());
    assertFalse(reloaded.is_taught("ordinary"));
    assertTrue(reloaded.is_taught("OMP"));
    assertNull("Direct settings entry must not fabricate a previous-word context.",
        reloaded.previous_word());
    assertEquals("Direct settings entry must not fabricate next-word evidence between consecutively added words.",
        0, reloaded.bigram_count("OMP", "alpha"));

    long revision = PersonalizationStore.external_revision(_prefs);
    PersonalizationStore.notify_external_change(_prefs);
    assertEquals("An external settings mutation must publish a new revision for an active IME worker.",
        revision + 1L, PersonalizationStore.external_revision(_prefs));
  }

  @Test
  public void fixed_replacement_persists_and_overrides_unknown_literal()
  {
    PersonalizationStore store = new PersonalizationStore(_prefs);
    assertTrue(store.learn_word("archaxi"));
    assertTrue(store.set_replacement("archaxi", "architecture"));

    PersonalizationStore reloaded = new PersonalizationStore(_prefs);
    PersonalizationStore.ReplacementRule rule =
      reloaded.replacement_rule("ARCHAXI");
    assertNotNull(rule);
    assertEquals("architecture", rule.target);
    assertFalse("Converting a taught mash into a correction must stop protecting the mash as a literal.",
        reloaded.is_taught("archaxi"));

    Decoder.Result result = decode(
        "archaxi", reloaded, enabledConfig(), 70);
    assertNotNull("An explicit replacement must be actionable without waiting for adaptive counts.",
        result.autocorrection);
    assertEquals("architecture", result.autocorrection.canonical);
    assertTrue("The decoder result must retain explicit-rule provenance.",
        (result.autocorrection.sourceMask & Decoder.SOURCE_REPLACEMENT) != 0);
  }

  @Test
  public void fixed_replacement_bypasses_key_distance_for_unrelated_words()
  {
    PersonalizationStore store = new PersonalizationStore(_prefs);
    assertTrue(store.set_replacement("qzxqz", "hello"));

    Decoder.Result result = decode(
        "qzxqz", new PersonalizationStore(_prefs), enabledConfig(), 700);

    assertNotNull("A user-authored exact mapping must not be rejected as too distant.",
        result.autocorrection);
    assertEquals("hello", result.autocorrection.canonical);
    assertTrue("The fixture must cross the adaptive typo-distance limit.",
        result.autocorrection.editCount > 2);
    assertTrue((result.autocorrection.sourceMask
          & Decoder.SOURCE_REPLACEMENT) != 0);
  }

  @Test
  public void best_replacement_uses_safe_learned_candidate_until_deleted()
  {
    PersonalizationStore store = new PersonalizationStore(_prefs);
    assertTrue(store.learn_word("agola"));
    assertTrue(store.set_replacement("agol", null));

    PersonalizationStore reloaded = new PersonalizationStore(_prefs);
    assertTrue(reloaded.replacement_rule("agol").uses_best_match());
    Decoder.Result delegated = decode(
        "agol", reloaded, enabledConfig(), 71);
    assertNotNull("Best-match mode must delegate to a complete safe candidate rather than the rejected literal.",
        delegated.autocorrection);
    assertEquals("agola", delegated.autocorrection.canonical);

    assertTrue(reloaded.remove_replacement("agol"));
    Decoder.Result restored = decode(
        "agol", new PersonalizationStore(_prefs), enabledConfig(), 72);
    assertTrue("Deleting the explicit rule must restore ordinary ranking without retaining hidden replacement provenance.",
        restored.autocorrection == null
          || (restored.autocorrection.sourceMask
            & Decoder.SOURCE_REPLACEMENT) == 0);
  }

  @Test
  public void correction_rows_expose_editable_pairs_and_delete_orphan_targets()
  {
    PersonalizationStore store = new PersonalizationStore(_prefs);
    store.record_selected_correction("ordimary", "ordinary");

    List<PersonalizationStore.CorrectionEntry> adaptive =
      store.correction_entries();
    assertEquals(1, adaptive.size());
    assertEquals("ordimary", adaptive.get(0).source);
    assertEquals("ordinary", adaptive.get(0).target);
    assertFalse(adaptive.get(0).explicit);

    assertTrue(store.set_replacement("ordimary", "ordinarily"));
    List<PersonalizationStore.CorrectionEntry> explicit =
      new PersonalizationStore(_prefs).correction_entries();
    assertEquals("Editing an adaptive pair must leave one deterministic explicit override for its source.",
        1, explicit.size());
    assertTrue(explicit.get(0).explicit);
    assertEquals("ordinarily", explicit.get(0).target);
    assertEquals("Superseded adaptive targets must not remain as orphan vocabulary.",
        0, new PersonalizationStore(_prefs).word_count("ordinary"));

    assertTrue(new PersonalizationStore(_prefs)
        .remove_replacement("ordimary"));
    assertTrue(new PersonalizationStore(_prefs)
        .correction_entries().isEmpty());
  }

  @Test
  public void repeated_ordinary_words_and_fragments_never_enter_vocabulary()
  {
    PersonalizationStore store = new PersonalizationStore(_prefs);
    for (int i = 0; i < 20; i++)
    {
      store.record_commit("kn", null);
      store.record_commit("ordinary", null);
    }

    PersonalizationStore reloaded = new PersonalizationStore(_prefs);
    assertEquals(0, reloaded.word_count("kn"));
    assertEquals(0, reloaded.word_count("ordinary"));
    assertEquals(0, reloaded.bigram_count("kn", "ordinary"));
    assertEquals(Collections.emptyList(), reloaded.learned_words());
  }

  @Test
  public void touch_backed_ordinary_commits_never_enter_vocabulary()
  {
    PersonalizationStore store = new PersonalizationStore(_prefs);
    TouchTrace trace = new TouchTrace();
    for (int i = 0; i < 3; ++i)
      trace.add(TouchTrace.entry(52f, 50f, 50f, 50f, 100f, 80f));
    for (int i = 0; i < 20; i++)
      store.record_commit("nad", null, "nad", trace.snapshot());

    PersonalizationStore reloaded = new PersonalizationStore(_prefs);
    assertEquals("The IME commit path must not learn literals it merely saw.",
        0, reloaded.word_count("nad"));
    assertFalse(reloaded.is_learned("nad"));
    assertEquals(Collections.emptyList(), reloaded.learned_words());
    assertEquals("Touch calibration still learns from accepted literals.",
        60, PersonalizationStore.stats(_prefs).calibratedTouches);
  }

  @Test
  public void vocabulary_policy_v2_removes_words_learned_by_ordinary_commits()
  {
    _prefs.edit()
      .putStringSet(PersonalizationStore.PREF_WORDS,
          setOf("nad\t12", "wierd\t3", "zebra\t1", "the\t2"))
      .putStringSet(PersonalizationStore.PREF_TAUGHT_WORDS, setOf("zebra"))
      .putStringSet(PersonalizationStore.PREF_CORRECTIONS,
          setOf("teh\tthe\t2"))
      .putInt(PersonalizationStore.PREF_VOCABULARY_POLICY_VERSION, 1)
      .putInt(PersonalizationStore.PREF_TOUCH_SAMPLES, 9)
      .commit();

    PersonalizationStore migrated = new PersonalizationStore(_prefs);

    assertEquals(0, migrated.word_count("nad"));
    assertEquals(0, migrated.word_count("wierd"));
    assertEquals(Arrays.asList("zebra"), migrated.taught_words());
    assertEquals(Arrays.asList("the"), migrated.learned_words());
    assertEquals(9, PersonalizationStore.stats(_prefs).calibratedTouches);
    assertEquals(2, _prefs.getInt(
          PersonalizationStore.PREF_VOCABULARY_POLICY_VERSION, 0));
  }

  @Test
  public void vocabulary_policy_migration_removes_passive_history_once()
  {
    _prefs.edit()
      .putStringSet(PersonalizationStore.PREF_WORDS,
          setOf("kn\t9", "passive\t4", "omp\t2"))
      .putStringSet(PersonalizationStore.PREF_TAUGHT_WORDS, setOf("omp"))
      .putStringSet(PersonalizationStore.PREF_BIGRAMS,
          setOf("kn\tpassive\t3"))
      .putStringSet(PersonalizationStore.PREF_CORRECTIONS,
          setOf("teh\tthe\t2"))
      .putStringSet(PersonalizationStore.PREF_CONTEXTUAL_CORRECTIONS,
          setOf("say\twrod\tword\t1"))
      .putInt(PersonalizationStore.PREF_TOUCH_SAMPLES, 17)
      .putFloat(PersonalizationStore.PREF_TOUCH_OFFSET_X, 0.1f)
      .commit();

    PersonalizationStore migrated = new PersonalizationStore(_prefs);

    assertEquals("Explicit teaching must survive cleanup.",
        Arrays.asList("omp"), migrated.taught_words());
    assertEquals("Historical correction targets must survive cleanup because old evidence cannot distinguish automatic from deliberate corrections.",
        Arrays.asList("the", "word"), migrated.learned_words());
    assertEquals(0, migrated.word_count("kn"));
    assertEquals(0, migrated.word_count("passive"));
    assertEquals(0, migrated.bigram_count("kn", "passive"));
    assertEquals("Touch calibration is unrelated to vocabulary pollution and must be preserved.",
        17, PersonalizationStore.stats(_prefs).calibratedTouches);
    assertEquals(2, _prefs.getInt(
          PersonalizationStore.PREF_VOCABULARY_POLICY_VERSION, 0));

    migrated.record_selected_correction("sally", "silly");
    PersonalizationStore reloaded = new PersonalizationStore(_prefs);
    assertEquals("The one-time migration must not delete later deliberate corrections on restart.",
        Arrays.asList("silly", "the", "word"), reloaded.learned_words());
  }


  @Test
  public void ordinary_commits_do_not_create_bigram_or_next_word_evidence()
  {
    PersonalizationStore store = PersonalizationStore.empty();
    pair(store, "good", "morning", 3);
    store.reset_context();
    store.record_word("good");

    Decoder.Result result = decode("", store, enabledConfig(), 1);

    assertEquals("Ordinary commits must not persist next-word anchors.",
        0, store.bigram_count("good", "morning"));
    assertEquals("Without deliberate vocabulary evidence, an empty request has no next-word candidates.",
        0, result.words().length);
  }

  @Test
  public void decoder_keeps_literal_and_returns_the_same_top_six_every_time()
  {
    PersonalizationStore store = PersonalizationStore.empty();
    record(store, "cazoo", 5);
    record(store, "cabin", 4);
    record(store, "camel", 3);
    record(store, "candle", 2);
    record(store, "cacao", 1);

    Decoder.Result first = decode("ca", store, enabledConfig(), 7);
    List<String> expected = surfaces(first);

    assertEquals("The decoder contract retains two deterministic pages of three word slots.",
        6, expected.size());
    assertTrue("The exact text the user typed must remain available even when learned completions compete for the top slots.",
        expected.contains("ca"));
    assertNotNull("Literal metadata must remain available for commit and learning decisions.",
        first.literal);
    assertEquals("ca", first.literal.surface);
    assertEquals(Decoder.Role.ENTERED_LITERAL, first.literal.role);

    for (int generation = 8; generation < 28; generation++)
      assertEquals("Hash-map iteration or provider timing must never reshuffle the same top-six result.",
          expected, surfaces(decode("ca", store, enabledConfig(), generation)));
  }

  @Test
  public void displayed_candidates_preserve_initial_case_without_mutating_canonical_text()
  {
    PersonalizationStore store = PersonalizationStore.empty();
    record(store, "cazoo", 3);

    Decoder.Result result = decode("Ca", store, enabledConfig(), 31);
    Decoder.Candidate learned = find(result, "cazoo");

    assertNotNull("A learned completion must remain visible for a capitalized prefix.",
        learned);
    assertEquals("Visible candidate casing must follow the user's initial capital.",
        "Cazoo", learned.surface);
    assertEquals("Ranking and personalization must continue using normalized canonical text.",
        "cazoo", learned.canonical);
  }

  @Test
  public void explicitly_learned_short_commands_keep_the_taught_case()
  {
    PersonalizationStore store = PersonalizationStore.empty();
    store.learn_word("omp");

    Decoder.Result result = decode("Omp", store, enabledConfig(), 32);

    assertNotNull("An explicitly taught lowercase command must override only the automatic initial capital at commit.",
        result.autocorrection);
    assertEquals("omp", result.autocorrection.surface);
    Decoder.Candidate learned = find(result, "omp");
    assertNotNull("The taught short command must remain visible.", learned);
    assertEquals("The candidate strip must display the exact taught casing.",
        "omp", learned.surface);
  }

  @Test
  public void disabled_or_unsafe_decoder_gates_publish_no_candidates_but_retain_literal()
  {
    PersonalizationStore store = PersonalizationStore.empty();
    record(store, "cazoo", 4);
    Decoder.DecoderConfig disabled = new Decoder.DecoderConfig(
        false, false, false, true);
    Decoder.DecoderConfig unsafe = new Decoder.DecoderConfig(
        true, true, true, false);

    for (Decoder.DecoderConfig config : new Decoder.DecoderConfig[] {
        disabled, unsafe })
    {
      Decoder.Result result = decode("Ca", store, config, 41);
      assertEquals("Typing assistance gates must prevent stale or private-context candidates from being published.",
          0, result.words().length);
      assertNull("Typing assistance gates must prevent commit-boundary autocorrect.",
          result.autocorrection);
      assertEquals("Even when assistance is gated, the immutable result must retain the exact literal for safe fallback commit.",
          "Ca", result.literal.surface);
    }
  }

  @Test
  public void correction_pairs_persist_and_reload_with_exact_counts()
  {
    PersonalizationStore store = new PersonalizationStore(_prefs);
    correction(store, "GELLO", "Hello", 3);

    assertEquals("Correction evidence must be attached to the normalized source-target pair.",
        3, store.correction_count("gello", "hello"));

    PersonalizationStore reloaded = new PersonalizationStore(_prefs);
    List<PersonalizationStore.ScoredCorrection> corrections =
      reloaded.suggest_corrections_with_counts("GELLO",
          Decoder.Geometry.from(null), 3);

    assertEquals("Persisted correction evidence must survive a keyboard restart without creating unrelated targets.",
        1, corrections.size());
    assertEquals("hello", corrections.get(0).target);
    assertEquals(3, corrections.get(0).exactCount);
    assertEquals(0, corrections.get(0).relatedCount);
  }

  @Test
  public void deliberate_correction_targets_survive_restart_and_fix_unknown_text()
  {
    PersonalizationStore store = new PersonalizationStore(_prefs);
    record(store, "thus", 5);
    for (int i = 0; i < 4; i++)
      store.record_selected_correction("thus", "this");

    assertEquals("A deliberate backspace-and-selection correction must add its target to Adaptive.",
        4, store.word_count("this"));
    PersonalizationStore reloaded = new PersonalizationStore(_prefs);
    assertEquals("Deliberate correction evidence must survive restart.",
        4, reloaded.correction_count("thus", "this"));

    Decoder.Result result = decode("thus", reloaded, enabledConfig(), 99);
    Decoder.Candidate candidate = find(result, "this");
    assertNotNull("Repeated correction-only evidence must create a usable target even when no dictionary recognizes it.",
        candidate);
    assertTrue("A correction target must be reversible through the learned-candidate affordance.",
        candidate.learned);
    assertNotNull("Four exact manual corrections must override stale accepted-literal history; explicit source-to-target training is stronger than passive word counts.",
        result.autocorrection);
    assertEquals("this", result.autocorrection.canonical);

    Decoder.Result related = decode("thos", reloaded, enabledConfig(), 100);
    Decoder.Candidate relatedCandidate = find(related, "this");
    assertNotNull("A same-index adjacent typo must inherit weaker evidence from the correction-only model.",
        relatedCandidate);
    assertEquals(0, relatedCandidate.exactCorrectionCount);
    assertEquals(4, relatedCandidate.relatedCorrectionCount);
    assertNotNull("Repeated exact learning must make the adjacent unknown typo actionable without a dictionary.",
        related.autocorrection);
    assertEquals("this", related.autocorrection.canonical);
  }

  @Test
  public void one_exact_correction_adapts_only_in_the_same_fabricated_context()
  {
    PersonalizationStore store = new PersonalizationStore(_prefs);
    Decoder.Result cold = decode("zip", store, enabledConfig(), 1000);
    assertNull("A fabricated source must remain literal before any editor-verified correction exists.",
        cold.autocorrection);

    store.record_word("flarn");
    store.record_correction("zip", "zep");
    store.record_correction("zip", "zep");
    assertEquals("The adaptive threshold must count each verified global source-target event.",
        2, store.correction_count("zip", "zep"));
    assertEquals("The completed occurrences must persist the exact previous-source-target triple.",
        2, store.contextual_correction_count("flarn", "zip", "zep"));
    assertEquals("Correction-only contextual learning must not promote a fabricated target to a global unigram.",
        0, store.word_count("zep"));

    PersonalizationStore reloaded = new PersonalizationStore(_prefs);
    reloaded.record_word("flarn");
    Decoder.Result matching =
      decode("zip", reloaded, enabledConfig(), 1001);
    assertNotNull("A twice-persisted exact contextual triple must be enough for fluid same-context adaptation.",
        matching.autocorrection);
    assertEquals("zep", matching.autocorrection.canonical);
    assertTrue("The actionable target must come from exact contextual evidence.",
        (matching.autocorrection.sourceMask
          & Decoder.SOURCE_CONTEXTUAL_CORRECTION) != 0);

    reloaded.reset_context();
    reloaded.record_word("drim");
    assertEquals("No exact correction was ever observed in the unrelated context.",
        0, reloaded.contextual_correction_count("drim", "zip", "zep"));
    assertEquals("Unrelated context commits must not fabricate next-word evidence.",
        0, reloaded.bigram_count("drim", "zep"));
    Decoder.Result unrelated =
      decode("zip", reloaded, enabledConfig(), 1002);
    assertNull("A global exact pair must not leak into a different previous-word context.",
        unrelated.autocorrection);
  }

  @Test
  public void same_context_learning_can_repair_a_two_letter_fabricated_token()
  {
    PersonalizationStore store = PersonalizationStore.empty();
    store.record_word("plim");
    store.record_correction("zi", "zo");
    store.record_correction("zi", "zo");
    assertEquals(2,
        store.contextual_correction_count("plim", "zi", "zo"));

    store.reset_context();
    store.record_word("plim");
    Decoder.Result result = decode("zi", store, enabledConfig(), 1003);
    assertNotNull("Repeated completed occurrences must let the same context replay a bounded two-letter correction.",
        result.autocorrection);
    assertEquals("zo", result.autocorrection.canonical);
    assertEquals(2, result.autocorrection.exactCorrectionCount);
    assertTrue((result.autocorrection.sourceMask
          & Decoder.SOURCE_CONTEXTUAL_CORRECTION) != 0);
  }

  @Test
  public void exact_contextual_triple_learns_three_edit_key_mash_without_global_pair()
  {
    PersonalizationStore store = PersonalizationStore.empty();
    store.record_word("plarn");
    store.record_correction("aww", "see");
    store.record_correction("aww", "see");

    assertEquals("The global pair model must remain capped at two textual edits.",
        0, store.correction_count("aww", "see"));
    assertEquals("Verified contextual triples may retain bounded three-edit key-mash occurrences.",
        2, store.contextual_correction_count("plarn", "aww", "see"));
    assertTrue(PersonalizationStore.is_plausible_contextual_correction(
          "aww", "see"));
    assertFalse("Even contextual exact evidence remains bounded and must reject four-edit rewrites.",
        PersonalizationStore.is_plausible_contextual_correction(
          "awww", "seen"));

    store.reset_context();
    store.record_word("plarn");
    Decoder.Result matching =
      decode("aww", store, enabledConfig(), 1004);
    assertNotNull("The completed three-edit occurrence must replay only through its exact contextual triple.",
        matching.autocorrection);
    assertEquals("see", matching.autocorrection.canonical);

    store.reset_context();
    store.record_word("drarn");
    Decoder.Result unrelated =
      decode("aww", store, enabledConfig(), 1005);
    assertNull("Three-edit contextual learning must not leak into another previous-word context.",
        unrelated.autocorrection);
  }

  @Test
  public void rejecting_an_applied_correction_neutralizes_its_evidence()
  {
    PersonalizationStore store = PersonalizationStore.empty();
    correction(store, "thys", "this", 4);
    Decoder.Result before = decode("thys", store, enabledConfig(), 101);
    assertNotNull("Four exact corrections must be actionable before any rejection.",
        before.autocorrection);

    store.record_correction_rejection("thys", "this");
    store.record_correction_rejection("thys", "this");
    assertEquals(2, store.correction_rejection_count("thys", "this"));
    Decoder.Result after = decode("thys", store, enabledConfig(), 102);
    Decoder.Candidate candidate = find(after, "this");
    assertTrue("Rejections weighing twice acceptances must neutralize four accepts with two rejects.",
        candidate == null || candidate.exactCorrectionCount == 0);
    assertTrue("A fully rejected pair must not drive autocorrection.",
        after.autocorrection == null
          || !"this".equals(after.autocorrection.canonical));
  }

  @Test
  public void one_rejection_does_not_erase_stronger_evidence()
  {
    PersonalizationStore store = PersonalizationStore.empty();
    correction(store, "thys", "this", 6);
    store.record_correction_rejection("thys", "this");
    Decoder.Result after = decode("thys", store, enabledConfig(), 101);
    assertNotNull("Six accepts minus one double-weighted rejection must still leave actionable evidence.",
        after.autocorrection);
    assertEquals("this", after.autocorrection.canonical);
    assertEquals(4, after.autocorrection.exactCorrectionCount);
  }

  @Test
  public void verified_corrections_attach_context_as_bigrams()
  {
    PersonalizationStore store = PersonalizationStore.empty();
    store.record_word("good");
    store.record_selected_correction("mornign", "morning");
    assertEquals("A verified correction must record the context it was verified in.",
        1, store.bigram_count("good", "morning"));
  }

  @Test
  public void deleting_a_correction_unwinds_its_context_bigram()
  {
    PersonalizationStore store = PersonalizationStore.empty();
    store.record_word("good");
    store.record_correction("mornign", "morning");
    assertEquals(1, store.bigram_count("good", "morning"));
    store.remove_correction("mornign", "morning");
    assertEquals("Deleting the correction must not leave its prediction behind.",
        0, store.bigram_count("good", "morning"));
  }

  @Test
  public void ordinary_commits_still_create_no_bigrams()
  {
    PersonalizationStore store = PersonalizationStore.empty();
    store.record_word("good");
    store.record_word("morning");
    assertEquals(0, store.bigram_count("good", "morning"));
  }

  @Test
  public void rejection_undoes_the_context_bigram()
  {
    PersonalizationStore store = PersonalizationStore.empty();
    store.record_word("good");
    store.record_correction("mornign", "morning");
    assertEquals(1, store.bigram_count("good", "morning"));
    store.record_correction_rejection("mornign", "morning");
    assertEquals("Rejecting the correction must undo the bigram it recorded.",
        0, store.bigram_count("good", "morning"));
  }

  @Test
  public void stale_evidence_decays_while_taught_words_survive()
  {
    PersonalizationStore store = new PersonalizationStore(_prefs);
    store.record_word("good");
    store.record_correction("mornign", "morning");
    store.record_correction("mornign", "morning");
    store.record_correction("mornign", "morning");
    store.record_correction("mornign", "morning");
    store.learn_word("companion");
    long now = System.currentTimeMillis();
    store.decay_evidence(now);
    assertEquals("Establishing the checkpoint must not decay existing evidence.",
        4, store.correction_count("mornign", "morning"));

    PersonalizationStore reloaded = new PersonalizationStore(_prefs);
    reloaded.decay_evidence(now + PersonalizationStore.DECAY_PERIOD_MILLIS + 1);
    assertEquals("One period must halve correction evidence.",
        2, reloaded.correction_count("mornign", "morning"));
    assertEquals("One period must halve bigram evidence.",
        2, reloaded.bigram_count("good", "morning"));
    assertTrue("Taught words are explicit intent and never decay.",
        reloaded.is_learned("companion"));

    reloaded.decay_evidence(now + 2 * PersonalizationStore.DECAY_PERIOD_MILLIS + 2);
    PersonalizationStore twice = new PersonalizationStore(_prefs);
    assertEquals("A second period halves again.",
        1, twice.correction_count("mornign", "morning"));
    twice.decay_evidence(now + 3 * PersonalizationStore.DECAY_PERIOD_MILLIS + 3);
    PersonalizationStore thrice = new PersonalizationStore(_prefs);
    assertEquals("Evidence halved to zero must be dropped entirely.",
        0, thrice.correction_count("mornign", "morning"));
    assertTrue("Taught words survive repeated decay passes.",
        thrice.is_learned("companion"));
  }

  @Test
  public void decay_checkpoint_survives_reload_and_clear_resets_it()
  {
    PersonalizationStore store = new PersonalizationStore(_prefs);
    store.record_word("good");
    store.record_correction("mornign", "morning");
    store.record_correction("mornign", "morning");
    store.record_correction("mornign", "morning");
    store.record_correction("mornign", "morning");
    long now = System.currentTimeMillis();
    PersonalizationStore reloaded = new PersonalizationStore(_prefs);
    reloaded.decay_evidence(now + PersonalizationStore.DECAY_PERIOD_MILLIS / 2);
    assertEquals("Half a period must trigger no decay pass.",
        4, reloaded.correction_count("mornign", "morning"));
    assertTrue("The checkpoint must persist across reloads.",
        _prefs.contains(PersonalizationStore.PREF_DECAY_CHECKPOINT));
    reloaded.clear();
    assertFalse("Clear must wipe the decay checkpoint.",
        _prefs.contains(PersonalizationStore.PREF_DECAY_CHECKPOINT));
  }

  @Test
  public void rejected_pair_does_not_train_nearby_spellings()
  {
    PersonalizationStore store = PersonalizationStore.empty();
    correction(store, "gello", "hello", 4);
    store.record_correction_rejection("gello", "hello");
    store.record_correction_rejection("gello", "hello");
    Decoder.Geometry geometry = Decoder.Geometry.from(null);

    assertTrue("Two double-weighted rejections must neutralize the exact evidence.",
        store.suggest_corrections_with_counts("gello", geometry, 3).isEmpty());
    assertTrue("A neutralized pair must not keep correcting adjacent spellings through inherited evidence.",
        store.suggest_corrections_with_counts("jello", geometry, 3).isEmpty());
  }

  @Test
  public void oscillating_corrections_neutralize_each_other()
  {
    PersonalizationStore store = PersonalizationStore.empty();
    correction(store, "theri", "their", 4);
    correction(store, "their", "theri", 4);
    Decoder.Result forward = decode("theri", store, enabledConfig(), 101);
    assertNull("Equal evidence in both directions must neutralize rather than oscillate.",
        forward.autocorrection);
  }

  @Test
  public void exact_user_corrections_ignore_geometry_and_allow_two_edits()
  {
    PersonalizationStore store = PersonalizationStore.empty();
    correction(store, "thys", "this", 4);

    assertEquals("A repeated exact correction must be stored even when the substituted keys are not adjacent.",
        4, store.correction_count("thys", "this"));
    Decoder.Result distant = decode("thys", store, enabledConfig(), 101);
    assertNotNull("Four explicit thys-to-this corrections must make this actionable without relying on key distance.",
        distant.autocorrection);
    assertEquals("this", distant.autocorrection.canonical);
    assertEquals(4, distant.autocorrection.exactCorrectionCount);

    correction(store, "thxz", "this", 4);
    assertEquals("Editor-verified exact pairs may contain two bounded edits rather than only one substitution or transposition.",
        4, store.correction_count("thxz", "this"));
    Decoder.Result twoEdits = decode("thxz", store, enabledConfig(), 102);
    Decoder.Candidate candidate = find(twoEdits, "this");
    assertNotNull(candidate);
    assertNotNull("Four exact two-edit corrections must become actionable, while ordinary unlearned two-edit guesses remain disabled.",
        twoEdits.autocorrection);
    assertEquals("this", twoEdits.autocorrection.canonical);

    correction(store, "txxz", "this", 4);
    assertEquals("Three-edit rewrites remain outside the bounded exact-correction model.",
        0, store.correction_count("txxz", "this"));
    assertNull("Rejected three-edit evidence must not leak through another source's correction target.",
        find(decode("txxz", store, enabledConfig(), 103), "this"));
  }

  @Test
  public void textual_correction_bound_covers_two_edit_combinations()
  {
    assertTrue("Two substitutions are valid exact user evidence.",
        PersonalizationStore.is_plausible_correction("thxz", "this"));
    assertTrue("One substitution plus one insertion is valid exact user evidence.",
        PersonalizationStore.is_plausible_correction("thx", "this"));
    assertTrue("Two inserted letters are valid exact user evidence.",
        PersonalizationStore.is_plausible_correction("th", "this"));
    assertTrue("Two deleted letters are valid exact user evidence.",
        PersonalizationStore.is_plausible_correction("thiiss", "this"));
    assertTrue("The existing adjacent-transposition case remains one valid edit.",
        PersonalizationStore.is_plausible_correction("htis", "this"));
    assertTrue("A missing apostrophe in a common contraction is one valid editor-confirmed edit.",
        PersonalizationStore.is_plausible_correction("theyll", "they'll"));
    assertTrue("A selected contraction must be learnable even when its uncontracted spelling is also a valid word.",
        PersonalizationStore.is_plausible_correction("well", "we'll"));
    assertFalse("Three substitutions remain too broad for automatic learning.",
        PersonalizationStore.is_plausible_correction("txxz", "this"));
    assertFalse("A three-letter length difference remains too broad.",
        PersonalizationStore.is_plausible_correction("thisabc", "this"));
  }

  @Test
  public void unicode_correction_identity_survives_reload_and_lookup_folding()
  {
    _prefs.edit()
      .putStringSet(PersonalizationStore.PREF_WORDS, setOf(
            "re\u0301sume\u0301\t2", "résumé\t1"))
      .putStringSet(PersonalizationStore.PREF_BIGRAMS, setOf(
            "cafe\u0301 re\u0301sume\u0301\t3"))
      .putStringSet(PersonalizationStore.PREF_CORRECTIONS, setOf(
            "thy\u0301s\tthis\t4", "thýs\tthis\t3"))
      .commit();

    PersonalizationStore store = new PersonalizationStore(_prefs);
    assertEquals("The policy migration must remove passive Unicode word rows.",
        0, store.word_count("résumé"));
    assertEquals("The policy migration must clear historical passive bigrams.",
        0, store.bigram_count("café", "résumé"));
    assertEquals("Equivalent decomposed and precomposed correction rows must merge without inflating observations.",
        4, store.correction_count("thýs", "this"));

    Decoder.Result result = decode("thýs", store, enabledConfig(), 104);
    assertNotNull("The decoder must query exact corrections with the persisted source identity rather than its accent-folded dictionary key.",
        result.autocorrection);
    assertEquals("this", result.autocorrection.surface);
    assertEquals(4, result.autocorrection.exactCorrectionCount);
  }

  @Test
  public void exact_accent_target_remains_distinct_from_folded_literal()
  {
    PersonalizationStore store = PersonalizationStore.empty();
    correction(store, "resume", "re\u0301sume\u0301", 4);

    assertEquals("Correction storage must preserve the NFC target surface.",
        4, store.correction_count("resume", "résumé"));
    assertEquals("Dictionary lookup must retain compose-substitution folding.",
        "resume", Decoder.normalize("résumé"));

    Decoder.Result result = decode("resume", store, enabledConfig(), 105);
    assertNotNull("Four exact accent-bearing corrections must remain actionable even when source and target share a folded lookup key.",
        result.autocorrection);
    assertEquals("The correction must emit the learned target surface rather than the typed literal.",
        "résumé", result.autocorrection.surface);
    assertEquals("Scoring still uses the folded canonical key.",
        "resume", result.autocorrection.canonical);
    assertEquals("Literal presentation must remain the exact entered text.",
        "resume", result.literal.surface);

    int foldedCandidates = 0;
    for (Decoder.Candidate candidate : result.words())
      if ("resume".equals(candidate.canonical))
        foldedCandidates++;
    assertEquals("Fold-equivalent providers must remain one ranked candidate rather than duplicate strip entries.",
        1, foldedCandidates);
  }

  @Test
  public void malformed_and_duplicate_correction_rows_are_sanitized_on_reload()
  {
    _prefs.edit()
      .putStringSet(PersonalizationStore.PREF_WORDS, setOf("hello\t2"))
      .putStringSet(PersonalizationStore.PREF_CORRECTIONS, setOf(
            "gello\thello\t2",
            "gello\thello\t1",
            "broken",
            "\thello\t2",
            "gello\t\t2",
            "gello\thello",
            "gello\thello\t0",
            "gello\thello\t16",
            "gello\thello\t2\textra",
            "Gello\thello\t2",
            "wello\tjello\t5"))
      .commit();

    PersonalizationStore store = new PersonalizationStore(_prefs);
    List<PersonalizationStore.ScoredCorrection> corrections =
      store.suggest_corrections_with_counts("gello",
          Decoder.Geometry.from(null), 5);

    assertEquals("Only normalized, plausible rows with valid bounded counts may load.",
        1, corrections.size());
    assertEquals("hello", corrections.get(0).target);
    assertEquals("Duplicate persisted rows must deterministically retain the strongest valid count.",
        2, corrections.get(0).exactCount);
    assertEquals("A valid editor-verified correction row must remain usable without a separate learned-word row.",
        5, store.correction_count("wello", "jello"));
  }

  @Test
  public void correction_counts_cap_and_the_513th_pair_evicts_a_weakest_pair()
  {
    PersonalizationStore store = new PersonalizationStore(_prefs);
    correction(store, "gello", "hello", 20);
    assertEquals("A noisy typo pair must saturate instead of growing without bound.",
        15, store.correction_count("gello", "hello"));

    store.clear();
    for (int i = 0; i < 512; i++)
    {
      String suffix = alphaSuffix(i);
      correction(store, "m" + suffix, "n" + suffix, 1);
    }
    correction(store, "aaaa", "baaa", 2);

    Set<String> persisted = _prefs.getStringSet(
        PersonalizationStore.PREF_CORRECTIONS, null);
    assertNotNull(persisted);
    assertEquals("The persisted correction model must remain bounded to 512 source-target pairs.",
        512, persisted.size());
    assertEquals("A stronger new pair must survive bounded-model eviction.",
        2, store.correction_count("aaaa", "baaa"));
    assertEquals("Equal weakest pairs use deterministic lexical eviction rather than unbounded growth.",
        0, store.correction_count("matr", "natr"));
    assertEquals("Eviction must not erase unrelated pairs that precede the deterministic weakest entry.",
        1, store.correction_count("maaa", "naaa"));

    PersonalizationStore reloaded = new PersonalizationStore(_prefs);
    assertEquals("The bounded eviction result must survive reload.",
        2, reloaded.correction_count("aaaa", "baaa"));
    assertEquals(0, reloaded.correction_count("matr", "natr"));
  }

  @Test
  public void unigram_repetition_does_not_become_global_pair_evidence()
  {
    PersonalizationStore store = PersonalizationStore.empty();
    correction(store, "gello", "hello", 1);
    record(store, "hello", 5);

    assertEquals("Accepted target words continue to build independent unigram evidence.",
        6, store.word_count("hello"));
    assertEquals("Repeating the target literally must not inflate its typo-pair count.",
        1, store.correction_count("gello", "hello"));
    PersonalizationStore.ScoredCorrection exact =
      store.suggest_corrections_with_counts("gello",
          Decoder.Geometry.from(null), 3).get(0);
    assertEquals(1, exact.exactCount);
    assertTrue("Pair evidence must never be offered globally to an unrelated source.",
        store.suggest_corrections_with_counts("teh",
          Decoder.Geometry.from(null), 3).isEmpty());
  }

  @Test
  public void unlearning_removes_corrections_where_word_is_source_or_target()
  {
    PersonalizationStore store = new PersonalizationStore(_prefs);
    correction(store, "gello", "hello", 2);
    correction(store, "hello", "jello", 2);
    correction(store, "wrold", "world", 1);
    store.reset_context();
    store.record_word("greet");
    store.record_correction("gello", "hello");
    store.reset_context();
    store.record_word("hello");
    store.record_correction("gello", "jello");
    store.reset_context();
    store.record_word("planet");
    store.record_correction("wrold", "world");

    assertTrue(store.unlearn_word("HELLO"));

    PersonalizationStore reloaded = new PersonalizationStore(_prefs);
    assertEquals("Unlearning must remove pairs whose target is the selected word.",
        0, reloaded.correction_count("gello", "hello"));
    assertEquals("Unlearning must also remove pairs whose source is the selected word.",
        0, reloaded.correction_count("hello", "jello"));
    assertEquals("Unlearning must remove contextual triples where the selected word is previous, source, or target.",
        0, reloaded.contextual_correction_count("greet", "gello", "hello"));
    assertEquals(0,
        reloaded.contextual_correction_count("hello", "gello", "jello"));
    assertEquals("Unlearning one word must preserve unrelated contextual correction evidence.",
        1, reloaded.contextual_correction_count("planet", "wrold", "world"));
    assertEquals("Unlearning one word must preserve unrelated typo evidence.",
        2, reloaded.correction_count("wrold", "world"));
  }

  @Test
  public void clear_removes_all_model_keys_and_resets_context()
  {
    PersonalizationStore store = new PersonalizationStore(_prefs);
    store.learn_word("alpha");
    store.record_word("alpha");
    store.record_selected_correction("beto", "beta");
    store.set_replacement("agol", "goal");

    assertTrue(_prefs.contains(PersonalizationStore.PREF_WORDS));
    assertTrue("A correction verified in context persists that context as a bigram.",
        _prefs.contains(PersonalizationStore.PREF_BIGRAMS));
    assertTrue(_prefs.contains(PersonalizationStore.PREF_CORRECTIONS));
    assertTrue(_prefs.contains(
          PersonalizationStore.PREF_CONTEXTUAL_CORRECTIONS));
    assertTrue(_prefs.contains(PersonalizationStore.PREF_REPLACEMENTS));
    assertEquals("beta", store.previous_word());

    store.clear();

    assertFalse("Clear must remove learned words from persistent storage.",
        _prefs.contains(PersonalizationStore.PREF_WORDS));
    assertFalse("Clear must remove next-word pairs from persistent storage.",
        _prefs.contains(PersonalizationStore.PREF_BIGRAMS));
    assertFalse("Clear must remove typo pairs from persistent storage.",
        _prefs.contains(PersonalizationStore.PREF_CORRECTIONS));
    assertFalse("Clear must remove contextual correction triples from persistent storage.",
        _prefs.contains(PersonalizationStore.PREF_CONTEXTUAL_CORRECTIONS));
    assertFalse("Clear must remove explicit replacement rules from persistent storage.",
        _prefs.contains(PersonalizationStore.PREF_REPLACEMENTS));
    assertNull("Clear must reset the active in-memory context as well as persisted data.",
        store.previous_word());
    assertFalse(PersonalizationStore.has_data(_prefs));

    PersonalizationStore reloaded = new PersonalizationStore(_prefs);
    assertFalse(reloaded.is_learned("alpha"));
    assertTrue(reloaded.suggest_corrections_with_counts("beto",
          Decoder.Geometry.from(null), 3).isEmpty());
    assertNull(reloaded.previous_word());
  }

  @Test
  public void exact_pair_observations_one_through_four_raise_weight_and_rank_monotonically()
  {
    PersonalizationStore store = PersonalizationStore.empty();
    int previousScore = Integer.MAX_VALUE;
    int previousRank = Integer.MAX_VALUE;
    for (int count = 1; count <= 4; count++)
    {
      correction(store, "gello", "hello", 1);
      Decoder.Result result =
        decode("gello", store, enabledConfig(), 100 + count);
      Decoder.Candidate candidate = find(result, "hello");
      int rank = rank(result, "hello");

      assertNotNull(candidate);
      assertTrue("Every exact observation must keep or improve the target's visible rank.",
          rank >= 0 && rank <= previousRank);
      assertEquals("Exact correction metadata must expose the actual pair count.",
          count, candidate.exactCorrectionCount);
      assertEquals(0, candidate.relatedCorrectionCount);
      assertEquals("Each exact observation contributes twice the related-evidence weight through the four-event threshold.",
          count * 2, candidate.correctionWeight);
      assertTrue("Every additional exact pair observation must strictly improve the target's deterministic score.",
          candidate.totalQ8 < previousScore);
      previousScore = candidate.totalQ8;
      previousRank = rank;
    }
    assertEquals("Four exact observations must promote the correction target to the first visible rank.",
        0, previousRank);
  }

  @Test
  public void selected_corrections_build_target_without_passive_source_learning()
  {
    PersonalizationStore store = PersonalizationStore.empty();
    store.record_word("gello");

    for (int count = 1; count <= 4; count++)
    {
      correction(store, "gello", "hello", 1);
      Decoder.Result result =
        decode("gello", store, enabledConfig(), 300 + count);
      Decoder.Candidate suggestion = find(result, "hello");
      assertNotNull("Deliberate correction evidence must keep its target visible.",
          suggestion);
      assertEquals(count, suggestion.exactCorrectionCount);
      assertEquals("Ordinary source commits must never become vocabulary.",
          0, store.word_count("gello"));
      assertEquals("Each deliberate selection contributes one Adaptive target observation.",
          count, store.word_count("hello"));
    }
  }

  @Test
  public void repeated_apostrophe_preference_overrides_only_learned_spelling()
  {
    PersonalizationStore store = PersonalizationStore.empty();
    store.record_commit("im", null);
    for (int count = 1; count <= 4; count++)
    {
      store.record_selected_correction("Im", "i'm");
      Decoder.Result result =
        decode("Im", store, enabledConfig(), 400 + count);
      Decoder.Candidate suggestion = find(result, "i'm");
      assertNotNull("The chosen apostrophe spelling must remain suggested.",
          suggestion);
      assertEquals("Capitalized editor input must preserve the contraction surface.",
          "I'm", suggestion.surface);
      assertEquals("Every accepted Im to I'm correction must retain exact punctuation evidence.",
          count, suggestion.exactCorrectionCount);
      assertEquals("Only deliberate selections may contribute apostrophe correction evidence.",
          count, store.correction_count("Im", "i'm"));
    }
    Decoder.Result lowercase =
      decode("im", store, enabledConfig(), 405);
    assertNotNull("Learned lowercase im must autocorrect after the same threshold.",
        lowercase.autocorrection);
    assertEquals("First-person contractions must capitalize I independently of the typed casing.",
        "I'm", lowercase.autocorrection.surface);
    Decoder.Candidate lowercaseSuggestion = find(lowercase, "i'm");
    assertNotNull("Learned lowercase im must keep the contraction in autocomplete.",
        lowercaseSuggestion);
    assertEquals("Autocomplete must display the same capitalized first-person contraction.",
        "I'm", lowercaseSuggestion.surface);
  }


  @Test
  public void only_same_index_adjacent_sources_share_weaker_related_evidence()
  {
    PersonalizationStore store = PersonalizationStore.empty();
    correction(store, "gello", "hello", 4);
    Decoder.Geometry geometry = Decoder.Geometry.from(null);

    PersonalizationStore.ScoredCorrection exact =
      store.suggest_corrections_with_counts("gello", geometry, 3).get(0);
    PersonalizationStore.ScoredCorrection related =
      store.suggest_corrections_with_counts("jello", geometry, 3).get(0);
    assertEquals(4, exact.exactCount);
    assertEquals(0, exact.relatedCount);
    assertEquals("A same-index adjacent variant may share the learned target only as weaker related evidence.",
        0, related.exactCount);
    assertEquals(4, related.relatedCount);

    Decoder.Candidate exactCandidate = find(
        decode("gello", store, enabledConfig(), 201), "hello");
    Decoder.Candidate relatedCandidate = find(
        decode("jello", store, enabledConfig(), 202), "hello");
    assertNotNull(exactCandidate);
    assertNotNull(relatedCandidate);
    assertEquals(8, exactCandidate.correctionWeight);
    assertEquals(4, relatedCandidate.correctionWeight);
    assertTrue("Exact source evidence must outrank equally shaped related evidence.",
        exactCandidate.totalQ8 < relatedCandidate.totalQ8);

    assertTrue("A distant key at the learned index must not inherit correction evidence.",
        store.suggest_corrections_with_counts("mello", geometry, 3).isEmpty());
    assertTrue("An adjacent typo at a different character index must not inherit correction evidence.",
        store.suggest_corrections_with_counts("helko", geometry, 3).isEmpty());
    assertTrue("Related evidence requires current keyboard geometry rather than global string similarity.",
        store.suggest_corrections_with_counts("jello", null, 3).isEmpty());
  }

  @Test
  public void exact_source_recall_precedes_stronger_related_only_targets()
  {
    PersonalizationStore store = PersonalizationStore.empty();
    String[][] relatedPairs = new String[][] {
      { "jello", "hello" },
      { "dello", "fello" },
      { "rello", "tello" },
      { "cello", "vello" },
      { "gtllo", "grllo" },
      { "uello", "yello" }
    };
    for (String[] pair : relatedPairs)
      correction(store, pair[0], pair[1], 8);
    correction(store, "gello", "xello", 1);

    List<PersonalizationStore.ScoredCorrection> all =
      store.suggest_corrections_with_counts("gello",
          Decoder.Geometry.from(null), 10);
    assertEquals("The fixture must expose one exact target and six stronger related-only targets.",
        7, all.size());
    assertEquals("Any exact source observation must survive the bounded recall set ahead of even saturated related-only evidence.",
        "xello", all.get(0).target);
    assertEquals(1, all.get(0).exactCount);
    assertEquals(0, all.get(0).relatedCount);
  }

  @Test
  public void unlearning_removes_only_the_selected_adaptive_word()
  {
    PersonalizationStore store = new PersonalizationStore(_prefs);
    record(store, "morning", 2);
    record(store, "night", 1);

    assertTrue(store.unlearn_word("MORNING"));
    PersonalizationStore reloaded = new PersonalizationStore(_prefs);

    assertFalse("Unlearning is case-insensitive and must remove the selected word itself.",
        reloaded.is_learned("morning"));
    assertTrue("Unlearning one Adaptive word must preserve unrelated deliberate vocabulary.",
        reloaded.is_learned("night"));
    assertEquals("The correction-only policy never carries passive phrase evidence.",
        0, reloaded.bigram_count("good", "night"));
  }

  @Test
  public void stored_completion_pairs_are_dropped_on_load() throws Exception
  {
    SharedPreferences prefs = RuntimeEnvironment.getApplication().getSharedPreferences("stored_completion_pairs", Context.MODE_PRIVATE);
    prefs.edit().putStringSet(PersonalizationStore.PREF_CORRECTIONS,
        new java.util.HashSet<String>(java.util.Arrays.asList(
            "the\tthem\t9", "thys\tthis\t9"))).commit();

    PersonalizationStore store = new PersonalizationStore(prefs);

    assertEquals(0, store.correction_count("the", "them"));
    assertEquals(9, store.correction_count("thys", "this"));
  }

  @Test
  public void rejections_veto_a_pair_until_evidence_outweighs_them()
  {
    PersonalizationStore store = new PersonalizationStore(
        RuntimeEnvironment.getApplication().getSharedPreferences("rejections_veto_pair", Context.MODE_PRIVATE));
    assertFalse(store.is_rejected_correction("teh", "the"));

    store.record_correction_rejection("teh", "the");
    assertTrue(store.is_rejected_correction("teh", "the"));
    assertFalse("A rejection must only affect its exact pair.",
        store.is_rejected_correction("teh", "ten"));

    correction(store, "teh", "the", 3);
    assertFalse("Repeated deliberate choices must win back the pair.",
        store.is_rejected_correction("teh", "the"));
  }

  private static Decoder.Result decode(String typed, PersonalizationStore store,
      Decoder.DecoderConfig config, long generation)
  {
    Decoder.RequestKey key = new Decoder.RequestKey(
        1, generation, generation, 1, 1, 1, 1);
    Decoder.Request request = new Decoder.Request(key, typed,
        (TouchTrace.Snapshot)null, Decoder.Geometry.from(null), config);
    return new Decoder().decode(request, null, null, null, store, false);
  }

  private static Decoder.DecoderConfig enabledConfig()
  {
    return new Decoder.DecoderConfig(true, true, true, true);
  }

  private static Decoder.Candidate find(Decoder.Result result, String canonical)
  {
    for (Decoder.Candidate candidate : result.words())
      if (canonical.equals(candidate.canonical))
        return candidate;
    return null;
  }

  private static int rank(Decoder.Result result, String canonical)
  {
    Decoder.Candidate[] words = result.words();
    for (int i = 0; i < words.length; i++)
      if (canonical.equals(words[i].canonical))
        return i;
    return -1;
  }

  private static List<String> surfaces(Decoder.Result result)
  {
    List<String> out = new ArrayList<String>();
    for (Decoder.Candidate candidate : result.words())
      out.add(candidate.surface);
    return out;
  }

  private static void record(PersonalizationStore store, String word, int count)
  {
    String source = (word.startsWith("x") ? "y" : "x")
      + word.substring(1);
    for (int i = 0; i < count; i++)
    {
      store.reset_context();
      store.record_selected_correction(source, word);
    }
  }

  private static void pair(PersonalizationStore store, String first,
      String second, int count)
  {
    for (int i = 0; i < count; i++)
    {
      store.reset_context();
      store.record_word(first);
      store.record_word(second);
    }
  }

  private static void correction(PersonalizationStore store, String source,
      String target, int count)
  {
    for (int i = 0; i < count; i++)
    {
      store.reset_context();
      store.record_selected_correction(source, target);
    }
  }

  private static String alphaSuffix(int value)
  {
    char first = (char)('a' + (value / (26 * 26)) % 26);
    char second = (char)('a' + (value / 26) % 26);
    char third = (char)('a' + value % 26);
    return new String(new char[] { first, second, third });
  }

  private static Set<String> setOf(String... values)
  {
    return new HashSet<String>(Arrays.asList(values));
  }

}
