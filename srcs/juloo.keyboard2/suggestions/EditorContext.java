package juloo.keyboard2.suggestions;

import android.text.InputType;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import java.util.Locale;

/**
 * Immutable snapshot of the editor an IME request was made for.
 *
 * Filled on the main thread at request time and carried with the request so
 * worker-side [CandidateSource]s see the exact editor the candidates will be
 * shown in. Derives its classification from the same [EditorInfo] the
 * decoder's [EditorConfig] decisions already use; it does not reimplement
 * typing-assistance policy.
 */
public final class EditorContext
{
  public static enum EditorClass
  {
    PROSE,
    EMAIL,
    URI,
    SEARCH,
    TERMINAL,
    OTHER
  }

  public final EditorClass editorClass;
  public final boolean noPersonalizedLearning;
  /** Up to 256 UTF-16 units of text before the cursor. Never null. */
  public final String textBeforeCursor;
  /** False when the editor did not return the text before the cursor. */
  final boolean readable;
  /** Up to 64 UTF-16 units of text after the cursor. Never null. */
  public final String textAfterCursor;
  /** Might be null when no subtype locale is selected. */
  public final Locale locale;

  static final int BEFORE_LIMIT = 256;
  static final int AFTER_LIMIT = 64;

  public static final EditorContext EMPTY = new EditorContext(
      EditorClass.OTHER, false, null, null, null);

  public EditorContext(EditorClass editorClass_, boolean noPersonalizedLearning_,
      String textBeforeCursor_, String textAfterCursor_, Locale locale_)
  {
    editorClass = editorClass_;
    noPersonalizedLearning = noPersonalizedLearning_;
    readable = textBeforeCursor_ != null;
    textBeforeCursor = textBeforeCursor_ == null ? "" : textBeforeCursor_;
    textAfterCursor = textAfterCursor_ == null ? "" : textAfterCursor_;
    locale = locale_;
  }

  /** This context once [text] is inserted at the cursor. */
  public EditorContext with_inserted(String text)
  {
    return readable ? new EditorContext(editorClass, noPersonalizedLearning,
        textBeforeCursor + text, textAfterCursor, locale) : this;
  }

  /**
   * The two words before the one being typed, as {prior, previous}, each null
   * when a sentence break or unknown text comes first. Null when this editor
   * cannot tell (unreadable, or holds no running text), so callers keep the
   * context they tracked.
   */
  String[] words_before(String typed)
  {
    if (!readable || !holds_running_text())
      return null;
    int end = typed_start(typed);
    if (end < 0)
      return null;
    int previousEnd = skip_word_gap(end);
    int previousStart = word_start(previousEnd);
    if (previousStart == previousEnd)
      return new String[] { null, null };
    int priorEnd = skip_word_gap(previousStart);
    int priorStart = priorEnd == previousStart
      ? priorEnd : word_start(priorEnd);
    return new String[] {
      priorStart == priorEnd ? null : context_word(priorStart, priorEnd),
      context_word(previousStart, previousEnd) };
  }

  /** True when text precedes the word being typed. */
  boolean has_text_before(String typed)
  {
    int end = holds_running_text() ? typed_start(typed) : -1;
    return end > 0 && textBeforeCursor.substring(0, end).trim().length() > 0;
  }

  boolean holds_running_text()
  {
    return editorClass != EditorClass.TERMINAL
      && editorClass != EditorClass.EMAIL && editorClass != EditorClass.URI;
  }

  private int typed_start(String typed)
  {
    return textBeforeCursor.endsWith(typed)
      ? textBeforeCursor.length() - typed.length() : -1;
  }

  private String context_word(int start, int end)
  {
    return Decoder.normalize_correction_text(
        textBeforeCursor.substring(start, end).replace('\u2019', '\''));
  }

  private int skip_word_gap(int end)
  {
    while (end > 0
        && is_word_gap(textBeforeCursor.charAt(end - 1)))
      end--;
    return end;
  }

  private int word_start(int end)
  {
    int start = end;
    while (start > 0 && is_word_char(textBeforeCursor.charAt(start - 1)))
      start--;
    return start;
  }

  /** Separates words without ending the sentence. */
  static boolean is_word_gap(char c)
  {
    return " \t\u00a0,\"()-\u201c\u201d".indexOf(c) >= 0;
  }

  static boolean is_word_char(char c)
  {
    return Character.isLetterOrDigit(c) || Character.isSurrogate(c)
      || c == '\'' || c == '\u2019'
      || Character.getType(c) == Character.NON_SPACING_MARK;
  }

  /** Read the editor state. Must be called on the IME main thread. */
  public static EditorContext capture(EditorInfo info, InputConnection conn,
      Locale locale)
  {
    EditorClass cls = classify(info);
    boolean noLearning = info != null
      && (info.imeOptions
        & EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0;
    CharSequence before = null;
    CharSequence after = null;
    if (conn != null)
    {
      before = conn.getTextBeforeCursor(BEFORE_LIMIT, 0);
      after = conn.getTextAfterCursor(AFTER_LIMIT, 0);
    }
    return new EditorContext(cls, noLearning,
        before == null ? null : before.toString(),
        after == null ? "" : after.toString(), locale);
  }

  static EditorClass classify(EditorInfo info)
  {
    if (info == null)
      return EditorClass.OTHER;
    if ((info.inputType & InputType.TYPE_MASK_CLASS)
        == InputType.TYPE_NULL)
      return EditorClass.TERMINAL;
    if ((info.inputType & InputType.TYPE_MASK_CLASS)
        != InputType.TYPE_CLASS_TEXT)
      return EditorClass.OTHER;
    switch (info.inputType & InputType.TYPE_MASK_VARIATION)
    {
      case InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS:
      case InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS:
        return EditorClass.EMAIL;
      case InputType.TYPE_TEXT_VARIATION_URI:
        return EditorClass.URI;
      case InputType.TYPE_TEXT_VARIATION_FILTER:
        return EditorClass.SEARCH;
      case InputType.TYPE_TEXT_VARIATION_NORMAL:
      case InputType.TYPE_TEXT_VARIATION_LONG_MESSAGE:
      case InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE:
      case InputType.TYPE_TEXT_VARIATION_PERSON_NAME:
      case InputType.TYPE_TEXT_VARIATION_POSTAL_ADDRESS:
      case InputType.TYPE_TEXT_VARIATION_EMAIL_SUBJECT:
      case InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT:
      case InputType.TYPE_TEXT_VARIATION_PHONETIC:
        return EditorClass.PROSE;
      default:
        return EditorClass.OTHER;
    }
  }
}
