package juloo.keyboard2.autocorrect;

import java.io.File;
import java.io.IOException;
import java.util.List;
import juloo.keyboard2.suggestions.ContextRepair;

/** JNI wrapper around the packaged next-word model. Confined to one thread. */
public final class WordModel implements ContextRepair.Model, AutoCloseable
{
  public static WordModel load(File file) throws IOException
  {
    long ptr = load_native(file.getAbsolutePath());
    if (ptr == 0)
      throw new IOException("Unreadable word model " + file);
    return new WordModel(ptr);
  }

  @Override
  public boolean knows(String word)
  {
    return knows_native(_ptr, key(word));
  }

  @Override
  public int better_option(List<String> before, String typed,
      List<String> options, List<String> after, float margin)
  {
    return better_option_native(_ptr, keys(before), key(typed), keys(options),
        keys(after), margin);
  }

  @Override
  public void close()
  {
    if (_ptr != 0)
    {
      destroy_native(_ptr);
      _ptr = 0;
    }
  }

  private long _ptr;

  private WordModel(long ptr)
  {
    _ptr = ptr;
  }

  /** The model's word list leaves apostrophes out. */
  private static String key(String word)
  {
    return word.replace("'", "");
  }

  private static String[] keys(List<String> words)
  {
    String[] out = new String[words.size()];
    for (int i = 0; i < out.length; i++)
      out[i] = key(words.get(i));
    return out;
  }

  static
  {
    System.loadLibrary("word_model_java");
  }

  private static native long load_native(String path);
  private static native void destroy_native(long ptr);
  private static native boolean knows_native(long ptr, String word);
  private static native int better_option_native(long ptr, String[] before,
      String typed, String[] options, String[] after, float margin);
}
