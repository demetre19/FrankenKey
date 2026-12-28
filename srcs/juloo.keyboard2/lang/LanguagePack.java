package juloo.keyboard2.lang;

import java.io.File;

/** Files that make up one typing-assistance language pack. */
public final class LanguagePack
{
  public final String id;
  public final File root;
  public final File hunspell_aff;
  public final File hunspell_dic;
  public final File suggestions;
  public final File next_words;
  /** Optional 8-bit unigram table aligned to the bundled Cdict. */
  public final File word_frequencies;
  /** Optional ranked next-word table aligned to the bundled Cdict. */
  public final File word_bigrams;
  /** Optional next-word context table with its own word list. */
  public final File context_words;
  /** Optional sentence model shared by every English pack. */
  public final File word_model;

  LanguagePack(String id, File root, File hunspell_aff, File hunspell_dic,
      File suggestions, File next_words)
  {
    this(id, root, hunspell_aff, hunspell_dic, suggestions, next_words, null,
        null, null, null);
  }

  LanguagePack(String id, File root, File hunspell_aff, File hunspell_dic,
      File suggestions, File next_words, File word_frequencies,
      File word_bigrams, File context_words, File word_model)
  {
    this.id = id;
    this.root = root;
    this.hunspell_aff = hunspell_aff;
    this.hunspell_dic = hunspell_dic;
    this.suggestions = suggestions;
    this.next_words = next_words;
    this.word_frequencies = word_frequencies;
    this.word_bigrams = word_bigrams;
    this.context_words = context_words;
    this.word_model = word_model;
  }
}
