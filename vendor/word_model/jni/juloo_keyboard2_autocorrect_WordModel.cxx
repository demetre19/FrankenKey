#include <jni.h>
#include <string>
#include <vector>

#include "../word_model.hpp"

static std::string string_of_java(JNIEnv *env, jstring str)
{
  char const *chars = env->GetStringUTFChars(str, nullptr);
  std::string out(chars == nullptr ? "" : chars);
  if (chars != nullptr)
    env->ReleaseStringUTFChars(str, chars);
  return out;
}

static std::vector<int> tokens_of_java(JNIEnv *env, WordModel const &model,
    jobjectArray words)
{
  std::vector<int> out;
  jsize count = env->GetArrayLength(words);
  for (jsize i = 0; i < count; i++)
  {
    jstring word = static_cast<jstring>(env->GetObjectArrayElement(words, i));
    out.push_back(model.token(string_of_java(env, word)));
    env->DeleteLocalRef(word);
  }
  return out;
}

extern "C" JNIEXPORT jlong JNICALL
Java_juloo_keyboard2_autocorrect_WordModel_load_1native(JNIEnv *env, jclass,
    jstring path)
{
  return reinterpret_cast<jlong>(
      WordModel::load(string_of_java(env, path).c_str()).release());
}

extern "C" JNIEXPORT void JNICALL
Java_juloo_keyboard2_autocorrect_WordModel_destroy_1native(JNIEnv *, jclass,
    jlong ptr)
{
  delete reinterpret_cast<WordModel*>(ptr);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_juloo_keyboard2_autocorrect_WordModel_knows_1native(JNIEnv *env, jclass,
    jlong ptr, jstring word)
{
  return reinterpret_cast<WordModel*>(ptr)->token(string_of_java(env, word))
    != WordModel::UNKNOWN;
}

extern "C" JNIEXPORT jint JNICALL
Java_juloo_keyboard2_autocorrect_WordModel_better_1option_1native(JNIEnv *env,
    jclass, jlong ptr, jobjectArray before, jstring typed,
    jobjectArray options, jobjectArray after, jfloat margin)
{
  WordModel const &model = *reinterpret_cast<WordModel*>(ptr);
  return model.better_option(tokens_of_java(env, model, before),
      model.token(string_of_java(env, typed)),
      tokens_of_java(env, model, options), tokens_of_java(env, model, after),
      margin);
}
