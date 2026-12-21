// ARMv7 device harness for deterministic single-operator ConvTranspose checks.
// Test-only tool: loads a small ONNX model, runs one input tensor and writes the
// raw FP32 output for comparison against a desktop ONNX Runtime reference.
#include <onnxruntime_cxx_api.h>

#include <algorithm>
#include <chrono>
#include <cstdint>
#include <fstream>
#include <iostream>
#include <string>
#include <vector>

using Clock = std::chrono::steady_clock;

static std::vector<uint8_t> ReadAll(const std::string& path) {
  std::ifstream stream(path, std::ios::binary | std::ios::ate);
  if (!stream) throw std::runtime_error("cannot open " + path);
  const std::streamsize size = stream.tellg();
  stream.seekg(0);
  std::vector<uint8_t> data(static_cast<size_t>(size));
  if (size > 0 && !stream.read(reinterpret_cast<char*>(data.data()), size)) {
    throw std::runtime_error("cannot read " + path);
  }
  return data;
}

int main(int argc, char** argv) {
  if (argc < 4) {
    std::cerr << "Usage: conv_transpose_verifier MODEL INPUT_F32 OUTPUT_F32 [THREADS] [REPEATS]\n";
    return 2;
  }
  try {
    const std::string model_path = argv[1];
    const std::string input_path = argv[2];
    const std::string output_path = argv[3];
    const int threads = argc >= 5 ? std::max(1, std::min(8, std::stoi(argv[4]))) : 4;
    const int repeats = argc >= 6 ? std::max(1, std::stoi(argv[5])) : 1;
    const auto input_bytes = ReadAll(input_path);
    if (input_bytes.empty() || input_bytes.size() % sizeof(float) != 0) {
      throw std::runtime_error("input must be raw FP32");
    }
    std::vector<float> input(reinterpret_cast<const float*>(input_bytes.data()),
                             reinterpret_cast<const float*>(input_bytes.data()) +
                                 input_bytes.size() / sizeof(float));

    Ort::Env env(ORT_LOGGING_LEVEL_WARNING, "f300-convt-verify");
    Ort::SessionOptions options;
    options.SetIntraOpNumThreads(threads);
    options.SetInterOpNumThreads(threads);
    options.SetGraphOptimizationLevel(GraphOptimizationLevel::ORT_ENABLE_ALL);
    Ort::Session session(env, model_path.c_str(), options);
    Ort::AllocatorWithDefaultOptions allocator;
    auto input_name = session.GetInputNameAllocated(0, allocator);
    auto output_name = session.GetOutputNameAllocated(0, allocator);
    auto input_info = session.GetInputTypeInfo(0).GetTensorTypeAndShapeInfo();
    if (input_info.GetElementType() != ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT) {
      throw std::runtime_error("only FP32 input supported");
    }
    const auto input_shape = input_info.GetShape();
    int64_t input_count = 1;
    for (auto dim : input_shape) {
      if (dim <= 0) throw std::runtime_error("input shape must be static");
      input_count *= dim;
    }
    if (static_cast<size_t>(input_count) != input.size()) {
      throw std::runtime_error("input element count mismatch");
    }
    auto memory = Ort::MemoryInfo::CreateCpu(OrtArenaAllocator, OrtMemTypeDefault);
    std::vector<float> output;
    std::vector<int64_t> output_shape;
    std::vector<int64_t> times;
    for (int run = 0; run < repeats; ++run) {
      // Recreate the value each iteration: some ORT versions expose reusable buffers.
     	input.clear();
      input.resize(input_count);
      const float* source = reinterpret_cast<const float*>(input_bytes.data());
      std::copy(source, source + input_count, input.begin());
      Ort::Value input_tensor = Ort::Value::CreateTensor<float>(
          memory, input.data(), input.size(), input_shape.data(), input_shape.size());
      const char* input_names[] = {input_name.get()};
      const char* output_names[] = {output_name.get()};
      const auto started = Clock::now();
      auto outputs = session.Run(Ort::RunOptions{nullptr}, input_names, &input_tensor, 1,
                                 output_names, 1);
      const auto elapsed = std::chrono::duration_cast<std::chrono::microseconds>(Clock::now() - started).count();
      times.push_back(elapsed);
      auto info = outputs[0].GetTensorTypeAndShapeInfo();
      if (info.GetElementType() != ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT) {
        throw std::runtime_error("only FP32 output supported");
      }
      output_shape = info.GetShape();
      const size_t count = info.GetElementCount();
      const float* data = outputs[0].GetTensorMutableData<float>();
      output.assign(data, data + count);
    }
    std::ofstream out(output_path, std::ios::binary);
    if (!out) throw std::runtime_error("cannot write " + output_path);
    out.write(reinterpret_cast<const char*>(output.data()), static_cast<std::streamsize>(output.size() * sizeof(float)));
    out.close();
    std::cout << "{\"model\":\"" << model_path << "\",\"threads\":" << threads << ",\"shape\":[";
    for (size_t i = 0; i < output_shape.size(); ++i) {
      if (i) std::cout << ',';
      std::cout << output_shape[i];
    }
    std::cout << "],\"elements\":" << output.size() << ",\"timesUs\":[";
    for (size_t i = 0; i < times.size(); ++i) {
      if (i) std::cout << ',';
      std::cout << times[i];
    }
    std::cout << "]}\n";
  } catch (const std::exception& error) {
    std::cerr << "ERROR: " << error.what() << "\n";
    return 1;
  }
  return 0;
}
