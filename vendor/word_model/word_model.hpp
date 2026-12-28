#pragma once

#include <cstdint>
#include <memory>
#include <string>
#include <vector>

/**
 * Reader for the packaged next-word model: a one-layer LSTM with a projected
 * state and 8-bit weights. Reads whole sentences and keeps nothing between
 * calls. The layout is described in
 * assets/language_packs/shared/NOTICE.word-model.txt.
 */
class WordModel
{
public:
  /** Null when [path] is missing, damaged or of another version. */
  static std::unique_ptr<WordModel> load(char const *path);

  /** Token of a lowercase word without apostrophes; UNKNOWN when absent. */
  int token(std::string const &word) const;
  std::string word(int token) const;

  /** Index of the option that fits between [before] (from the sentence start)
      and [after] best, when its log-probability beats [typed] by more than
      [margin]; -1 otherwise. Every token must come from token(). */
  int better_option(std::vector<int> const &before, int typed,
      std::vector<int> const &options, std::vector<int> const &after,
      float margin) const;

  static constexpr int UNKNOWN = 0;
  static constexpr int START = 1;
  static constexpr int FIRST_WORD = 3;

private:
  /** A vector rounded to 16 bits. */
  struct Input
  {
    Input(float const *vector, int columns);

    std::vector<int16_t> values;
    float scale;
  };

  /** 8-bit rows, each with its own scale. */
  struct Matrix
  {
    int8_t const *weights;
    float const *scales;
    int columns;

    float dot(int row, Input const &input) const;
  };

  struct State
  {
    std::vector<float> output;
    std::vector<float> cell;
  };

  bool parse();
  State read(std::vector<int> const &tokens) const;
  void step(int token, State &state) const;
  std::vector<float> log_probabilities(State const &state) const;

  /** 4-byte units keep the float tables aligned. */
  std::vector<uint32_t> _data;
  size_t _size = 0;
  int _vocabulary = 0;
  int _width = 0;
  int _hidden = 0;
  std::vector<std::pair<uint32_t, uint32_t>> _words;
  std::vector<int> _sorted;
  Matrix _embedding = {};
  float const *_output_bias = nullptr;
  Matrix _input = {};
  Matrix _recurrent = {};
  float const *_gate_bias = nullptr;
  Matrix _projection = {};
};
