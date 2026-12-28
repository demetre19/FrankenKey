#include "word_model.hpp"

#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstring>

// Lets the compiler vectorize the sums below. No input is NaN or infinite.
#pragma clang fp reassociate(on) contract(fast)

namespace
{
  constexpr size_t MAX_FILE_BYTES = 32u << 20;
  constexpr int MAX_DIMENSION = 1 << 16;
  constexpr size_t HEADER_BYTES = 40;
  constexpr size_t CHECKSUM_BYTES = 8;
  constexpr uint32_t VERSION = 1;
  constexpr uint32_t INT8_WEIGHTS = 1;

  size_t padded(size_t bytes)
  {
    return (bytes + 15) / 16 * 16;
  }

  /** exp(x) to about one part in a million; the compiler can vectorize it,
      which the library function prevents. */
  inline float fast_exp(float x)
  {
    x = std::min(std::max(x, -80.f), 80.f) * 1.44269504f;
    float whole = std::floor(x);
    float rest = (x - whole) * 0.693147181f;
    float power = 1.f + rest * (1.f + rest * (0.5f + rest * (0.166666667f
        + rest * (0.0416666667f + rest * (0.00833333333f
        + rest * (0.00138888889f + rest * 0.000198412698f))))));
    int32_t bits = (static_cast<int32_t>(whole) + 127) << 23;
    float scale;
    std::memcpy(&scale, &bits, sizeof(scale));
    return power * scale;
  }

  inline float sigmoid(float x)
  {
    return 1.f / (1.f + fast_exp(-x));
  }

  inline float hyperbolic_tangent(float x)
  {
    return 2.f * sigmoid(2.f * x) - 1.f;
  }

  /** Log of the summed exponentials. */
  float log_total(std::vector<float> const &values)
  {
    float top = *std::max_element(values.begin(), values.end());
    float sum = 0.f;
    for (float value : values)
      sum += fast_exp(value - top);
    return top + std::log(sum);
  }
}

std::unique_ptr<WordModel> WordModel::load(char const *path)
{
  std::FILE *file = std::fopen(path, "rb");
  if (file == nullptr)
    return nullptr;
  std::unique_ptr<WordModel> model(new WordModel());
  bool complete = false;
  if (std::fseek(file, 0, SEEK_END) == 0)
  {
    long size = std::ftell(file);
    if (size > 0 && static_cast<size_t>(size) <= MAX_FILE_BYTES
        && std::fseek(file, 0, SEEK_SET) == 0)
    {
      model->_size = static_cast<size_t>(size);
      model->_data.resize((model->_size + 3) / 4);
      complete = std::fread(model->_data.data(), 1, model->_size, file)
        == model->_size;
    }
  }
  std::fclose(file);
  return complete && model->parse() ? std::move(model) : nullptr;
}

bool WordModel::parse()
{
  if (_size < HEADER_BYTES + CHECKSUM_BYTES)
    return false;
  char const *base = reinterpret_cast<char const *>(_data.data());
  uint32_t header[6];
  std::memcpy(header, base + 8, sizeof(header));
  if (std::memcmp(base, "SWKBNWP1", 8) != 0 || header[0] != VERSION
      || header[1] != INT8_WEIGHTS)
    return false;
  for (int i = 2; i < 5; i++)
    if (header[i] <= FIRST_WORD || header[i] > MAX_DIMENSION)
      return false;
  _vocabulary = header[2];
  _width = header[3];
  _hidden = header[4];
  size_t word_bytes = header[5];
  if (word_bytes > _size)
    return false;

  size_t gates = 4 * static_cast<size_t>(_hidden);
  auto matrix_bytes = [](size_t rows, size_t columns)
  {
    return padded(rows * columns) + rows * sizeof(float);
  };
  size_t expected = HEADER_BYTES + padded(word_bytes)
    + matrix_bytes(_vocabulary, _width) + _vocabulary * sizeof(float)
    + 2 * matrix_bytes(gates, _width) + gates * sizeof(float)
    + matrix_bytes(_width, _hidden) + CHECKSUM_BYTES;
  if (_size != expected)
    return false;
  uint64_t hash = 14695981039346656037u;
  for (size_t i = 0; i < _size - CHECKSUM_BYTES; i++)
    hash = (hash ^ static_cast<uint8_t>(base[i])) * 1099511628211u;
  uint64_t stored;
  std::memcpy(&stored, base + _size - CHECKSUM_BYTES, sizeof(stored));
  if (hash != stored)
    return false;

  size_t start = HEADER_BYTES;
  for (size_t i = HEADER_BYTES; i <= HEADER_BYTES + word_bytes; i++)
    if (i == HEADER_BYTES + word_bytes || base[i] == '\n')
    {
      _words.emplace_back(start, i - start);
      start = i + 1;
    }
  if (_words.size() + FIRST_WORD != static_cast<size_t>(_vocabulary))
    return false;
  _sorted.resize(_words.size());
  for (size_t i = 0; i < _sorted.size(); i++)
    _sorted[i] = static_cast<int>(i) + FIRST_WORD;
  std::sort(_sorted.begin(), _sorted.end(),
      [this](int a, int b) { return word(a) < word(b); });

  char const *at = base + HEADER_BYTES + padded(word_bytes);
  auto matrix = [&at](size_t rows, size_t columns)
  {
    Matrix out;
    out.weights = reinterpret_cast<int8_t const *>(at);
    at += padded(rows * columns);
    out.scales = reinterpret_cast<float const *>(at);
    at += rows * sizeof(float);
    out.columns = static_cast<int>(columns);
    return out;
  };
  auto floats = [&at](size_t count)
  {
    float const *out = reinterpret_cast<float const *>(at);
    at += count * sizeof(float);
    return out;
  };
  _embedding = matrix(_vocabulary, _width);
  _output_bias = floats(_vocabulary);
  _input = matrix(gates, _width);
  _recurrent = matrix(gates, _width);
  _gate_bias = floats(gates);
  _projection = matrix(_width, _hidden);
  return true;
}

std::string WordModel::word(int token) const
{
  if (token < FIRST_WORD || token >= _vocabulary)
    return std::string();
  auto const &span = _words[token - FIRST_WORD];
  return std::string(reinterpret_cast<char const *>(_data.data())
      + span.first, span.second);
}

int WordModel::token(std::string const &text) const
{
  auto found = std::lower_bound(_sorted.begin(), _sorted.end(), text,
      [this](int token, std::string const &value)
      { return word(token) < value; });
  return found != _sorted.end() && word(*found) == text ? *found : UNKNOWN;
}

WordModel::Input::Input(float const *vector, int columns)
  : values(columns)
{
  float top = 1e-9f;
  for (int i = 0; i < columns; i++)
    top = std::max(top, std::fabs(vector[i]));
  // The largest range whose sum of products still fits 32 bits.
  float range = std::min(32767.f,
      2147483000.f / (128.f * static_cast<float>(columns)) - 1.f);
  scale = top / range;
  for (int i = 0; i < columns; i++)
    values[i] = static_cast<int16_t>(std::lrintf(vector[i] / scale));
}

float WordModel::Matrix::dot(int row, Input const &input) const
{
  int8_t const *row_weights = weights + static_cast<size_t>(row) * columns;
  int16_t const *values = input.values.data();
  int32_t sum = 0;
  for (int i = 0; i < columns; i++)
    sum += static_cast<int32_t>(row_weights[i]) * values[i];
  return static_cast<float>(sum) * scales[row] * input.scale;
}

void WordModel::step(int token, State &state) const
{
  std::vector<float> embedded(_width);
  for (int i = 0; i < _width; i++)
    embedded[i] = _embedding.weights[static_cast<size_t>(token) * _width + i]
      * _embedding.scales[token];
  Input input(embedded.data(), _width);
  Input previous(state.output.data(), _width);
  std::vector<float> gates(4 * _hidden);
  for (int i = 0; i < 4 * _hidden; i++)
    gates[i] = _input.dot(i, input) + _recurrent.dot(i, previous)
      + _gate_bias[i];
  float const *enter = gates.data();
  float const *keep = enter + _hidden;
  float const *update = keep + _hidden;
  float const *emit = update + _hidden;
  float *cell = state.cell.data();
  std::vector<float> hidden(_hidden);
  for (int i = 0; i < _hidden; i++)
  {
    cell[i] = sigmoid(keep[i]) * cell[i]
      + sigmoid(enter[i]) * hyperbolic_tangent(update[i]);
    hidden[i] = sigmoid(emit[i]) * hyperbolic_tangent(cell[i]);
  }
  Input projected(hidden.data(), _hidden);
  for (int i = 0; i < _width; i++)
    state.output[i] = _projection.dot(i, projected);
}

WordModel::State WordModel::read(std::vector<int> const &tokens) const
{
  State state;
  state.output.assign(_width, 0.f);
  state.cell.assign(_hidden, 0.f);
  step(START, state);
  for (int token : tokens)
    step(token, state);
  return state;
}

std::vector<float> WordModel::log_probabilities(State const &state) const
{
  Input input(state.output.data(), _width);
  std::vector<float> out(_vocabulary);
  for (int i = 0; i < _vocabulary; i++)
    out[i] = _embedding.dot(i, input) + _output_bias[i];
  float total = log_total(out);
  for (float &value : out)
    value -= total;
  return out;
}

int WordModel::better_option(std::vector<int> const &before, int typed,
    std::vector<int> const &options, std::vector<int> const &after,
    float margin) const
{
  State context = read(before);
  std::vector<float> first = log_probabilities(context);
  // Every further word only lowers a score, so an option that falls to
  // [floor] can no longer win.
  auto score = [&](int option, float floor)
  {
    float total = first[option];
    State state = context;
    int token = option;
    for (int next : after)
    {
      if (total <= floor)
        break;
      step(token, state);
      total += log_probabilities(state)[next];
      token = next;
    }
    return total;
  };
  float best = score(typed, -INFINITY) + margin;
  int found = -1;
  for (size_t i = 0; i < options.size(); i++)
  {
    float total = score(options[i], best);
    if (total > best)
    {
      best = total;
      found = static_cast<int>(i);
    }
  }
  return found;
}
