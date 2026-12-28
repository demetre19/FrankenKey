package juloo.keyboard2;

import android.annotation.SuppressLint;
import android.net.Uri;
import android.os.Build.VERSION;
import android.os.Build.VERSION_CODES;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.inputmethod.CorrectionInfo;
import android.view.inputmethod.ExtractedText;
import android.view.inputmethod.ExtractedTextRequest;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import juloo.keyboard2.suggestions.ContextRepair;
import juloo.keyboard2.suggestions.CandidateRole;
import juloo.keyboard2.suggestions.Decoder;
import juloo.keyboard2.suggestions.DomainSuggestions;
import juloo.keyboard2.suggestions.EditorContext;
import juloo.keyboard2.suggestions.PersonalizationStore;
import juloo.keyboard2.suggestions.SharedDecoder;
import juloo.keyboard2.suggestions.SuggestionAcceptor;
import juloo.keyboard2.snippets.SnippetInserter;

public final class KeyEventHandler
  implements Config.IKeyEventHandler,
             ClipboardHistoryService.ClipboardPasteCallback,
             CurrentlyTypedWord.Callback
{
  IReceiver _recv;
  Autocapitalisation _autocap;
  SharedDecoder _decoder;
  Config _config;
  long _decoder_session = 0;
  Decoder.RequestKey _current_request_key = null;
  CurrentlyTypedWord _typedword;
  /** State of the system modifiers. It is updated whether a modifier is down
      or up and a corresponding key event is sent. */
  Pointers.Modifiers _mods;
  /** Consistent with [_mods]. This is a mutable state rather than computed
      from [_mods] to ensure that the meta state is correct while up and down
      events are sent for the modifier keys. */
  int _meta_state = 0;
  /** Whether to force sending arrow keys to move the cursor when
      [setSelection] could be used instead. */
  boolean _move_cursor_force_fallback = false;
  /** Whether pressing space should automatically commit a correction. */
  boolean _autocorrect_enabled = false;
  private PendingReplacement _pending_replacement = null;
  private ManualCorrection _manual_correction = null;
  /** The applied correction the user last started deleting. Unlike
      [_manual_correction] it survives the word being deleted entirely. */
  private AppliedCorrection _reverted_correction = null;
  private final ArrayDeque<AppliedCorrection> _applied_corrections =
      new ArrayDeque<AppliedCorrection>();
  /** Recent words exactly as the user typed them, for [check_context].
      Corrected, picked and hand-edited words are left out. */
  private final ArrayDeque<TypedWord> _typed_words =
      new ArrayDeque<TypedWord>();
  private boolean _skip_next_word_learning = false;
  private boolean _preserve_manual_correction_transition = false;
  private PendingAutocorrectBoundary _pending_autocorrect_boundary = null;
  private final ArrayDeque<LatentAutocorrectBoundary>
    _latent_autocorrect_boundaries =
      new ArrayDeque<LatentAutocorrectBoundary>();
  private boolean _preserve_autocorrect_boundary_transition = false;
  private DeleteSelection _delete_selection = null;
  private final SuggestionAcceptor _suggestion_acceptor =
    new SuggestionAcceptor();
  /** Ordered backspace hooks. Consulted for discrete presses and held-key
      repeats; empty by default so behavior is unchanged. */
  private final List<BackspaceHook> _backspace_hooks =
    new ArrayList<BackspaceHook>();
  /** Ordered space-bar swipe hooks exposed to [Pointers] through
      [space_gesture_hooks]; empty by default. */
  private final List<Pointers.SpaceGestureHook> _space_gesture_hooks =
    new ArrayList<Pointers.SpaceGestureHook>();
  private static final long BACKSPACE_FALLBACK_DELAY_MS = 24;
  /** Incremented to invalidate a posted delayed DEL fallback; see
      [schedule_backspace_fallback]. */
  private long _backspace_fallback_generation = 0;
  private static final int DELETE_WORDS_CONTEXT_LIMIT = 4096;
  /** Text [send_text] is about to insert, while the word tracker reacts. */
  private String _text_being_inserted = null;
  /** Cursor just after a suggestion's automatic space, or -1. */
  private int _suggestion_space_cursor = -1;
  private static final int DELETE_WORDS_CURSOR_LOCAL = -1;
  private static final int DELETE_WORDS_TRACKED_TERMINAL = -2;
  private static final int SELECT_WORDS_BEFORE_SENTENCES = 3;
  private static final int PENDING_BOUNDARY_FOLLOWING_CODEPOINTS = 8;
  private static final int MAX_LATENT_AUTOCORRECT_BOUNDARIES = 48;
  private static final int MAX_TRACKED_APPLIED_CORRECTIONS = 8;
  private static final int MAX_TRACKED_TYPED_WORDS = 8;
  private static final int MAX_LATE_CORRECTION_SENTENCES = 3;
  private static final int MAX_LATE_CORRECTION_UTF16 = 768;

  private static final class DeleteSelection
  {
    final String textBeforeCursor;
    final int cursor;
    int steps;

    DeleteSelection(String textBeforeCursor_, int cursor_)
    {
      textBeforeCursor = textBeforeCursor_;
      cursor = cursor_;
      steps = 0;
    }
  }

  private static final class PendingAutocorrectBoundary
  {
    final long sessionEpoch;
    final Decoder.RequestKey key;
    final SharedDecoder.CommitToken literalToken;
    final String source;
    final String separator;
    final InputConnection connection;
    final int cursor;
    final int correctionOffset;
    final boolean mayLearnSourceOnUndo;

    PendingAutocorrectBoundary(long session_epoch_, Decoder.RequestKey key_,
        SharedDecoder.CommitToken literal_token_, String source_,
        String separator_, InputConnection connection_, int cursor_,
        int correction_offset_, boolean may_learn_source_on_undo_)
    {
      sessionEpoch = session_epoch_;
      key = key_;
      literalToken = literal_token_;
      source = source_;
      separator = separator_;
      connection = connection_;
      cursor = cursor_;
      correctionOffset = correction_offset_;
      mayLearnSourceOnUndo = may_learn_source_on_undo_;
    }
  }

  private static final class LatentAutocorrectBoundary
  {
    final PendingAutocorrectBoundary pending;
    int wordStart;
    int wordEnd;

    LatentAutocorrectBoundary(PendingAutocorrectBoundary pending_,
        int word_start_, int word_end_)
    {
      pending = pending_;
      wordStart = word_start_;
      wordEnd = word_end_;
    }
  }

  private static final class PendingReplacement
  {
    final SharedDecoder.CommitToken token;
    final SharedDecoder.CommitToken undoToken;
    final String source;
    final String target;
    final String separator;
    final InputConnection connection;
    final int cursor;
    final long typedWordRevision;
    final boolean learnSourceOnUndo;

    PendingReplacement(SharedDecoder.CommitToken token_,
        SharedDecoder.CommitToken undo_token_, String source_,
        String target_, String separator_, InputConnection connection_,
        int cursor_, long typed_word_revision_, boolean learn_source_on_undo_)
    {
      token = token_;
      undoToken = undo_token_;
      source = source_;
      target = target_;
      separator = separator_;
      connection = connection_;
      cursor = cursor_;
      typedWordRevision = typed_word_revision_;
      learnSourceOnUndo = learn_source_on_undo_;
    }
  }

  private static final class ManualCorrection
  {
    final String source;
    final InputConnection connection;
    final int boundaryStart;

    ManualCorrection(String source_, InputConnection connection_,
        int boundary_start_)
    {
      source = source_;
      connection = connection_;
      boundaryStart = boundary_start_;
    }
  }

  /** A word autocorrect itself wrote into the editor. A correction whose
      "source" is one of these surfaces was never typed by the user, so
      committing the edit must not be recorded as (surface -> new word)
      correction evidence — that would teach the misspelling it replaced. */
  private static final class AppliedCorrection
  {
    final String literal;
    final String surface;
    final InputConnection connection;
    int boundaryStart;

    AppliedCorrection(String literal_, String surface_,
        InputConnection connection_, int boundary_start_)
    {
      literal = literal_;
      surface = surface_;
      connection = connection_;
      boundaryStart = boundary_start_;
    }
  }

  private static final class TypedWord
  {
    final String word;
    final InputConnection connection;
    int start;

    TypedWord(String word_, InputConnection connection_, int start_)
    {
      word = word_;
      connection = connection_;
      start = start_;
    }
  }

  private static final class EditorWord
  {
    final String word;
    final int boundaryStart;
    final boolean hasSelection;

    EditorWord(String word_, int boundary_start_, boolean has_selection_)
    {
      word = word_;
      boundaryStart = boundary_start_;
      hasSelection = has_selection_;
    }
  }

  public KeyEventHandler(IReceiver recv, SharedDecoder decoder)
  {
    _recv = recv;
    Handler handler = recv.getHandler();
    _autocap = new Autocapitalisation(handler,
        this.new Autocapitalisation_callback());
    _mods = Pointers.Modifiers.EMPTY;
    _decoder = decoder;
    _typedword = new CurrentlyTypedWord(handler, this);
    SuggestionAcceptor.Action enter = new SuggestionAcceptor.Action()
      {
        @Override public void on_candidate(Decoder.RequestKey ticket,
            String text)
        {
          suggestion_entered(ticket, text);
        }
      };
    _suggestion_acceptor.register(CandidateRole.WORD, enter);
    _suggestion_acceptor.register(CandidateRole.ENTERED_TEXT, enter);
    _suggestion_acceptor.register(CandidateRole.NEXT_WORD, enter);
    _suggestion_acceptor.register(CandidateRole.EMOJI, enter);
    SuggestionAcceptor.Action learn = new SuggestionAcceptor.Action()
      {
        @Override public void on_candidate(Decoder.RequestKey ticket,
            String text)
        {
          suggestion_swiped_up(ticket, text);
        }
      };
    _suggestion_acceptor.register(CandidateRole.LEARN_ACTION, learn);
    _suggestion_acceptor.register(CandidateRole.LEARN_ACTION, learn);
    _suggestion_acceptor.register(CandidateRole.UNLEARN_ACTION, learn);
    SuggestionAcceptor.Action domain = new SuggestionAcceptor.Action()
      {
        @Override public void on_candidate(Decoder.RequestKey ticket,
            String text)
        {
          domain_suggestion_entered(ticket, text);
        }
      };
    _suggestion_acceptor.register(CandidateRole.EMAIL_DOMAIN, domain);
  }

  /**
   * One entry point for every candidate strip action. Dispatches by
   * [CandidateRole] through the acceptor's registration map.
   */
  @Override
  public void candidate_accepted(Decoder.RequestKey ticket,
      CandidateRole role, String text)
  {
    _suggestion_acceptor.accept(ticket, role, text);
  }

  @Override
  public void candidate_long_pressed(Decoder.RequestKey ticket,
      CandidateRole role, String text)
  {
    _suggestion_acceptor.long_pressed(ticket, role, text);
  }

  /** Exposed so lanes can register actions for new candidate roles. */
  public SuggestionAcceptor suggestion_acceptor()
  {
    return _suggestion_acceptor;
  }

  /** Register an ordered backspace hook; first handled result wins. */
  public void register_backspace_hook(BackspaceHook hook)
  {
    if (hook == null)
      throw new IllegalArgumentException("hook must not be null");
    _backspace_hooks.add(hook);
  }

  /** Register an ordered space-bar swipe hook consumed by [Pointers]. */
  public void register_space_gesture_hook(Pointers.SpaceGestureHook hook)
  {
    if (hook == null)
      throw new IllegalArgumentException("hook must not be null");
    _space_gesture_hooks.add(hook);
  }

  @Override
  public List<Pointers.SpaceGestureHook> space_gesture_hooks()
  {
    return _space_gesture_hooks;
  }

  @Override
  public EditorContext editor_context()
  {
    return capture_editor_context();
  }

  /** Snapshot the editor the next request runs against. Main thread only. */
  EditorContext capture_editor_context()
  {
    EditorInfo info = _recv.getCurrentInputEditorInfo();
    InputConnection conn = _recv.getCurrentInputConnection();
    Locale locale = null;
    if (_config != null && _config.device_locales != null
        && _config.device_locales.default_ != null)
      locale = Locale.forLanguageTag(_config.device_locales.default_.lang_tag);
    EditorContext context = EditorContext.capture(info, conn, locale);
    return _text_being_inserted == null ? context
      : context.with_inserted(_text_being_inserted);
  }

  void update_editor_context()
  {
    _decoder.update_editor_context(capture_editor_context());
  }

  /** Run the ordered backspace hooks; true when one consumed the press. */
  boolean consult_backspace_hooks(boolean isRepeat)
  {
    if (_backspace_hooks.isEmpty())
      return false;
    EditorContext ctx = capture_editor_context();
    for (BackspaceHook hook : _backspace_hooks)
      if (hook.on_backspace(ctx, isRepeat))
        return true;
    return false;
  }

  /**
   * Ordered hook consulted for each backspace key event. [isRepeat] is true
   * for held-key repeats and false for the discrete press. Returning true
   * consumes the event: no character is deleted. Registered via
   * [register_backspace_hook].
   */
  public static interface BackspaceHook
  {
    public boolean on_backspace(EditorContext ctx, boolean isRepeat);
  }

  /** Editing just started. */
  public void started(Config conf, long decoder_session)
  {
    cancel_pending_backspace_fallback();
    _config = conf;
    _decoder_session = decoder_session;
    _current_request_key = null;
    _pending_replacement = null;
    _manual_correction = null;
    _reverted_correction = null;
    _skip_next_word_learning = false;
    _preserve_manual_correction_transition = false;
    _pending_autocorrect_boundary = null;
    _latent_autocorrect_boundaries.clear();
    _typed_words.clear();
    _preserve_autocorrect_boundary_transition = false;
    InputConnection ic = _recv.getCurrentInputConnection();
    _autocap.started(conf, ic);
    _typedword.started(conf, ic);
    _move_cursor_force_fallback =
      conf.editor_config.should_move_cursor_force_fallback;
    _autocorrect_enabled = conf.autocorrect_enabled;
    _delete_selection = null;
  }

  public void finished()
  {
    cancel_pending_backspace_fallback();
    commit_pending_replacement();
    commit_latent_boundaries();
    _manual_correction = null;
    _reverted_correction = null;
    _skip_next_word_learning = false;
    _delete_selection = null;
    _autocap.finished();
    _typedword.finished();
    if (_decoder_session != 0)
      _decoder.finish_session(_decoder_session);
    _decoder_session = 0;
    _current_request_key = null;
  }

  private boolean pending_autocorrect_boundary_matches_editor(
      PendingAutocorrectBoundary boundary)
  {
    return pending_autocorrect_boundary_matches_editor(boundary, "");
  }

  private boolean pending_autocorrect_boundary_matches_editor(
      PendingAutocorrectBoundary boundary, String following)
  {
    if (boundary == null || following == null || boundary.cursor < 0
        || boundary.connection != _recv.getCurrentInputConnection())
      return false;
    ExtractedText actual = get_cursor_pos(boundary.connection);
    int expected_cursor = boundary.cursor + following.length();
    if (actual == null || actual.selectionStart != expected_cursor
        || actual.selectionEnd != expected_cursor)
      return false;
    String expected = boundary.source + boundary.separator + following;
    CharSequence suffix = boundary.connection.getTextBeforeCursor(
        expected.length(), 0);
    return suffix != null && expected.contentEquals(suffix);
  }

  private boolean pending_autocorrect_boundary_follows_current_word(
      PendingAutocorrectBoundary boundary,
      CurrentlyTypedWord.Snapshot snapshot)
  {
    return snapshot != null && snapshot.word.length() > 0
      && snapshot.word.codePointCount(0, snapshot.word.length())
        <= PENDING_BOUNDARY_FOLLOWING_CODEPOINTS
      && !snapshot.hasSelection && snapshot.cursorRelative == 0
      && snapshot.completeness
        != CurrentlyTypedWord.WordCompleteness.INCOMPLETE
      && pending_autocorrect_boundary_matches_editor(boundary, snapshot.word);
  }
  private boolean pending_autocorrect_boundary_matches_first_following_char(
      PendingAutocorrectBoundary boundary, int newSelStart, int newSelEnd)
  {
    if (boundary == null || newSelStart != newSelEnd
        || newSelStart <= boundary.cursor
        || newSelStart - boundary.cursor > 2)
      return false;
    int followingLength = newSelStart - boundary.cursor;
    CharSequence following = boundary.connection.getTextBeforeCursor(
        followingLength, 0);
    if (following == null
        || following.toString().codePointCount(0, following.length()) != 1)
      return false;
    int codePoint = Character.codePointAt(following, 0);
    return CurrentlyTypedWord.is_word_char(codePoint)
      && pending_autocorrect_boundary_matches_editor(
          boundary, following.toString());
  }
  private boolean pending_autocorrect_boundary_can_follow_typed_text(
      String text)
  {
    if (text == null || text.codePointCount(0, text.length()) != 1
        || !CurrentlyTypedWord.is_word_char(text.codePointAt(0)))
      return false;
    CurrentlyTypedWord.Snapshot snapshot = _typedword.snapshot();
    return snapshot != null && !snapshot.hasSelection
      && snapshot.cursorRelative == 0
      && snapshot.completeness
        != CurrentlyTypedWord.WordCompleteness.INCOMPLETE
      && snapshot.word.codePointCount(0, snapshot.word.length())
        < PENDING_BOUNDARY_FOLLOWING_CODEPOINTS
      && pending_autocorrect_boundary_matches_editor(
          _pending_autocorrect_boundary, snapshot.word);
  }

  private boolean is_preserved_autocorrect_boundary_transition(
      CurrentlyTypedWord.Snapshot snapshot)
  {
    if (!_preserve_autocorrect_boundary_transition
        || _pending_autocorrect_boundary == null || snapshot == null
        || snapshot.hasSelection || snapshot.cursorRelative != 0
        || snapshot.completeness
          == CurrentlyTypedWord.WordCompleteness.INCOMPLETE)
      return false;
    int codePoints = snapshot.word.codePointCount(0, snapshot.word.length());
    if (codePoints == 0
        || codePoints > PENDING_BOUNDARY_FOLLOWING_CODEPOINTS)
      return false;
    for (int i = 0; i < snapshot.word.length();)
    {
      int codePoint = snapshot.word.codePointAt(i);
      if (!CurrentlyTypedWord.is_word_char(codePoint))
        return false;
      i += Character.charCount(codePoint);
    }
    return true;
  }



  /** Selection has been updated. */
  public void selection_updated(int oldSelStart, int newSelStart, int newSelEnd)
  {
    cancel_pending_backspace_fallback();
    PendingAutocorrectBoundary boundary = _pending_autocorrect_boundary;
    if (boundary != null)
    {
      boolean exact_boundary = boundary.connection
        == _recv.getCurrentInputConnection()
        && boundary.cursor >= 0
        && newSelStart == newSelEnd
        && newSelStart == boundary.cursor;
      boolean live_boundary =
        pending_autocorrect_boundary_matches_editor(boundary);
      boolean following_boundary =
        pending_autocorrect_boundary_follows_current_word(
            boundary, _typedword.snapshot())
        || pending_autocorrect_boundary_matches_first_following_char(
            boundary, newSelStart, newSelEnd);
      if (live_boundary || following_boundary)
        return;
      if (!exact_boundary)
        commit_pending_autocorrect_boundary();
    }

    PendingReplacement replacement = _pending_replacement;
    if (replacement != null
        && (replacement.cursor < 0 || newSelStart != newSelEnd
          || newSelStart != replacement.cursor))
    {
      int replacement_start = replacement.cursor
        - replacement.target.length() - replacement.separator.length();
      int selection_start = Math.min(newSelStart, newSelEnd);
      int selection_end = Math.max(newSelStart, newSelEnd);
      boolean moved_into_replacement = replacement.cursor >= 0
        && oldSelStart == replacement.cursor
        && selection_start >= replacement_start
        && selection_end <= replacement.cursor
        && selection_end >= replacement_start;
      if (moved_into_replacement
          || !pending_replacement_matches_editor(replacement))
        commit_pending_replacement();
    }

    if (newSelStart != newSelEnd)
    {
      InputConnection conn = _recv.getCurrentInputConnection();
      EditorWord selected = editor_word(conn);
      if (_manual_correction != null
          && (selected == null || conn != _manual_correction.connection
            || selected.boundaryStart != _manual_correction.boundaryStart))
        _manual_correction = null;
      capture_manual_correction_source();
    }

    _autocap.selection_updated(oldSelStart, newSelStart);
    _typedword.selection_updated(oldSelStart, newSelStart, newSelEnd);

    if (_manual_correction != null && newSelStart == newSelEnd)
    {
      EditorWord current = editor_word(_manual_correction.connection);
      if (current == null || current.hasSelection
          || current.boundaryStart != _manual_correction.boundaryStart)
        _manual_correction = null;
    }
  }

  /** A key is being pressed. There will not necessarily be a corresponding
      [key_up] event. */
  @Override
  public void key_down(KeyValue key, boolean isSwipe)
  {
    if (key == null)
      return;
    if (!is_backspace_action(key))
    {
      cancel_pending_backspace_fallback();
      commit_pending_candidate_replacement();
    }
    // Stop auto capitalisation when pressing some keys
    switch (key.getKind())
    {
      case Modifier:
        switch (key.getModifier())
        {
          case SHIFT:
            _autocap.manual_shift_toggled();
            break;
          case CTRL:
          case ALT:
          case META:
            _autocap.stop();
            break;
        }
        break;
      case Compose_pending:
        _autocap.stop();
        break;
      case Slider:
        // Don't wait for the next key_up and move the cursor right away. This
        // is called after the trigger distance have been travelled.
        handle_slider(key.getSlider(), key.getSliderRepeat(), true);
        break;
      default: break;
    }
  }

  /** A key has been released. */
  @Override
  public void key_up(KeyValue key, Pointers.Modifiers mods, TouchTrace.Entry touch)
  {
    key_up(key, mods, touch, false);
  }

  void key_up(KeyValue key, Pointers.Modifiers mods, TouchTrace.Entry touch,
      boolean isRepeat)
  {
    if (key == null)
      return;
    if (!is_backspace_action(key))
      commit_pending_candidate_replacement();
    Pointers.Modifiers old_mods = _mods;
    if (is_shift_enter(key, mods))
    {
      // Do not expose the held Shift state while committing the literal line
      // break: some message editors interpret Shift+newline as Send.
      update_meta_state(Pointers.Modifiers.EMPTY);
      handle_word_separator("\n");
      update_meta_state(old_mods);
      return;
    }
    update_meta_state(mods);
    switch (key.getKind())
    {
      case Char:
        char c = key.getChar();
        if (is_autocorrect_separator(c))
          handle_word_separator(String.valueOf(c));
        else
          send_text(String.valueOf(c), touch);
        break;
      case String: send_text(key.getString(), null); break;
      case Event:
        clear_manual_correction();
        _recv.handle_event_key(key.getEvent());
        break;
      case Keyevent:
        if (key.getKeyevent() == KeyEvent.KEYCODE_ENTER)
          handle_enter(mods);
        else
        {
          clear_manual_correction();
          send_key_down_up(key.getKeyevent());
        }
        break;
      case Modifier: break;
      case Editing: handle_editing_key(key.getEditing(), isRepeat); break;
      case Compose_pending:
        clear_manual_correction();
        _recv.set_compose_pending(true);
        break;
      case Slider: handle_slider(key.getSlider(), key.getSliderRepeat(), false); break;
      case Macro:
        clear_manual_correction();
        evaluate_macro(key.getMacro());
        break;
      case Stateful: handle_stateful(key.getStateful()); break;
    }
    update_meta_state(old_mods);
  }

  private static boolean is_shift_enter(KeyValue key,
      Pointers.Modifiers mods)
  {
    return key.getKind() == KeyValue.Kind.Keyevent
      && key.getKeyevent() == KeyEvent.KEYCODE_ENTER
      && mods.has(KeyValue.Modifier.SHIFT)
      && !has_command_modifier(mods);
  }

  private static boolean has_command_modifier(Pointers.Modifiers mods)
  {
    return mods.has(KeyValue.Modifier.CTRL)
      || mods.has(KeyValue.Modifier.ALT)
      || mods.has(KeyValue.Modifier.META);
  }

  private void handle_enter(Pointers.Modifiers mods)
  {
    clear_manual_correction();
    _reverted_correction = null;
    InputConnection conn = _recv.getCurrentInputConnection();
    if (!has_command_modifier(mods) && _config != null
        && _config.editor_config.has_editor_action && conn != null
        && conn.performEditorAction(_config.editor_config.actionId))
      return;
    send_key_down_up(KeyEvent.KEYCODE_ENTER);
  }

  @Override
  public void key_hold(KeyValue key, Pointers.Modifiers mods, int holdCount)
  {
    key_up(key, mods, null, true);
  }

  @Override
  public void key_cancel(KeyValue key, Pointers.Modifiers mods)
  {
    if (is_backward_words_slider(key))
      cancel_delete_words_selection();
  }

  private boolean is_backspace_action(KeyValue key)
  {
    return key != null && key.getKind() == KeyValue.Kind.Editing
      && key.getEditing() == KeyValue.Editing.BACKSPACE;
  }

  @Override
  public void mods_changed(Pointers.Modifiers mods)
  {
    update_meta_state(mods);
  }

  @Override
  public void suggestion_entered(Decoder.RequestKey key, String text)
  {
    cancel_pending_backspace_fallback();
    commit_pending_replacement();
    if (!_decoder.is_current(key))
      return;
    CurrentlyTypedWord.Snapshot snapshot = _typedword.snapshot();
    /* Picking a suggestion only advances context. Words and corrections are
       saved exclusively from the review dialog and the settings screen. */
    boolean should_record = should_use_personalization();
    AppliedCorrection reverted = take_reverted_correction(snapshot, text);
    SharedDecoder.CommitToken token = should_record
      ? _decoder.prepare_commit(_decoder_session, key, text, null)
      : null;
    SharedDecoder.CommitToken undo_token =
      should_record && !text.equals(snapshot.word)
      ? _decoder.prepare_commit(_decoder_session, key, snapshot.word, null)
      : null;
    reject_reverted_correction(reverted, should_record);
    if (!commit_correction(text, " ", false))
      return;
    if (text.equals(snapshot.word))
      commit_prepared(token);
    else
      stage_pending_replacement(token, undo_token, snapshot.word, text, " ",
          false);
    note_suggestion_space();
    check_context();
  }

  /** Remember the space a suggestion added, so a habitual space press right
      after it is not read as a double space (". "). */
  private void note_suggestion_space()
  {
    _suggestion_space_cursor = plain_cursor();
  }

  /** True once, when the cursor still follows a suggestion's own space. */
  private boolean take_suggestion_space()
  {
    int cursor = _suggestion_space_cursor;
    _suggestion_space_cursor = -1;
    return cursor >= 0 && cursor == plain_cursor()
      && has_plain_space_before_cursor();
  }

  /** Cursor offset, or -1 with a selection or an unreadable editor. */
  private int plain_cursor()
  {
    InputConnection conn = _recv.getCurrentInputConnection();
    ExtractedText et = conn == null ? null : get_cursor_pos(conn);
    return et != null && et.selectionStart == et.selectionEnd
      ? et.selectionStart : -1;
  }

  /**
   * Commit a [DomainSuggestions] domain candidate: replace the whole
   * "@" plus partial-suffix span with the chosen domain and a separator, in
   * one editor transaction. The typed-word model ends at "@" and "." so the
   * suffix span is re-derived from the editor text — never from
   * [_typedword] — which keeps "bob@gmail.c" -> "bob@gmail.com" instead of
   * appending after the last label. No personalization tokens are prepared:
   * a provider domain must never enter the learned-words store.
   */
  void domain_suggestion_entered(Decoder.RequestKey key, String text)
  {
    cancel_pending_backspace_fallback();
    commit_pending_replacement();
    if (!_decoder.is_current(key))
      return;
    InputConnection conn = _recv.getCurrentInputConnection();
    if (conn == null)
      return;
    CharSequence before = conn.getTextBeforeCursor(
        DomainSuggestions.MAX_SCAN + 1, 0);
    int span_start = DomainSuggestions.domain_span_start(before);
    if (span_start < 0)
      return;
    int remove = before.length() - span_start;
    String replacement = text + " ";
    boolean termux_raw_events = uses_termux_raw_events();
    if (!termux_raw_events
        && _typedword.snapshot().completeness
          == CurrentlyTypedWord.WordCompleteness.INCOMPLETE)
      return;
    if (!termux_raw_events && tracked_word_mismatches_editor(_typedword.get()))
    {
      _typedword.refresh_current_word();
      return;
    }
    boolean replaced = termux_raw_events
      ? _typedword.cursor_relative() == 0
        && replace_termux_suffix(
            before.subSequence(span_start, before.length()).toString(),
            replacement)
      : replace_surrounding_text(conn, remove, 0, replacement);
    if (!replaced)
      return;
    _autocap.text_replaced(remove, replacement);
    _typedword.typed(" ");
  }

  /** Domain pill tapped while composing an email address: append the
      domain (or replace the partial domain after '@') — no decoder
      request needed. */
  @Override
  public void email_suggestion_entered(String text)
  {
    cancel_pending_backspace_fallback();
    commit_pending_replacement();
    commit_correction(text, " ", false);
  }

  @Override
  public void suggestion_swiped_up(Decoder.RequestKey key, String text)
  {
    commit_pending_replacement();
    clear_manual_correction();
    /* Learn the word the user actually typed (current snapshot), not the
       swiped candidate surface — a stale request key paired with a newer
       typed word was teaching the wrong literal. */
    Decoder.RequestKey current = _decoder.current_key();
    if (current != null && _decoder.is_current(current))
      toggle_learned_word(current, _typedword.get());
  }

  @Override
  public void keyboard_swiped_up()
  {
    commit_pending_replacement();
    clear_manual_correction();
    confirm_learn_current_word();
  }

  @Override
  public void keyboard_swiped_down()
  {
    commit_pending_replacement();
    clear_manual_correction();
    unlearn_current_word();
  }

  /**
   * Long right swipe: commit the decoder's autocorrection, else its top
   * suggestion, followed by a space, through the same path as tapping a
   * suggestion. Without a typed word or a ready result, act as the space bar
   * so the separator autocorrect path still applies. Never waits on decoding.
   */
  @Override
  public void keyboard_swiped_right()
  {
    cancel_pending_backspace_fallback();
    commit_pending_replacement();
    Decoder.RequestKey key = _decoder.current_key();
    CurrentlyTypedWord.Snapshot swipe_snapshot = _typedword.snapshot();
    String accepted = right_swipe_accept_text(key);
    if (accepted != null && swipe_snapshot.word.length() == 0)
    {
      /* Boundary accept (next-word): bypass suggestion_entered — a stale
         key fails is_current() silently. Direct, deduped commit. */
      if (commit_boundary_prediction(accepted))
        return;
    }
    if (accepted != null)
    {
      suggestion_entered(key, accepted);
      return;
    }
    key_up(KeyValue.getKeyByName("space"), _mods, null);
  }

  String right_swipe_accept_text(Decoder.RequestKey key)
  {
    CurrentlyTypedWord.Snapshot snapshot = _typedword.snapshot();
    if (key == null || snapshot.completeness
          == CurrentlyTypedWord.WordCompleteness.INCOMPLETE)
      return null;
    Decoder.Result result = _decoder.current_result(key);
    if (result == null)
      return null;
    /* Empty boundary: right-swipe accepts the top next-word prediction. */
    if (snapshot.word.length() == 0)
    {
      Decoder.Candidate[] boundary_words = result.words();
      return boundary_words.length > 0
          && boundary_words[0].role == Decoder.Role.NEXT_WORD
        ? boundary_words[0].surface : null;
    }
    if (result.autocorrection != null)
      return result.autocorrection.surface;
    Decoder.Candidate[] words = result.words();
    if (words.length == 0 || words[0].role == Decoder.Role.NEXT_WORD)
      return null;
    // A valid or learned word that autocorrect kept stays as typed; only its
    // dictionary shortcut (cant -> can't) may replace it.
    boolean literalValid = result.literal != null
      && (result.literal.recognized || result.literal.learned);
    if (literalValid
        && (words[0].sourceMask & Decoder.SOURCE_WHITELIST) == 0)
      return snapshot.word;
    return words[0].surface;
  }


  /** Commit a boundary next-word prediction directly, deduping the
      separator: editor already ending in " " gets "word ", otherwise
      " word ". Bypasses suggestion_entered/commit_correction so a stale
      key can never mangle the insert. */
  private boolean commit_boundary_prediction(String word)
  {
    InputConnection conn = _recv.getCurrentInputConnection();
    if (conn == null)
      return false;
    CharSequence before = conn.getTextBeforeCursor(1, 0);
    String insertion = (before != null && " ".contentEquals(before))
      ? word + " " : " " + word + " ";
    if (!conn.commitText(insertion, 1))
      return false;
    _typedword.typed(insertion, null);
    note_suggestion_space();
    return true;
  }

  void confirm_learn_current_word()
  {
    confirm_learn_word(_decoder.current_key(), _typedword.get());
  }

  void unlearn_current_word()
  {
    confirm_unlearn_word(_decoder.current_key(), _typedword.get());
  }

  boolean can_change_learning(String word)
  {
    return should_use_personalization()
      && can_explicitly_teach(word);
  }

  boolean can_explicitly_teach(String word)
  {
    return _config != null
      && _decoder_session != 0
      && _config.suggestions_enabled
      && _config.editor_config.should_use_typing_assistance
      && _config.editor_config.should_allow_explicit_teaching
      && PersonalizationStore.is_learnable(word);
  }

  void confirm_learn_word(final Decoder.RequestKey key, final String word)
  {
    if (key == null || !_decoder.is_current(key)
        || !can_explicitly_teach(word))
      return;
    final long session = _decoder_session;
    _recv.review_unknown_word(word,
        () -> learn_word_now(session, key, word),
        () -> set_replacement_now(session, key, word, ""));
  }

  void review_repeated_unknown_word(final long session, final String word)
  {
    if (_decoder_session != session || !should_use_personalization()
        || !can_explicitly_teach(word))
      return;
    // The third repeated unknown commit must ask: keep the word, delegate to
    // the best recognized suggestion, or install an exact replacement. The
    // actions use the session-scoped *_now paths because the dialog takes
    // focus and the request key is stale by the time the user taps.
    _recv.review_unknown_word(word,
        () -> learn_word_now(session, null, word),
        () -> set_replacement_now(session, null, word, ""));
  }

  void learn_word(Decoder.RequestKey key, String word)
  {
    if (key == null || !_decoder.is_current(key)
        || !can_explicitly_teach(word))
      return;
    learn_word_now(_decoder_session, key, word);
  }

  /** Learn a word after the user confirmed in the review dialog. Unlike
      learn_word() this does not require the request key to still be
      current: the dialog takes focus, so by the time the user taps a
      button the key has usually advanced. The session epoch is the
      meaningful guard. */
  void learn_word_now(long session, Decoder.RequestKey key, String word)
  {
    if (_decoder_session != session || !can_explicitly_teach(word))
      return;
    if (should_use_personalization())
      _decoder.learn_word(session, word);
    else if (key != null)
      _recv.confirm_teach_word(key, word);
  }

  /** Same contract as learn_word_now for the replacement ("best match")
      button: session-scoped, no is_current requirement. */
  void set_replacement_now(long session, Decoder.RequestKey key,
      String source, String target)
  {
    if (_decoder_session != session || !can_explicitly_teach(source))
      return;
    if (should_use_personalization())
      _decoder.set_replacement(session, source, target);
    else
      _recv.explicitly_set_replacement(source, target);
  }

  void set_replacement(Decoder.RequestKey key, String source, String target)
  {
    if (key == null || !_decoder.is_current(key)
        || !can_explicitly_teach(source))
      return;
    if (should_use_personalization())
      _decoder.set_replacement(_decoder_session, source, target);
    else
      _recv.explicitly_set_replacement(source, target);
  }

  void confirm_unlearn_word(final Decoder.RequestKey key, final String word)
  {
    if (key == null || !_decoder.is_current(key) || !can_change_learning(word))
      return;
    final long session = _decoder_session;
    _recv.confirm_unlearn_word(word,
        () -> _decoder.unlearn_word(session, key, word));
  }

  void toggle_learned_word(Decoder.RequestKey key, String word)
  {
    if (key == null || !_decoder.is_current(key)
        || !can_explicitly_teach(word))
      return;
    Decoder.Result result = _decoder.current_result(key);
    boolean learned = false;
    if (result != null)
      for (Decoder.Candidate candidate : result.words())
        if (candidate.surface.equalsIgnoreCase(word)
            || candidate.canonical.equals(Decoder.normalize(word)))
        {
          learned = candidate.learned;
          break;
        }
    if (learned)
      confirm_unlearn_word(key, word);
    else
      confirm_learn_word(key, word);
  }

  private boolean should_use_personalization()
  {
    return _config != null
      && _config.editor_config.should_use_personalization;
  }

  private int correction_offset(InputConnection conn, int remove_before)
  {
    ExtractedText before = get_cursor_pos(conn);
    if (before == null || before.startOffset < 0
        || before.selectionStart != before.selectionEnd
        || before.selectionStart < remove_before)
      return -1;
    long absolute_offset = (long)before.startOffset
      + before.selectionStart - remove_before;
    return absolute_offset <= Integer.MAX_VALUE ? (int)absolute_offset : -1;
  }

  private void report_editor_correction(InputConnection conn, int offset,
      String old_text, String new_text)
  {
    if (offset < 0 || conn != _recv.getCurrentInputConnection())
      return;
    try
    {
      conn.commitCorrection(new CorrectionInfo(offset, old_text, new_text));
    }
    catch (RuntimeException ignored)
    {
      // Editor feedback is best-effort; the text replacement already succeeded.
    }
  }

  boolean commit_correction(String text, String separator,
      boolean report_editor_correction)
  {
    String old = _typedword.get();
    int cur_rel = _typedword.cursor_relative();
    String replacement = text + separator;
    boolean termux_raw_events = uses_termux_raw_events();
    InputConnection conn = _recv.getCurrentInputConnection();
    if (conn == null)
      return false;
    if (!termux_raw_events
        && _typedword.snapshot().completeness
          == CurrentlyTypedWord.WordCompleteness.INCOMPLETE)
      return false;
    if (!termux_raw_events)
    {
      // The tracked word and cursor can drift from the editor (transient
      // selection echoes, dropped characters). Deleting a span derived from
      // stale state leaves part of the typed word behind. Verify the exact
      // span against the editor; on disagreement refresh and retry once.
      if (!tracked_span_matches_editor(conn, old, cur_rel))
      {
        _typedword.refresh_current_word();
        old = _typedword.get();
        cur_rel = _typedword.cursor_relative();
        if (!tracked_span_matches_editor(conn, old, cur_rel))
          return false;
      }
    }

    int remove_before = old.length() + cur_rel;

    int correction_offset = report_editor_correction
      && !termux_raw_events && !old.equals(text)
      ? correction_offset(conn, remove_before) : -1;

    boolean replaced = termux_raw_events
      ? cur_rel == 0 && replace_termux_suffix(old, replacement)
      : replace_surrounding_text(conn, remove_before, -cur_rel, replacement);
    if (!replaced)
      return false;
    _autocap.text_replaced(remove_before, replacement);
    _typedword.typed(separator);
    report_editor_correction(conn, correction_offset, old, text);
    return true;
  }

  @Override
  public void paste_from_clipboard_pane(String content)
  {
    commit_pending_replacement();
    clear_manual_correction();
    send_text(content);
  }

  @Override
  public void paste_image_from_clipboard_pane(String uri, String mimeType,
      String description)
  {
    commit_pending_replacement();
    clear_manual_correction();
    InputConnection conn = _recv.getCurrentInputConnection();
    if (conn == null)
      return;
    GifInserter.insertImage(null, conn, _recv.getCurrentInputEditorInfo(),
        Uri.parse(uri), mimeType, description);
  }

  public void snippet_entered(String phrase)
  {
    commit_pending_replacement();
    clear_manual_correction();
    send_text(phrase);
  }

  @Override
  public void currently_typed_word(CurrentlyTypedWord.Snapshot snapshot)
  {
    boolean empty_boundary = snapshot.word.length() == 0
      && !snapshot.hasSelection && snapshot.cursorRelative == 0;
    boolean following_boundary =
      pending_autocorrect_boundary_follows_current_word(
          _pending_autocorrect_boundary, snapshot);
    boolean preserved_following_transition =
      is_preserved_autocorrect_boundary_transition(snapshot);
    if (((_preserve_autocorrect_boundary_transition
            || pending_autocorrect_boundary_matches_editor(
              _pending_autocorrect_boundary))
          && empty_boundary)
        || preserved_following_transition)
      return;
    if (_pending_autocorrect_boundary != null && !following_boundary)
      commit_pending_autocorrect_boundary();

    if (snapshot.word.length() == 0 && !snapshot.hasSelection
        && !_preserve_manual_correction_transition)
      clear_manual_correction();
    if (snapshot.completeness
        == CurrentlyTypedWord.WordCompleteness.INCOMPLETE)
    {
      if (_decoder_session != 0)
        _decoder.invalidate(_decoder_session);
      _current_request_key = null;
      return;
    }
    if (_decoder_session == 0 || _config == null
        || !_config.editor_config.should_use_typing_assistance
        || (!_config.suggestions_enabled && !_config.autocorrect_enabled))
    {
      if (_decoder_session != 0)
        _decoder.invalidate(_decoder_session);
      _current_request_key = null;
      return;
    }
    update_editor_context();
    _current_request_key = _decoder.request(_decoder_session, snapshot);
  }


  @Override
  public void typing_assistance_data_cleared()
  {
    _pending_replacement = null;
    _pending_autocorrect_boundary = null;
    _latent_autocorrect_boundaries.clear();
    _preserve_autocorrect_boundary_transition = false;
    _applied_corrections.clear();
    _reverted_correction = null;
    clear_manual_correction();
    _decoder.clear_personalization(_decoder_session);
  }

  private void clear_manual_correction()
  {
    _manual_correction = null;
  }

  private EditorWord editor_word(InputConnection conn)
  {
    if (conn == null || conn != _recv.getCurrentInputConnection())
      return null;
    ExtractedTextRequest req = new ExtractedTextRequest();
    req.hintMaxChars = 4096;
    ExtractedText et = conn.getExtractedText(req, 0);
    if (et == null || et.text == null)
      return null;
    String text = et.text.toString();
    int selection_start = Math.min(et.selectionStart, et.selectionEnd);
    int selection_end = Math.max(et.selectionStart, et.selectionEnd);
    int local_start = selection_start - et.startOffset;
    int local_end = selection_end - et.startOffset;
    if (local_start < 0 || local_end < local_start || local_end > text.length())
      return null;
    for (int i = local_start; i < local_end;)
    {
      int cp = text.codePointAt(i);
      if (!CurrentlyTypedWord.is_word_char(cp))
        return null;
      i += Character.charCount(cp);
    }
    int word_start = local_start;
    while (word_start > 0)
    {
      int cp = text.codePointBefore(word_start);
      if (!CurrentlyTypedWord.is_word_char(cp))
        break;
      word_start -= Character.charCount(cp);
    }
    int word_end = local_end;
    while (word_end < text.length())
    {
      int cp = text.codePointAt(word_end);
      if (!CurrentlyTypedWord.is_word_char(cp))
        break;
      word_end += Character.charCount(cp);
    }
    if (word_start == word_end)
      return null;
    return new EditorWord(text.substring(word_start, word_end),
        et.startOffset + word_start, selection_start != selection_end);
  }

  private void capture_manual_correction_source()
  {
    InputConnection conn = _recv.getCurrentInputConnection();
    EditorWord current = editor_word(conn);
    if (current == null || current.word.length() == 0)
      return;
    ManualCorrection manual = new ManualCorrection(current.word, conn,
        current.boundaryStart);
    AppliedCorrection applied = find_applied_correction(manual);
    // Deleting back over later words may reach a corrected one.
    if (_manual_correction != null
        && (applied == null
          || _manual_correction.boundaryStart <= manual.boundaryStart))
      return;
    _manual_correction = manual;
    if (applied != null)
      _reverted_correction = applied;
    forget_typed_word(conn, current.boundaryStart);
  }

  private void note_typed_word(String word, InputConnection conn, int start)
  {
    forget_typed_word(conn, start);
    if (_typed_words.size() >= MAX_TRACKED_TYPED_WORDS)
      _typed_words.removeFirst();
    _typed_words.addLast(new TypedWord(word, conn, start));
  }

  private void forget_typed_word(InputConnection conn, int start)
  {
    for (Iterator<TypedWord> it = _typed_words.iterator(); it.hasNext();)
    {
      TypedWord typed = it.next();
      if (typed.connection == conn && typed.start == start)
        it.remove();
    }
  }

  private boolean is_typed_word(String word, InputConnection conn, int start)
  {
    for (TypedWord typed : _typed_words)
      if (typed.connection == conn && typed.start == start
          && typed.word.equals(word))
        return true;
    return false;
  }

  /** What the user typed for [word] at [start], which autocorrect may have
      changed. Null when the word was picked or edited. */
  private String typed_literal(String word, InputConnection conn, int start)
  {
    if (is_typed_word(word, conn, start))
      return word;
    for (AppliedCorrection applied : _applied_corrections)
      if (applied.connection == conn && applied.boundaryStart == start
          && applied.surface.equals(word))
        return applied.literal;
    return null;
  }

  /** [split] with its parts as typed, or null when they were not typed. */
  private ContextRepair.Target typed_split(ContextRepair.Target split,
      InputConnection conn)
  {
    String first = typed_literal(split.first_part(), conn, split.start);
    String second = typed_literal(split.second_part(), conn,
        split.second_start());
    return first == null || second == null ? null
      : split.typed_as(first, second);
  }

  /** Ask whether the word just finished shows that an earlier one, typed as a
      real word, was a slip. */
  private void check_context()
  {
    InputConnection conn = _recv.getCurrentInputConnection();
    // An unsettled word may still change; its result checks again.
    if (conn == null || _decoder_session == 0
        || (_typed_words.isEmpty() && _applied_corrections.isEmpty())
        || _pending_autocorrect_boundary != null || !should_try_autocorrect())
      return;
    int cursor = correction_offset(conn, 0);
    if (cursor < 0)
      return;
    List<ContextRepair.Target> targets = new ArrayList<ContextRepair.Target>();
    EditorContext context = capture_editor_context();
    for (ContextRepair.Target split : ContextRepair.splits(context, cursor))
    {
      ContextRepair.Target typed = typed_split(split, conn);
      if (typed != null)
        targets.add(typed);
    }
    for (ContextRepair.Target target : ContextRepair.targets(context, cursor))
      if (is_typed_word(target.word, conn, target.start))
        targets.add(target);
    if (!targets.isEmpty())
      _decoder.check_context(_decoder_session, targets);
  }

  void context_repair_found(long session, ContextRepair.Target target,
      String replacement)
  {
    InputConnection conn = _recv.getCurrentInputConnection();
    if (session != _decoder_session || conn == null
        || _manual_correction != null || !should_try_autocorrect()
        || (target.is_split() ? typed_split(target, conn) == null
          : !is_typed_word(target.word, conn, target.start)))
      return;
    commit_pending_replacement();
    if (!replace_earlier_word(conn, target.start, target.word, replacement))
      return;
    if (target.is_split())
    {
      forget_typed_word(conn, target.second_start());
      forget_applied_correction(conn, target.second_start());
    }
    note_applied_correction(target.literal(), replacement, conn,
        target.start);
    check_context();
  }

  /** The applied correction that committing [word] undoes, or [null]. Editing
      the corrected word in place into anything else undoes it. Once the word
      was deleted entirely, only retyping the original does: any other word is
      simply a new one. Consumes the tracked deletion. */
  private AppliedCorrection take_reverted_correction(
      CurrentlyTypedWord.Snapshot snapshot, String word)
  {
    AppliedCorrection deleted = _reverted_correction;
    _reverted_correction = null;
    if (deleted == null)
      return null;
    if (manual_target_matches_snapshot(snapshot))
    {
      AppliedCorrection edited = find_applied_correction(_manual_correction);
      if (edited != null)
        return word.equals(edited.surface) ? null : edited;
    }
    if (!word.equalsIgnoreCase(deleted.literal))
      return null;
    EditorWord current = editor_word(deleted.connection);
    return current != null && !current.hasSelection
      && current.boundaryStart == deleted.boundaryStart ? deleted : null;
  }

  /** Undoing a correction is evidence against that exact pair. Must run after
      the action's commit tokens are prepared: it supersedes the request. */
  private void reject_reverted_correction(AppliedCorrection reverted,
      boolean should_record)
  {
    if (reverted != null && should_record)
      _decoder.reject_correction(_decoder_session, reverted.literal,
          reverted.surface);
  }

  /** Track the applied correction a word-delete gesture just removed. */
  private void note_deleted_correction(InputConnection conn,
      String text, int start, int absolute_start)
  {
    for (AppliedCorrection applied : _applied_corrections)
      if (applied.connection == conn
          && applied.boundaryStart == absolute_start
          && text.startsWith(applied.surface, start))
        _reverted_correction = applied;
  }

  private String plausible_correction_source(String source, String target)
  {
    return source != null && target != null && !source.equals(target)
      && PersonalizationStore.is_plausible_correction(source, target)
      ? source : null;
  }

  private boolean manual_target_matches_snapshot(
      CurrentlyTypedWord.Snapshot snapshot)
  {
    if (_manual_correction == null || snapshot == null || snapshot.hasSelection
        || snapshot.cursorRelative != 0
        || _manual_correction.connection != _recv.getCurrentInputConnection())
      return false;
    EditorWord current = editor_word(_manual_correction.connection);
    return current != null && !current.hasSelection
      && current.boundaryStart == _manual_correction.boundaryStart
      && current.word.equals(snapshot.word);
  }

  private AppliedCorrection find_applied_correction(ManualCorrection manual)
  {
    if (manual == null)
      return null;
    for (AppliedCorrection applied : _applied_corrections)
      if (manual.connection == applied.connection
          && manual.boundaryStart == applied.boundaryStart
          && manual.source.equals(applied.surface))
        return applied;
    return null;
  }

  private void note_applied_correction(String literal, String surface,
      String separator)
  {
    InputConnection conn = _recv.getCurrentInputConnection();
    ExtractedText et = conn == null ? null : get_cursor_pos(conn);
    int start = et != null && et.selectionStart == et.selectionEnd
      ? et.startOffset + et.selectionStart
          - surface.length() - separator.length()
      : -1;
    note_applied_correction(literal, surface, conn, start);
  }

  private void note_applied_correction(String literal, String surface,
      InputConnection conn, int boundaryStart)
  {
    if (boundaryStart < 0 || conn == null)
      return;
    forget_typed_word(conn, boundaryStart);
    forget_applied_correction(conn, boundaryStart);
    if (_applied_corrections.size() >= MAX_TRACKED_APPLIED_CORRECTIONS)
      _applied_corrections.pollFirst();
    _applied_corrections.addLast(
        new AppliedCorrection(literal, surface, conn, boundaryStart));
  }

  private void forget_applied_correction(InputConnection conn, int start)
  {
    for (Iterator<AppliedCorrection> it = _applied_corrections.iterator();
        it.hasNext(); )
    {
      AppliedCorrection applied = it.next();
      if (applied.connection == conn && applied.boundaryStart == start)
        it.remove();
    }
  }

  private void commit_prepared(SharedDecoder.CommitToken token)
  {
    if (token != null)
      _decoder.commit_prepared(token);
  }

  private void advance_past_pending_autocorrect_request(
      PendingAutocorrectBoundary pending)
  {
    if (pending == null || pending.sessionEpoch != _decoder_session)
      return;
    if (_decoder.is_current(pending.key))
    {
      update_editor_context();
      _current_request_key = _decoder.request(
          pending.sessionEpoch, _typedword.snapshot());
    }
    else if (pending.key.equals(_current_request_key))
      _current_request_key = null;
  }

  private LatentAutocorrectBoundary latent_boundary(
      PendingAutocorrectBoundary pending)
  {
    if (pending == null || pending.cursor < 0
        || pending.correctionOffset < 0
        || pending.connection != _recv.getCurrentInputConnection())
      return null;
    int word_start = pending.correctionOffset;
    int word_end = word_start + pending.source.length();
    ExtractedTextRequest req = new ExtractedTextRequest();
    req.hintMaxChars = 4096;
    ExtractedText text = pending.connection.getExtractedText(req, 0);
    if (text == null || text.text == null || text.startOffset < 0
        || text.selectionStart != text.selectionEnd)
      return null;
    int absolute_cursor = text.startOffset + text.selectionStart;
    if (absolute_cursor < word_end + pending.separator.length())
      return null;
    int local_start = word_start - text.startOffset;
    int local_end = word_end - text.startOffset;
    if (local_start < 0 || local_end > text.text.length()
        || !pending.source.contentEquals(
          text.text.subSequence(local_start, local_end)))
      return null;
    return new LatentAutocorrectBoundary(pending, word_start, word_end);
  }

  private void retain_latent_boundary(PendingAutocorrectBoundary pending)
  {
    LatentAutocorrectBoundary latent = latent_boundary(pending);
    if (latent == null)
    {
      commit_prepared(pending.literalToken);
      return;
    }
    while (_latent_autocorrect_boundaries.size()
        >= MAX_LATENT_AUTOCORRECT_BOUNDARIES)
      commit_prepared(_latent_autocorrect_boundaries.removeFirst()
          .pending.literalToken);
    _latent_autocorrect_boundaries.addLast(latent);
  }

  private void commit_latent_boundaries()
  {
    while (!_latent_autocorrect_boundaries.isEmpty())
      commit_prepared(_latent_autocorrect_boundaries.removeFirst()
          .pending.literalToken);
  }

  private LatentAutocorrectBoundary take_latent_boundary(
      Decoder.RequestKey key)
  {
    for (Iterator<LatentAutocorrectBoundary> it =
        _latent_autocorrect_boundaries.iterator(); it.hasNext();)
    {
      LatentAutocorrectBoundary latent = it.next();
      if (latent.pending.key.equals(key))
      {
        it.remove();
        return latent;
      }
    }
    return null;
  }

  /** Replace [source] at the absolute offset [start], somewhere before the
      cursor, which stays where it is in the text. */
  private boolean replace_earlier_word(InputConnection conn, int start,
      String source, String target)
  {
    if (conn == null || conn != _recv.getCurrentInputConnection()
        || target == null)
      return false;
    int end = start + source.length();
    ExtractedTextRequest req = new ExtractedTextRequest();
    req.hintMaxChars = 4096;
    ExtractedText text = conn.getExtractedText(req, 0);
    if (text == null || text.text == null || text.startOffset < 0
        || text.selectionStart != text.selectionEnd)
      return false;
    int old_cursor = text.startOffset + text.selectionStart;
    if (old_cursor < end)
      return false;
    int local_start = start - text.startOffset;
    int local_end = end - text.startOffset;
    int local_cursor = old_cursor - text.startOffset;
    if (local_start < 0 || local_end > local_cursor
        || local_cursor > text.text.length()
        || !source.contentEquals(
          text.text.subSequence(local_start, local_end)))
      return false;
    if (local_cursor - local_end > MAX_LATE_CORRECTION_UTF16)
      return false;
    int following_sentences = 0;
    boolean after_terminator = false;
    for (int i = local_end; i < local_cursor; ++i)
    {
      char c = text.text.charAt(i);
      if (is_sentence_terminator(c))
        after_terminator = true;
      else if (Character.isWhitespace(c))
      {
        if (after_terminator
            && ++following_sentences > MAX_LATE_CORRECTION_SENTENCES)
          return false;
        after_terminator = false;
      }
      else if (c != '"' && c != '\'' && c != '”' && c != '’'
          && c != ')' && c != ']')
        after_terminator = false;
    }
    int delta = target.length() - source.length();
    boolean replaced = false;
    conn.beginBatchEdit();
    try
    {
      if (conn.setSelection(start, end)
          && conn.commitText(target, 1))
      {
        replaced = conn.setSelection(old_cursor + delta, old_cursor + delta);
      }
    }
    finally
    {
      conn.endBatchEdit();
    }
    if (!replaced)
      return false;
    for (LatentAutocorrectBoundary later : _latent_autocorrect_boundaries)
    {
      if (later.wordStart > end)
      {
        later.wordStart += delta;
        later.wordEnd += delta;
      }
    }
    for (TypedWord later : _typed_words)
      if (later.connection == conn && later.start > end)
        later.start += delta;
    for (AppliedCorrection later : _applied_corrections)
      if (later.connection == conn && later.boundaryStart > end)
        later.boundaryStart += delta;
    if (_suggestion_space_cursor > end)
      _suggestion_space_cursor += delta;
    _recv.selection_state_changed(false);
    _typedword.refresh_current_word();
    _autocap.selection_updated(old_cursor, old_cursor + delta);
    report_editor_correction(conn, start, source, target);
    return true;
  }

  private void apply_latent_result(Decoder.Result result)
  {
    if (!result.autocorrectionComplete)
      return;
    LatentAutocorrectBoundary latent = take_latent_boundary(result.key);
    if (latent == null)
      return;
    PendingAutocorrectBoundary pending = latent.pending;
    Decoder.Candidate correction = result.autocorrection;
    if (correction == null || correction.surface.equals(pending.source)
        || should_preserve_short_all_caps_source(pending.source, correction))
    {
      commit_prepared(pending.literalToken);
      return;
    }
    SharedDecoder.CommitToken correction_token = should_use_personalization()
      ? _decoder.prepare_commit(pending.sessionEpoch, pending.key,
          correction.surface, null)
      : null;
    if (replace_earlier_word(pending.connection, latent.wordStart,
          pending.source, correction.surface))
    {
      note_applied_correction(pending.source, correction.surface,
          pending.connection, latent.wordStart);
      commit_prepared(correction_token);
    }
    else
      commit_prepared(pending.literalToken);
  }

  private void commit_pending_autocorrect_boundary()
  {
    PendingAutocorrectBoundary pending = _pending_autocorrect_boundary;
    _pending_autocorrect_boundary = null;
    _preserve_autocorrect_boundary_transition = false;
    if (pending == null)
      return;
    advance_past_pending_autocorrect_request(pending);
    retain_latent_boundary(pending);
  }

  private void commit_pending_candidate_replacement()
  {
    PendingReplacement pending = _pending_replacement;
    _pending_replacement = null;
    if (pending != null)
      commit_prepared(pending.token);
  }

  private void commit_pending_replacement()
  {
    commit_pending_autocorrect_boundary();
    commit_pending_candidate_replacement();
  }

  private boolean should_learn_source_on_undo(Decoder.Candidate literal)
  {
    return literal != null && !literal.recognized && !literal.learned
      && can_change_learning(literal.surface);
  }

  private void stage_pending_replacement(SharedDecoder.CommitToken token,
      SharedDecoder.CommitToken undoToken, String source, String target,
      String separator, boolean learnSourceOnUndo)
  {
    commit_prepared(token);
    InputConnection conn = _recv.getCurrentInputConnection();
    ExtractedText et = conn == null ? null : get_cursor_pos(conn);
    int cursor = et != null && et.selectionStart == et.selectionEnd
      ? et.selectionStart : -1;
    _pending_replacement = new PendingReplacement(token, undoToken, source,
        target, separator, conn, cursor, _typedword.snapshot().revision,
        learnSourceOnUndo);
  }

  private boolean pending_cursor_matches(PendingReplacement pending)
  {
    InputConnection conn = _recv.getCurrentInputConnection();
    if (pending == null || pending.cursor < 0 || conn == null
        || conn != pending.connection)
      return false;
    ExtractedText et = get_cursor_pos(conn);
    return et != null && et.selectionStart == pending.cursor
      && et.selectionEnd == pending.cursor;
  }

  private boolean pending_replacement_matches_editor(
      PendingReplacement pending)
  {
    if (!pending_cursor_matches(pending))
      return false;
    String expected = pending.target + pending.separator;
    CharSequence suffix = pending.connection.getTextBeforeCursor(
        expected.length(), 0);
    return suffix != null && expected.contentEquals(suffix);
  }

  private static boolean should_preserve_short_all_caps_source(String source,
      Decoder.Candidate correction)
  {
    if (source == null || correction == null
        || source.equals(source.toLowerCase(Locale.ROOT))
        || !source.equals(source.toUpperCase(Locale.ROOT)))
      return false;
    int codePoints = source.codePointCount(0, source.length());
    return codePoints <= 4;
  }
  private boolean should_preserve_manual_word_case(String source,
      Decoder.Candidate correction)
  {
    return _autocap.has_manual_case_override_for_word()
      && source != null && source.length() != 0
      && Character.isLowerCase(source.codePointAt(0))
      && correction != null
      && source.equalsIgnoreCase(correction.surface);
  }


  private boolean stage_pending_autocorrect_boundary(
      CurrentlyTypedWord.Snapshot snapshot, Decoder.RequestKey key,
      SharedDecoder.CommitToken literal_token, String separator,
      boolean may_learn_source_on_undo)
  {
    if (snapshot == null || snapshot.word.length() == 0 || key == null
        || uses_termux_raw_events() || !_decoder.is_current(key))
      return false;
    InputConnection conn = _recv.getCurrentInputConnection();
    if (conn == null)
      return false;
    if (!_decoder.retain_boundary_request(_decoder_session, key))
      return false;
    int correction_offset = correction_offset(conn, snapshot.word.length());
    _preserve_autocorrect_boundary_transition = true;
    boolean inserted;
    try
    {
      inserted = send_text(separator);
    }
    finally
    {
      _preserve_autocorrect_boundary_transition = false;
    }
    if (!inserted)
      return false;
    ExtractedText after = conn == _recv.getCurrentInputConnection()
      ? get_cursor_pos(conn) : null;
    int cursor = after != null && after.selectionStart == after.selectionEnd
      ? after.selectionStart : -1;
    _pending_autocorrect_boundary = new PendingAutocorrectBoundary(
        _decoder_session, key, literal_token, snapshot.word, separator, conn,
        cursor, correction_offset, may_learn_source_on_undo);
    if (cursor < 0)
      commit_pending_autocorrect_boundary();
    return true;
  }

  void decoder_result_ready(Decoder.Result result)
  {
    if (result == null || result.key == null)
      return;
    int unsettled = unsettled_words();
    settle_boundary(result);
    if (unsettled_words() < unsettled)
      check_context();
  }

  private int unsettled_words()
  {
    return _latent_autocorrect_boundaries.size()
      + (_pending_autocorrect_boundary == null ? 0 : 1);
  }

  private void settle_boundary(Decoder.Result result)
  {
    PendingAutocorrectBoundary pending = _pending_autocorrect_boundary;
    if (pending == null || !pending.key.equals(result.key)
        || pending.sessionEpoch != _decoder_session)
    {
      apply_latent_result(result);
      return;
    }

    if (!result.autocorrectionComplete)
      return;
    _pending_autocorrect_boundary = null;
    CurrentlyTypedWord.Snapshot boundary_snapshot = _typedword.snapshot();
    Decoder.Candidate correction = result.autocorrection;
    boolean empty_boundary = boundary_snapshot.word.length() == 0
      && !boundary_snapshot.hasSelection
      && boundary_snapshot.cursorRelative == 0;
    boolean following_boundary =
      pending_autocorrect_boundary_follows_current_word(
          pending, boundary_snapshot);
    String following = following_boundary ? boundary_snapshot.word : "";
    boolean editor_matches = (empty_boundary
        && pending_autocorrect_boundary_matches_editor(pending))
      || following_boundary;
    if (correction == null || correction.surface.equals(pending.source)
        || should_preserve_short_all_caps_source(pending.source, correction))
    {
      advance_past_pending_autocorrect_request(pending);
      commit_prepared(pending.literalToken);
      return;
    }
    if (!editor_matches)
    {
      advance_past_pending_autocorrect_request(pending);
      commit_prepared(pending.literalToken);
      return;
    }

    SharedDecoder.CommitToken correction_token = should_use_personalization()
      ? _decoder.prepare_commit(pending.sessionEpoch, pending.key,
          correction.surface, null)
      : null;
    String expected = pending.source + pending.separator + following;
    String replacement = correction.surface + pending.separator + following;
    if (replace_recent_text(expected, replacement))
    {
      _autocap.text_replaced(expected.length(), replacement);
      report_editor_correction(pending.connection, pending.correctionOffset,
          pending.source, correction.surface);
      note_applied_correction(pending.source, correction.surface,
          pending.connection, pending.correctionOffset);
      stage_pending_replacement(correction_token, pending.literalToken,
          pending.source, correction.surface, pending.separator,
          pending.mayLearnSourceOnUndo
          && should_learn_source_on_undo(result.literal));
      advance_past_pending_autocorrect_request(pending);
    }
    else
    {
      advance_past_pending_autocorrect_request(pending);
      commit_prepared(pending.literalToken);
    }
  }


  /** Update [_mods] to be consistent with the [mods], sending key events if
      needed. */
  void update_meta_state(Pointers.Modifiers mods)
  {
    // Released modifiers
    Iterator<KeyValue> it = _mods.diff(mods);
    while (it.hasNext())
      sendMetaKeyForModifier(it.next(), false);
    // Activated modifiers
    it = mods.diff(_mods);
    while (it.hasNext())
      sendMetaKeyForModifier(it.next(), true);
    _mods = mods;
  }

  // private void handleDelKey(int before, int after)
  // {
  //  CharSequence selection = getCurrentInputConnection().getSelectedText(0);

  //  if (selection != null && selection.length() > 0)
  //  getCurrentInputConnection().commitText("", 1);
  //  else
  //  getCurrentInputConnection().deleteSurroundingText(before, after);
  // }

  void sendMetaKey(int eventCode, int meta_flags, boolean down)
  {
    if (down)
    {
      _meta_state = _meta_state | meta_flags;
      send_keyevent(KeyEvent.ACTION_DOWN, eventCode, _meta_state);
    }
    else
    {
      send_keyevent(KeyEvent.ACTION_UP, eventCode, _meta_state);
      _meta_state = _meta_state & ~meta_flags;
    }
  }

  void sendMetaKeyForModifier(KeyValue kv, boolean down)
  {
    switch (kv.getKind())
    {
      case Modifier:
        switch (kv.getModifier())
        {
          case CTRL:
            sendMetaKey(KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.META_CTRL_LEFT_ON | KeyEvent.META_CTRL_ON, down);
            break;
          case ALT:
            sendMetaKey(KeyEvent.KEYCODE_ALT_LEFT, KeyEvent.META_ALT_LEFT_ON | KeyEvent.META_ALT_ON, down);
            break;
          case SHIFT:
            sendMetaKey(KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.META_SHIFT_LEFT_ON | KeyEvent.META_SHIFT_ON, down);
            break;
          case META:
            sendMetaKey(KeyEvent.KEYCODE_META_LEFT, KeyEvent.META_META_LEFT_ON | KeyEvent.META_META_ON, down);
            break;
          default:
            break;
        }
        break;
    }
  }

  void send_key_down_up(int keyCode)
  {
    send_key_down_up(keyCode, _meta_state);
  }

  /** Ignores currently pressed system modifiers. */
  void send_key_down_up(int keyCode, int metaState)
  {
    send_keyevent(KeyEvent.ACTION_DOWN, keyCode, metaState);
    send_keyevent(KeyEvent.ACTION_UP, keyCode, metaState);
  }

  void send_keyevent(int eventAction, int eventCode, int metaState)
  {
    InputConnection conn = _recv.getCurrentInputConnection();
    if (conn == null)
      return;
    conn.sendKeyEvent(new KeyEvent(1, 1, eventAction, eventCode, 0,
          metaState, KeyCharacterMap.VIRTUAL_KEYBOARD, 0,
          KeyEvent.FLAG_SOFT_KEYBOARD | KeyEvent.FLAG_KEEP_TOUCH_MODE));
    if (eventAction == KeyEvent.ACTION_UP)
    {
      _autocap.event_sent(eventCode, metaState);
      _typedword.event_sent(eventCode, metaState);
    }
  }

  private boolean uses_termux_raw_events()
  {
    return EditorConfig.is_termux_raw_editor(
        _recv.getCurrentInputEditorInfo());
  }

  private boolean send_untracked_key_down_up(int keyCode)
  {
    InputConnection conn = _recv.getCurrentInputConnection();
    if (conn == null)
      return false;
    boolean down = conn.sendKeyEvent(new KeyEvent(1, 1, KeyEvent.ACTION_DOWN,
          keyCode, 0, _meta_state, KeyCharacterMap.VIRTUAL_KEYBOARD, 0,
          KeyEvent.FLAG_SOFT_KEYBOARD | KeyEvent.FLAG_KEEP_TOUCH_MODE));
    boolean up = conn.sendKeyEvent(new KeyEvent(1, 1, KeyEvent.ACTION_UP,
          keyCode, 0, _meta_state, KeyCharacterMap.VIRTUAL_KEYBOARD, 0,
          KeyEvent.FLAG_SOFT_KEYBOARD | KeyEvent.FLAG_KEEP_TOUCH_MODE));
    return down && up;
  }

  private boolean replace_termux_suffix(String expected, String replacement)
  {
    InputConnection conn = _recv.getCurrentInputConnection();
    if (conn == null || expected.length() == 0)
      return false;
    int delete_count = expected.codePointCount(0, expected.length());
    for (int i = 0; i < delete_count; ++i)
      if (!send_untracked_key_down_up(KeyEvent.KEYCODE_DEL))
        return false;
    return SnippetInserter.insert(conn, replacement);
  }

  private void normalize_accidental_period_before_separator()
  {
    if (!should_normalize_prose_spacing())
      return;
    CurrentlyTypedWord.Snapshot snapshot = _typedword.snapshot();
    if (snapshot == null || snapshot.word.length() == 0
        || snapshot.hasSelection || snapshot.cursorRelative != 0
        || snapshot.completeness
          == CurrentlyTypedWord.WordCompleteness.INCOMPLETE)
      return;
    InputConnection conn = _recv.getCurrentInputConnection();
    if (conn == null)
      return;
    CharSequence before = conn.getTextBeforeCursor(
        MAX_LATE_CORRECTION_UTF16, 0);
    String right = snapshot.word;
    if (before == null || before.length() <= right.length() + 1)
      return;
    int dot = before.length() - right.length() - 1;
    if (before.charAt(dot) != '.' || dot == 0
        || before.charAt(dot - 1) == '.'
        || !right.contentEquals(before.subSequence(dot + 1, before.length())))
      return;
    int left_start = dot;
    while (left_start > 0)
    {
      int cp = Character.codePointBefore(before, left_start);
      if (!CurrentlyTypedWord.is_word_char(cp))
        break;
      left_start -= Character.charCount(cp);
    }
    if (left_start == dot)
      return;
    String left = before.subSequence(left_start, dot).toString();
    String dotted = left + "." + right;
    /* Decimal and version numbers keep their dot: digit-adjacent periods are
       never accidental sentence breaks (e.g. "5.5", "v2.0"). */
    if ("www".equalsIgnoreCase(left) || is_common_domain_suffix(right)
        || Character.isDigit(Character.codePointBefore(before, dot))
        || Character.isDigit(right.codePointAt(0))
        || has_url_marker_before(before, left_start)
        || !recent_sentence_has_uppercase(before, dot))
      return;
    PendingAutocorrectBoundary pending = _pending_autocorrect_boundary;
    boolean pending_matches = pending != null
      && left.equals(pending.source) && ".".equals(pending.separator)
      && pending_autocorrect_boundary_matches_editor(pending, right);
    boolean was_preserving_boundary =
      _preserve_autocorrect_boundary_transition;
    _preserve_autocorrect_boundary_transition = true;
    boolean replaced;
    try
    {
      replaced = replace_recent_text(dotted, left + " " + right);
    }
    finally
    {
      _preserve_autocorrect_boundary_transition = was_preserving_boundary;
    }
    if (!replaced)
      return;
    if (pending_matches)
      _pending_autocorrect_boundary = new PendingAutocorrectBoundary(
          pending.sessionEpoch, pending.key, pending.literalToken,
          pending.source, " ", pending.connection, pending.cursor,
          pending.correctionOffset, pending.mayLearnSourceOnUndo);
    _autocap.text_replaced(dotted.length(), left + " " + right);
  }

  private static boolean is_common_domain_suffix(String value)
  {
    switch (value.toLowerCase(Locale.ROOT))
    {
      case "com":
      case "org":
      case "net":
      case "edu":
      case "gov":
      case "io":
      case "ai":
      case "co":
      case "au":
      case "uk":
      case "nz":
      case "dev":
      case "app":
        return true;
      default:
        return false;
    }
  }

  private static boolean has_url_marker_before(CharSequence text,
      int label_start)
  {
    int token_start = label_start;
    while (token_start > 0
        && !Character.isWhitespace(text.charAt(token_start - 1)))
      --token_start;
    String prefix = text.subSequence(token_start, label_start).toString();
    return prefix.indexOf('@') >= 0 || prefix.indexOf("://") >= 0;
  }

  private boolean recent_sentence_has_uppercase(CharSequence before, int end)
  {
    int start = 0;
    for (int i = end - 1; i >= 0; --i)
    {
      char c = before.charAt(i);
      if (c == '\n' || c == '\r')
      {
        start = i + 1;
        break;
      }
      if (Character.isWhitespace(c) && i > 0
          && is_sentence_terminator(before.charAt(i - 1)))
      {
        start = i + 1;
        break;
      }
    }
    for (int i = start; i < end;)
    {
      int cp = Character.codePointAt(before, i);
      if (Character.isUpperCase(cp))
        return true;
      i += Character.charCount(cp);
    }
    return false;
  }

  boolean send_text(String text)
  {
    return send_text(text, null);
  }

  boolean send_text(String text, TouchTrace.Entry touch)
  {
    cancel_pending_backspace_fallback();
    _suggestion_space_cursor = -1;
    InputConnection conn = _recv.getCurrentInputConnection();
    if (conn == null)
      return false;
    CharSequence selection = conn.getSelectedText(0);
    boolean replacing_selection = selection != null && selection.length() > 0;
    boolean preserve_boundary = !replacing_selection
      && pending_autocorrect_boundary_can_follow_typed_text(text);
    boolean was_preserving_boundary =
      _preserve_autocorrect_boundary_transition;
    if (preserve_boundary)
      _preserve_autocorrect_boundary_transition = true;
    boolean inserted;
    try
    {
      if (replacing_selection)
        capture_manual_correction_source();
      _autocap.typed(text);
      if (!replacing_selection)
      {
        // The word tracker requests suggestions before the editor changes.
        _text_being_inserted = text;
        try { _typedword.typed(text, touch); }
        finally { _text_being_inserted = null; }
      }
      inserted = SnippetInserter.insert(conn, text);
      if (inserted && replacing_selection)
      {
        _typedword.typed(text, touch);
        _typedword.refresh_current_word();
      }
    }
    finally
    {
      _preserve_autocorrect_boundary_transition = was_preserving_boundary;
    }
    if (!inserted && preserve_boundary)
    {
      commit_pending_autocorrect_boundary();
      _typedword.refresh_current_word();
    }
    return inserted;
  }

  boolean replace_surrounding_text(InputConnection conn, int remove_before,
      int remove_after, String new_text)
  {
    conn.beginBatchEdit();
    try
    {
      return conn.deleteSurroundingText(remove_before, remove_after)
        && conn.commitText(new_text, 1);
    }
    finally
    {
      conn.endBatchEdit();
    }
  }

  /** Replace an exact unselected suffix, preserving the rest of the editor. */
  boolean replace_recent_text(String expected_suffix, String replacement_suffix)
  {
    if (expected_suffix.length() == 0)
      return false;
    InputConnection conn = _recv.getCurrentInputConnection();
    if (conn == null)
      return false;
    CharSequence selection = conn.getSelectedText(0);
    if (selection != null && selection.length() != 0)
      return false;
    CharSequence before = conn.getTextBeforeCursor(expected_suffix.length(), 0);
    if (before == null || !expected_suffix.contentEquals(before))
      return false;
    conn.beginBatchEdit();
    try
    {
      return conn.deleteSurroundingText(expected_suffix.length(), 0)
        && conn.commitText(replacement_suffix, 1);
    }
    finally
    {
      conn.endBatchEdit();
    }
  }

  /** Promote only an editor-verified standalone lowercase i at a boundary. */
  boolean replace_standalone_i(String separator)
  {
    InputConnection conn = _recv.getCurrentInputConnection();
    if (conn == null)
      return false;
    CharSequence before = conn.getTextBeforeCursor(2, 0);
    if (before == null || before.length() == 0
        || before.charAt(before.length() - 1) != 'i')
      return false;
    if (before.length() > 1
        && CurrentlyTypedWord.is_word_char(before.charAt(before.length() - 2)))
      return false;
    return replace_recent_text("i", "I" + separator);
  }

  /** See {!InputConnection.performContextMenuAction}. */
  void send_context_menu_action(int id)
  {
    InputConnection conn = _recv.getCurrentInputConnection();
    if (conn == null)
      return;
    conn.performContextMenuAction(id);
  }

  @SuppressLint("InlinedApi")
  void handle_editing_key(KeyValue.Editing ev)
  {
    handle_editing_key(ev, false);
  }

  @SuppressLint("InlinedApi")
  void handle_editing_key(KeyValue.Editing ev, boolean isRepeat)
  {
    if (ev != KeyValue.Editing.SPACE_BAR
        && ev != KeyValue.Editing.BACKSPACE)
      clear_manual_correction();
    switch (ev)
    {
      case COPY: send_context_menu_action(android.R.id.copy); break;
      case PASTE: if (!ClipboardHistoryService.paste_current_clip()) send_context_menu_action(android.R.id.paste); break;
      case CUT: send_context_menu_action(android.R.id.cut); break;
      case SELECT_ALL: send_context_menu_action(android.R.id.selectAll); break;
      case SHARE: send_context_menu_action(android.R.id.shareText); break;
      case PASTE_PLAIN: if (!ClipboardHistoryService.paste_current_clip()) send_context_menu_action(android.R.id.pasteAsPlainText); break;
      case UNDO: send_context_menu_action(android.R.id.undo); break;
      case REDO: send_context_menu_action(android.R.id.redo); break;
      case REPLACE: send_context_menu_action(android.R.id.replaceText); break;
      case ASSIST: send_context_menu_action(android.R.id.textAssist); break;
      case AUTOFILL: send_context_menu_action(android.R.id.autofill); break;
      case DELETE_WORD: send_key_down_up(KeyEvent.KEYCODE_DEL, KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON); break;
      case FORWARD_DELETE_WORD: send_key_down_up(KeyEvent.KEYCODE_FORWARD_DEL, KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON); break;
      case SELECTION_CANCEL: cancel_selection(); break;
      case SPACE_BAR: handle_space_bar(); break;
      case BACKSPACE: handle_backspace(isRepeat); break;
    }
  }

  static ExtractedTextRequest _move_cursor_req = null;

  /** Query the cursor position. The extracted text is empty. Returns [null] if
      the editor doesn't support this operation. */
  ExtractedText get_cursor_pos(InputConnection conn)
  {
    if (_move_cursor_req == null)
    {
      _move_cursor_req = new ExtractedTextRequest();
      _move_cursor_req.hintMaxChars = 0;
    }
    return conn.getExtractedText(_move_cursor_req, 0);
  }

  /** [r] might be negative, in which case the direction is reversed. */
  void handle_slider(KeyValue.Slider s, int r, boolean key_down)
  {
    if (s == KeyValue.Slider.Delete_words_left)
      clear_manual_correction();
    switch (s)
    {
      case Cursor_left:
        if ((_meta_state & KeyEvent.META_SHIFT_ON) != 0)
          move_cursor_fallback(-r);
        else
          move_cursor(-r);
        break;
      case Cursor_right:
        if ((_meta_state & KeyEvent.META_SHIFT_ON) != 0)
          move_cursor_fallback(r);
        else
          move_cursor(r);
        break;
      case Cursor_up: move_cursor_vertical(-r); break;
      case Cursor_down: move_cursor_vertical(r); break;
      case Selection_cursor_left: move_cursor_sel(r, true, key_down); break;
      case Selection_cursor_right: move_cursor_sel(r, false, key_down); break;
      case Delete_words_left: handle_backward_words_slider(r, key_down); break;
    }
  }

  private boolean is_backward_words_slider(KeyValue key)
  {
    if (key == null || key.getKind() != KeyValue.Kind.Slider)
      return false;
    KeyValue.Slider slider = key.getSlider();
    return slider == KeyValue.Slider.Delete_words_left;
  }

  private void handle_backward_words_slider(int r, boolean key_down)
  {
    if (r == 0 && !key_down)
    {
      commit_delete_words_selection();
      return;
    }
    InputConnection conn = _recv.getCurrentInputConnection();
    if (conn == null)
      return;
    if (key_down)
      _delete_selection = null;
    if (!ensure_delete_words_selection(conn))
      return;
    _delete_selection.steps = Math.max(0, _delete_selection.steps + r);
    apply_delete_words_selection(conn);
  }

  private boolean ensure_delete_words_selection(InputConnection conn)
  {
    if (_delete_selection != null)
      return true;
    if (EditorConfig.is_herdr_terminal_editor(
          _recv.getCurrentInputEditorInfo()))
    {
      String tracked_word = _typedword.get();
      if (tracked_word.isEmpty())
        return false;
      _delete_selection = new DeleteSelection(
          tracked_word, DELETE_WORDS_TRACKED_TERMINAL);
      return true;
    }
    ExtractedTextRequest req = new ExtractedTextRequest();
    req.hintMaxChars = DELETE_WORDS_CONTEXT_LIMIT;
    ExtractedText et = conn.getExtractedText(req, 0);
    if (et != null && et.text != null && can_set_selection(conn))
    {
      int cursor = Math.max(et.selectionStart, et.selectionEnd);
      int local_cursor = cursor - et.startOffset;
      if (local_cursor < 0)
        local_cursor = 0;
      if (local_cursor > et.text.length())
        local_cursor = et.text.length();
      _delete_selection = new DeleteSelection(
          et.text.subSequence(0, local_cursor).toString(), cursor);
      return true;
    }
    CharSequence before = conn.getTextBeforeCursor(
        DELETE_WORDS_CONTEXT_LIMIT, 0);
    if (before == null)
      return false;
    _delete_selection = new DeleteSelection(
        before.toString(), DELETE_WORDS_CURSOR_LOCAL);
    return true;
  }

  private void apply_delete_words_selection(InputConnection conn)
  {
    if (_delete_selection == null || _delete_selection.cursor < 0)
      return;
    int start = select_start_for_steps(_delete_selection.textBeforeCursor,
        _delete_selection.steps);
    int selection_start = _delete_selection.cursor
      - (_delete_selection.textBeforeCursor.length() - start);
    if (conn.setSelection(selection_start, _delete_selection.cursor))
      _recv.selection_state_changed(_delete_selection.steps > 0);
  }


  private void commit_delete_words_selection()
  {
    DeleteSelection sel = _delete_selection;
    _delete_selection = null;
    if (sel == null)
      return;
    InputConnection conn = _recv.getCurrentInputConnection();
    if (conn == null)
      return;
    int start = select_start_for_steps(sel.textBeforeCursor, sel.steps);
    int remove_before = sel.textBeforeCursor.length() - start;
    if (remove_before == 0)
    {
      if (sel.cursor >= 0)
        conn.setSelection(sel.cursor, sel.cursor);
      _recv.selection_state_changed(false);
      return;
    }
    if (sel.cursor == DELETE_WORDS_TRACKED_TERMINAL)
    {
      int code_points = sel.textBeforeCursor.codePointCount(
          start, sel.textBeforeCursor.length());
      for (int i = 0; i < code_points; ++i)
        if (!send_herdr_terminal_backspace(conn))
          break;
      _recv.selection_state_changed(false);
      return;
    }
    boolean deleted;
    if (sel.cursor < 0)
      deleted = delete_cursor_local_text(conn, sel, start);
    else
    {
      deleted = false;
      conn.beginBatchEdit();
      try
      {
        int selection_start = sel.cursor - remove_before;
        if (conn.setSelection(selection_start, sel.cursor))
          deleted = conn.commitText("", 1);
        if (deleted)
          note_deleted_correction(conn, sel.textBeforeCursor, start,
              selection_start);
      }
      finally
      {
        conn.endBatchEdit();
      }
    }
    if (deleted)
    {
      _autocap.event_sent(KeyEvent.KEYCODE_DEL, 0);
      _typedword.event_sent(KeyEvent.KEYCODE_DEL, 0);
    }
    _recv.selection_state_changed(false);
  }

  private boolean send_herdr_terminal_backspace(InputConnection conn)
  {
    boolean accepted;
    conn.beginBatchEdit();
    try
    {
      conn.finishComposingText();
      accepted = conn.deleteSurroundingText(1, 0);
    }
    finally
    {
      conn.endBatchEdit();
    }
    if (!accepted)
      return false;
    _autocap.event_sent(KeyEvent.KEYCODE_DEL, 0);
    _typedword.raw_backspace();
    return true;
  }

  private boolean delete_cursor_local_text(InputConnection conn,
      DeleteSelection sel, int start)
  {
    CharSequence current = conn.getTextBeforeCursor(
        sel.textBeforeCursor.length(), 0);
    if (current == null || !sel.textBeforeCursor.contentEquals(current))
      return false;
    String before = extracted_text_snapshot(conn);
    boolean accepted;
    conn.beginBatchEdit();
    try
    {
      conn.finishComposingText();
      accepted = conn.deleteSurroundingText(
          sel.textBeforeCursor.length() - start, 0);
    }
    finally
    {
      conn.endBatchEdit();
    }
    String after = extracted_text_snapshot(conn);
    boolean deleted = before == null || after == null
      ? accepted : !before.equals(after);
    if (deleted)
      return true;
    int code_points = sel.textBeforeCursor.codePointCount(
        start, sel.textBeforeCursor.length());
    for (int i = 0; i < code_points; ++i)
      if (!send_untracked_key_down_up(KeyEvent.KEYCODE_DEL))
        return false;
    return code_points > 0;
  }

  private void cancel_delete_words_selection()
  {
    DeleteSelection sel = _delete_selection;
    _delete_selection = null;
    if (sel == null)
      return;
    InputConnection conn = _recv.getCurrentInputConnection();
    if (conn != null && sel.cursor >= 0)
      conn.setSelection(sel.cursor, sel.cursor);
    _recv.selection_state_changed(false);
  }

  static int delete_start_for_steps(String text, int steps)
  {
    int pos = text.length();
    for (int i = 0; i < steps; ++i)
    {
      int next = previous_delete_start(text, pos);
      if (next == pos)
        break;
      pos = next;
    }
    return pos;
  }

  static int select_start_for_steps(String text, int steps)
  {
    int pos = text.length();
    int word_steps = Math.min(steps, SELECT_WORDS_BEFORE_SENTENCES);
    for (int i = 0; i < word_steps; ++i)
    {
      int next = previous_delete_start(text, pos);
      if (next == pos)
        break;
      pos = next;
    }
    for (int i = SELECT_WORDS_BEFORE_SENTENCES; i < steps; ++i)
    {
      int next = previous_sentence_start(text, pos);
      if (next == pos)
        break;
      pos = next;
    }
    return pos;
  }

  private static int previous_sentence_start(String text, int pos)
  {
    int p = Math.max(0, Math.min(pos, text.length()));
    for (int i = p - 1; i >= 0; --i)
    {
      char c = text.charAt(i);
      if (c != '\n' && !is_sentence_terminator(c))
        continue;
      int start = i + 1;
      while (start < p && is_sentence_tail(text.charAt(start)))
        ++start;
      if (start < p)
        return start;
    }
    return 0;
  }

  private static boolean is_sentence_terminator(char c)
  {
    return c == '.' || c == '!' || c == '?';
  }

  private static boolean is_sentence_tail(char c)
  {
    return Character.isWhitespace(c) || is_sentence_terminator(c)
      || c == '"' || c == '\'' || c == '”' || c == '’'
      || c == ')' || c == ']';
  }

  private static int previous_delete_start(String text, int pos)
  {
    int p = Math.max(0, Math.min(pos, text.length()));
    while (p > 0 && Character.isWhitespace(text.charAt(p - 1)))
      --p;
    if (p == 0)
      return 0;
    if (is_word_char(text.charAt(p - 1)))
      while (p > 0 && is_word_char(text.charAt(p - 1)))
        --p;
    else
      while (p > 0
          && !Character.isWhitespace(text.charAt(p - 1))
          && !is_word_char(text.charAt(p - 1)))
        --p;
    return p;
  }

  private static boolean is_word_char(char c)
  {
    return Character.isLetterOrDigit(c) || c == '\'' || c == '’';
  }

  void handle_stateful(KeyValue.Stateful st)
  {
    switch (st)
    {
      case Complete_first:
      case Complete_second:
      case Complete_third:
      case Complete_emoji:
        suggestion_entered(_decoder.current_key(), st.toString());
        break;
    }
  }

  /** Move the cursor right or left, if possible without sending key events.
      Unlike arrow keys, the selection is not removed even if shift is not on.
      Falls back to sending arrow keys events if the editor do not support
      moving the cursor or a modifier other than shift is pressed. */
  void move_cursor(int d)
  {
    InputConnection conn = _recv.getCurrentInputConnection();
    if (conn == null)
      return;
    ExtractedText et = get_cursor_pos(conn);
    if (et != null && can_set_selection(conn))
    {
      int sel_start = et.selectionStart;
      int sel_end = et.selectionEnd;
      // Continue expanding the selection even if shift is not pressed
      if (sel_end != sel_start)
      {
        sel_end += d;
        if (sel_end == sel_start) // Avoid making the selection empty
          sel_end += d;
      }
      else
      {
        sel_end += d;
        // Leave 'sel_start' where it is if shift is pressed
        if ((_meta_state & KeyEvent.META_SHIFT_ON) == 0)
          sel_start = sel_end;
      }
      if (conn.setSelection(sel_start, sel_end))
        return; // Fallback to sending key events if [setSelection] failed
    }
    move_cursor_fallback(d);
  }

  /** Move one of the two side of a selection. If [sel_left] is true, the left
      position is moved, otherwise the right position is moved. */
  void move_cursor_sel(int d, boolean sel_left, boolean key_down)
  {
    InputConnection conn = _recv.getCurrentInputConnection();
    if (conn == null)
      return;
    ExtractedText et = get_cursor_pos(conn);
    if (et != null && can_set_selection(conn))
    {
      int sel_start = et.selectionStart;
      int sel_end = et.selectionEnd;
      // Reorder the selection when the slider has just been pressed. The
      // selection might have been reversed if one end crossed the other end
      // with a previous slider.
      if (key_down && sel_start > sel_end)
      {
        sel_start = et.selectionEnd;
        sel_end = et.selectionStart;
      }
      do
      {
        if (sel_left)
          sel_start += d;
        else
          sel_end += d;
        // Move the cursor twice if moving it once would make the selection
        // empty and stop selection mode.
      } while (sel_start == sel_end);
      if (conn.setSelection(sel_start, sel_end))
        return; // Fallback to sending key events if [setSelection] failed
    }
    move_cursor_fallback(d);
  }

  /** Returns whether the selection can be set using [conn.setSelection()].
      This can happen on Termux or when system modifiers are activated for
      example. */
  boolean can_set_selection(InputConnection conn)
  {
    final int system_mods =
      KeyEvent.META_CTRL_ON | KeyEvent.META_ALT_ON | KeyEvent.META_META_ON;
    return !_move_cursor_force_fallback && (_meta_state & system_mods) == 0;
  }

  void move_cursor_fallback(int d)
  {
    if (d < 0)
      send_key_down_up_repeat(KeyEvent.KEYCODE_DPAD_LEFT, -d);
    else
      send_key_down_up_repeat(KeyEvent.KEYCODE_DPAD_RIGHT, d);
  }

  /** Move the cursor up and down. This sends UP and DOWN key events that might
      make the focus exit the text box. */
  void move_cursor_vertical(int d)
  {
    if (d < 0)
      send_key_down_up_repeat(KeyEvent.KEYCODE_DPAD_UP, -d);
    else
      send_key_down_up_repeat(KeyEvent.KEYCODE_DPAD_DOWN, d);
  }

  void evaluate_macro(KeyValue[] keys)
  {
    if (keys.length == 0)
      return;
    // Ignore modifiers that are activated at the time the macro is evaluated
    mods_changed(Pointers.Modifiers.EMPTY);
    evaluate_macro_loop(keys, 0, Pointers.Modifiers.EMPTY, _autocap.pause());
  }

  /** Evaluate the macro asynchronously to make sure event are processed in the
      right order. */
  void evaluate_macro_loop(final KeyValue[] keys, int i, Pointers.Modifiers mods, final boolean autocap_paused)
  {
    boolean should_delay = false;
    KeyValue kv = KeyModifier.modify_no_modmap(keys[i], mods);
    if (kv != null)
    {
      if (kv.hasFlagsAny(KeyValue.FLAG_LATCH))
      {
        // Non-special latchable keys clear latched modifiers
        if (!kv.hasFlagsAny(KeyValue.FLAG_SPECIAL))
          mods = Pointers.Modifiers.EMPTY;
        mods = mods.with_extra_mod(kv);
      }
      else
      {
        key_down(kv, false);
        key_up(kv, mods, null);
        mods = Pointers.Modifiers.EMPTY;
      }
      should_delay = wait_after_macro_key(kv);
    }
    i++;
    if (i >= keys.length) // Stop looping
    {
      _autocap.unpause(autocap_paused);
    }
    else if (should_delay)
    {
      // Add a delay before sending the next key to avoid race conditions
      // causing keys to be handled in the wrong order. Notably, KeyEvent keys
      // handling is scheduled differently than the other edit functions.
      final int i_ = i;
      final Pointers.Modifiers mods_ = mods;
      _recv.getHandler().postDelayed(new Runnable() {
        public void run()
        {
          evaluate_macro_loop(keys, i_, mods_, autocap_paused);
        }
      }, 1000/30);
    }
    else
      evaluate_macro_loop(keys, i, mods, autocap_paused);
  }

  boolean wait_after_macro_key(KeyValue kv)
  {
    switch (kv.getKind())
    {
      case Keyevent:
      case Editing:
      case Event:
        return true;
      case Slider:
        return _move_cursor_force_fallback;
      default:
        return false;
    }
  }

  /** Repeat calls to [send_key_down_up]. */
  void send_key_down_up_repeat(int event_code, int repeat)
  {
    while (repeat-- > 0)
      send_key_down_up(event_code);
  }

  void cancel_selection()
  {
    InputConnection conn = _recv.getCurrentInputConnection();
    if (conn == null)
      return;
    ExtractedText et = get_cursor_pos(conn);
    if (et == null) return;
    final int curs = et.selectionStart;
    // Notify the receiver as Android's [onUpdateSelection] is not triggered.
    if (conn.setSelection(curs, curs))
      _recv.selection_state_changed(false);
  }


  boolean is_autocorrect_separator(char c)
  {
    switch (c)
    {
      case '.':
      case ',':
      case '!':
      case '?':
      case ';':
      case ':':
        return true;
      default:
        return false;
    }
  }

  private boolean should_normalize_prose_spacing()
  {
    return _config != null
      && _config.editor_config.should_use_sentence_assistance
      && !uses_termux_raw_events();
  }


  private boolean has_plain_space_before_cursor()
  {
    InputConnection conn = _recv.getCurrentInputConnection();
    if (conn == null)
      return false;
    CharSequence selection = conn.getSelectedText(0);
    if (selection != null && selection.length() != 0)
      return false;
    CharSequence before = conn.getTextBeforeCursor(1, 0);
    return before != null && " ".contentEquals(before);
  }

  private boolean is_double_space_period_candidate()
  {
    InputConnection conn = _recv.getCurrentInputConnection();
    if (conn == null)
      return false;
    CharSequence before = conn.getTextBeforeCursor(3, 0);
    if (before == null || before.length() < 2
        || before.charAt(before.length() - 1) != ' ')
      return false;
    int previous = Character.codePointBefore(before, before.length() - 1);
    return !Character.isWhitespace(previous)
      && (previous > Character.MAX_VALUE
        || !is_autocorrect_separator((char)previous));
  }

  private boolean replace_double_space_with_period()
  {
    if (!is_double_space_period_candidate()
        || !replace_recent_text(" ", ". "))
      return false;
    _autocap.text_replaced(1, ". ");
    _typedword.typed(". ");
    return true;
  }

  private void normalize_space_before_punctuation(String separator)
  {
    if (!should_normalize_prose_spacing() || separator.length() != 1
        || !is_autocorrect_separator(separator.charAt(0)))
      return;
    commit_pending_replacement();
    if (replace_recent_text(" ", ""))
      _autocap.text_replaced(1, "");
  }

  boolean should_try_autocorrect()
  {
    return _autocorrect_enabled
      && _config != null
      && _config.editor_config.should_autocorrect_words
      && !_typedword.is_selection_not_empty()
      && _typedword.cursor_relative() == 0;
  }

  boolean should_commit_typed_word()
  {
    return !_typedword.is_selection_not_empty()
      && _typedword.cursor_relative() == 0;
  }

  /** Whether readable editor text proves the tracked word is only a stale
      suffix or otherwise differs from the complete word at the cursor. */
  private boolean tracked_word_mismatches_editor(String word)
  {
    if (word.length() == 0 || uses_termux_raw_events())
      return false;
    InputConnection conn = _recv.getCurrentInputConnection();
    if (conn == null)
      return false;
    CharSequence before = conn.getTextBeforeCursor(word.length() + 2, 0);
    if (before == null || before.length() < word.length())
      return false;
    int word_start = before.length() - word.length();
    for (int i = 0; i < word.length(); ++i)
      if (before.charAt(word_start + i) != word.charAt(i))
        return true;
    if (word_start == 0)
      return false;
    int previous = Character.codePointBefore(before, word_start);
    return Character.isLetterOrDigit(previous)
      || previous == '\'' || previous == '’';
  }

  /** Whether the editor text around the cursor exactly matches the tracked
      word split at the tracked cursor offset. Verifies the prefix before the
      cursor, the remainder after it, and that a word boundary precedes the
      prefix — catching both a drifted cursor and a truncated tracked word,
      which a before-cursor-only suffix check misses. Returns [false] when the
      editor text cannot be read. */
  private boolean tracked_span_matches_editor(InputConnection conn,
      String word, int cur_rel)
  {
    if (word.length() == 0)
      return cur_rel == 0;
    int prefix_len = word.length() + cur_rel;
    if (prefix_len < 0 || prefix_len > word.length())
      return false;
    CharSequence before = conn.getTextBeforeCursor(prefix_len + 2, 0);
    if (before == null || before.length() < prefix_len)
      return false;
    int word_start = before.length() - prefix_len;
    for (int i = 0; i < prefix_len; ++i)
      if (before.charAt(word_start + i) != word.charAt(i))
        return false;
    if (word_start > 0)
    {
      int previous = Character.codePointBefore(before, word_start);
      if (Character.isLetterOrDigit(previous) || previous == '\''
          || previous == '’')
        return false;
    }
    CharSequence after = conn.getTextAfterCursor(
        word.length() - prefix_len, 0);
    if (after == null || after.length() < word.length() - prefix_len)
      return false;
    for (int i = prefix_len; i < word.length(); ++i)
      if (after.charAt(i - prefix_len) != word.charAt(i))
        return false;
    return true;
  }

  private boolean should_record_personalization()
  {
    return should_commit_typed_word() && should_use_personalization();
  }

  void handle_word_separator(String separator)
  {
    normalize_accidental_period_before_separator();
    normalize_space_before_punctuation(separator);
    if (_manual_correction != null
        && !manual_target_matches_snapshot(_typedword.snapshot()))
      _typedword.refresh_current_word();
    CurrentlyTypedWord.Snapshot snapshot = _typedword.snapshot();
    if (should_commit_typed_word()
        && tracked_word_mismatches_editor(snapshot.word))
    {
      _typedword.refresh_current_word();
      snapshot = _typedword.snapshot();
    }
    AppliedCorrection reverted =
      take_reverted_correction(snapshot, snapshot.word);
    // A short fragment left by a manual edit is a cross-boundary split; do not
    // learn it and skip the following word until the boundary is re-established.
    if (_manual_correction != null
        && manual_target_matches_snapshot(snapshot)
        && snapshot.word.length() < 3
        && _manual_correction.source.startsWith(snapshot.word)
        && !_manual_correction.source.equals(snapshot.word))
    {
      _current_request_key = null;
      if (_decoder_session != 0)
        _decoder.invalidate(_decoder_session);
      send_text(separator);
      clear_manual_correction();
      _skip_next_word_learning = true;
      return;
    }
    if (snapshot.completeness
        == CurrentlyTypedWord.WordCompleteness.INCOMPLETE)
    {
      _current_request_key = null;
      if (_decoder_session != 0)
        _decoder.invalidate(_decoder_session);
      send_text(separator);
      clear_manual_correction();
      _skip_next_word_learning = true;
      return;
    }
    Decoder.RequestKey key = _current_request_key;
    Decoder.Result result = key == null ? null : _decoder.current_result(key);
    /* What the user typed over an unwanted correction is final. */
    boolean try_autocorrect = should_try_autocorrect() && reverted == null;
    Decoder.Candidate correction = try_autocorrect && result != null
      ? result.autocorrection : null;
    if (should_preserve_short_all_caps_source(snapshot.word, correction))
      correction = null;
    if (should_preserve_manual_word_case(snapshot.word, correction))
      correction = null;
    boolean broad_or_unsafe_edit = _manual_correction != null
      && manual_target_matches_snapshot(snapshot)
      && plausible_correction_source(_manual_correction.source, snapshot.word) == null;
    boolean skip_learning = _skip_next_word_learning || broad_or_unsafe_edit;
    boolean should_record = should_record_personalization() && key != null
      && !skip_learning;
    SharedDecoder.CommitToken literal_token = should_record
      ? _decoder.prepare_commit(_decoder_session, key, snapshot.word, null)
      : null;
    SharedDecoder.CommitToken correction_token = null;
    /* An automatic correction is the keyboard's guess, not the user's choice:
       it advances context but must never become learned evidence. */
    if (should_record && correction != null)
      correction_token = correction.surface.equals(snapshot.word)
        ? literal_token
        : _decoder.prepare_commit(_decoder_session, key,
            correction.surface, null);
    /* Standalone "i" capitalizes even when the decoder proposes a generic
       correction (in/is/it); that correction is almost never intended for
       a single letter. */
    boolean should_capitalize_i = _config != null
      && _config.autocapitalisation
      && _config.editor_config.autocapitalise_standalone_i
      && should_commit_typed_word() && "i".equals(snapshot.word);
    SharedDecoder.CommitToken capitalized_token =
      should_record && should_capitalize_i
      ? _decoder.prepare_commit(_decoder_session, key, "I", null)
      : null;
    reject_reverted_correction(reverted, should_use_personalization());
    InputConnection conn = _recv.getCurrentInputConnection();
    int word_start = conn == null || snapshot.word.length() == 0
      ? -1 : correction_offset(conn, snapshot.word.length());
    if (word_start >= 0)
    {
      if (try_autocorrect && _manual_correction == null
          && !_autocap.has_manual_case_override_for_word())
        note_typed_word(snapshot.word, conn, word_start);
      else
        forget_typed_word(conn, word_start);
    }
    if (should_capitalize_i)
    {
      _current_request_key = null;
      if (replace_standalone_i(separator))
      {
        _autocap.text_replaced(1, "I" + separator);
        _typedword.typed(separator);
        commit_prepared(capitalized_token);
      }
      else if (send_text(separator))
        commit_prepared(literal_token);
    }
    else if (correction != null)
    {
      _current_request_key = null;
      if (commit_correction(correction.surface, separator,
            !correction.surface.equals(snapshot.word)))
      {
        if (correction.surface.equals(snapshot.word))
          commit_prepared(correction_token);
        else
        {
          note_applied_correction(snapshot.word, correction.surface,
              separator);
          stage_pending_replacement(correction_token, literal_token,
              snapshot.word, correction.surface, separator, false);
        }
      }
      else if (send_text(separator))
        commit_prepared(literal_token);
    }
    else if (try_autocorrect
        && !_autocap.has_manual_case_override_for_word()
        && stage_pending_autocorrect_boundary(
          snapshot, key, literal_token, separator, false))
    {
      // The literal separator is already visible; READY may safely refine it.
    }
    else
    {
      _current_request_key = null;
      if (send_text(separator))
        commit_prepared(literal_token);
    }

    if (!should_record && _pending_autocorrect_boundary == null
        && _decoder_session != 0)
      _decoder.invalidate(_decoder_session);
    clear_manual_correction();
    _skip_next_word_learning = false;
    check_context();
  }

  /** Implement autocorrect and optional double-space period insertion. */
  void handle_space_bar()
  {
    if (should_normalize_prose_spacing())
    {
      commit_pending_replacement();
      if (take_suggestion_space())
        return;
      if (has_plain_space_before_cursor()
          && _config != null && _config.double_space_period)
      {
        if (!is_double_space_period_candidate()
            || replace_double_space_with_period())
          return;
      }
    }
    handle_word_separator(" ");
  }

  void send_backspace()
  {
    _suggestion_space_cursor = -1;
    if (uses_termux_raw_events())
    {
      if (send_untracked_key_down_up(KeyEvent.KEYCODE_DEL))
      {
        _autocap.event_sent(KeyEvent.KEYCODE_DEL, 0);
        _typedword.raw_backspace();
      }
      return;
    }
    InputConnection conn = _recv.getCurrentInputConnection();
    if (EditorConfig.is_herdr_terminal_editor(
          _recv.getCurrentInputEditorInfo()))
    {
      if (conn != null)
        send_herdr_terminal_backspace(conn);
      return;
    }
    boolean deleted = false;
    String deferred_before = null;
    if (conn != null)
    {
      conn.beginBatchEdit();
      try
      {
        conn.finishComposingText();
        CharSequence selection = conn.getSelectedText(0);
        if (selection != null && selection.length() > 0)
          deleted = conn.commitText("", 1);
        else
        {
          String before = extracted_text_snapshot(conn);
          boolean accepted = delete_previous_codepoint(conn);
          String after = extracted_text_snapshot(conn);
          deleted = before == null || after == null
            ? accepted : !before.equals(after);
          if (!deleted && accepted && before != null && before.equals(after))
            deferred_before = before;
          if (!deleted && !accepted && before != null && before.equals(after))
          {
            boolean fallback_accepted = conn.deleteSurroundingText(1, 0);
            String fallback_after = extracted_text_snapshot(conn);
            deleted = fallback_after == null
              ? fallback_accepted : !after.equals(fallback_after);
          }
        }
      }
      finally
      {
        conn.endBatchEdit();
      }
    }
    if (deferred_before != null)
    {
      schedule_backspace_fallback(conn, deferred_before);
      return;
    }
    if (deleted)
    {
      record_backspace();
      return;
    }
    send_key_down_up(KeyEvent.KEYCODE_DEL);
  }

  private void cancel_pending_backspace_fallback()
  {
    ++_backspace_fallback_generation;
  }

  private void schedule_backspace_fallback(InputConnection conn,
      String before)
  {
    long generation = _backspace_fallback_generation;
    _recv.getHandler().postDelayed(() -> {
      if (generation != _backspace_fallback_generation
          || conn != _recv.getCurrentInputConnection())
        return;
      String after = extracted_text_snapshot(conn);
      if (after == null || !before.equals(after))
        record_backspace();
      else
        send_key_down_up(KeyEvent.KEYCODE_DEL);
    }, BACKSPACE_FALLBACK_DELAY_MS);
  }

  private String extracted_text_snapshot(InputConnection conn)
  {
    ExtractedTextRequest req = new ExtractedTextRequest();
    ExtractedText et = conn.getExtractedText(req, 0);
    if (et != null && et.text != null)
      return et.startOffset + ":" + et.selectionStart + ":" + et.selectionEnd
        + ":" + et.text.toString();
    CharSequence before = conn.getTextBeforeCursor(64, 0);
    CharSequence after = conn.getTextAfterCursor(1, 0);
    if (before == null && after == null)
      return null;
    return String.valueOf(before) + "|" + String.valueOf(after);
  }

  private boolean delete_previous_codepoint(InputConnection conn)
  {
    if (VERSION.SDK_INT >= VERSION_CODES.N)
      return conn.deleteSurroundingTextInCodePoints(1, 0);
    return delete_previous_codepoint_if_available(conn);
  }

  private boolean delete_previous_codepoint_if_available(InputConnection conn)
  {
    try
    {
      java.lang.reflect.Method method = conn.getClass().getMethod(
          "deleteSurroundingTextInCodePoints", int.class, int.class);
      return (Boolean)method.invoke(conn, 1, 0);
    }
    catch (Exception _e) { return false; }
  }

  private void record_backspace()
  {
    _autocap.event_sent(KeyEvent.KEYCODE_DEL, 0);
    if (_manual_correction == null)
    {
      _typedword.event_sent(KeyEvent.KEYCODE_DEL, 0);
      return;
    }
    InputConnection conn = _recv.getCurrentInputConnection();
    ExtractedText et = conn == null ? null : get_cursor_pos(conn);
    if (et == null || et.selectionStart != et.selectionEnd)
    {
      _typedword.event_sent(KeyEvent.KEYCODE_DEL, 0);
      return;
    }
    _preserve_manual_correction_transition = true;
    try
    {
      if (_typedword.is_selection_not_empty())
        _typedword.selection_updated(et.selectionStart, et.selectionStart,
            et.selectionEnd);
      else
        _typedword.refresh_current_word();
    }
    finally
    {
      _preserve_manual_correction_transition = false;
    }
  }

  void handle_backspace()
  {
    handle_backspace(false);
  }

  /** Commit an accepted correction, then perform ordinary Backspace. The
      ordered [BackspaceHook] list runs first; a hook that consumes the press
      skips the deletion. */
  void handle_backspace(boolean isRepeat)
  {
    if (consult_backspace_hooks(isRepeat))
      return;
    commit_pending_replacement();
    capture_manual_correction_source();
    send_backspace();
  }

  public static interface IReceiver
  {
    public void handle_event_key(KeyValue.Event ev);
    public void set_shift_state(boolean state, boolean lock);
    public void set_compose_pending(boolean pending);
    public void selection_state_changed(boolean selection_is_ongoing);
    public default void confirm_unlearn_word(String word,
        Runnable positive_action) {}
    public default boolean explicitly_teach_word(Decoder.RequestKey key,
        String word) { return false; }
    /** Confirmed-in-dialog teach: skips the stale is_current key guard. */
    public default boolean confirm_teach_word(Decoder.RequestKey key,
        String word) { return explicitly_teach_word(key, word); }
    public default boolean explicitly_set_replacement(
        String source, String target) { return false; }
    public default void review_unknown_word(String word,
        Runnable learn_action, Runnable best_match_action) {}
    public InputConnection getCurrentInputConnection();
    public EditorInfo getCurrentInputEditorInfo();
    public Handler getHandler();
  }

  class Autocapitalisation_callback implements Autocapitalisation.Callback
  {
    @Override
    public void update_shift_state(boolean should_enable, boolean should_disable)
    {
      if (should_enable)
        _recv.set_shift_state(true, false);
      else if (should_disable)
        _recv.set_shift_state(false, false);
    }

    @Override
    public boolean replace_recent_text(String expected_suffix,
        String replacement_suffix)
    {
      boolean replaced = KeyEventHandler.this.replace_recent_text(
          expected_suffix, replacement_suffix);
      if (replaced && expected_suffix.length() == replacement_suffix.length())
        _typedword.rewrite_current_suffix(expected_suffix, replacement_suffix);
      return replaced;
    }
  }

}
