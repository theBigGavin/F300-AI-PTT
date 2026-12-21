// Test-only Piper/VITS stage profiler using the production ONNX Runtime shared library.
#include <onnxruntime_cxx_api.h>

#include <algorithm>
#include <chrono>
#include <cstdint>
#include <cstdlib>
#include <iostream>
#include <sstream>
#include <string>
#include <vector>

using Clock = std::chrono::steady_clock;

int main(int argc, char** argv) {
    if (argc < 5 || argc > 7) {
        std::cerr << "Usage: piper_profiler MODEL THREADS TOKENS_CSV [REPEATS] [PROFILE_PREFIX] [MODEL_NAME]\n";
        return 2;
    }
    try {
        const std::string model = argv[1];
        const int threads = std::max(1, std::min(4, std::stoi(argv[2])));
        std::vector<int64_t> tokens;
        std::stringstream csv(argv[3]);
        std::string item;
        while (std::getline(csv, item, ',')) if (!item.empty()) tokens.push_back(std::stoll(item));
        const int repeats = argc >= 5 ? std::max(1, std::stoi(argv[4])) : 2;
        const std::string profile = argc >= 6 ? argv[5] : "";
        const std::string model_name = argc >= 7 ? argv[6] : "en_US-lessac-low.onnx";

        auto start = Clock::now();
        Ort::Env env(ORT_LOGGING_LEVEL_WARNING, "piper-profiler");
        Ort::SessionOptions options;
        options.SetIntraOpNumThreads(threads);
        options.SetInterOpNumThreads(threads);
        options.SetGraphOptimizationLevel(GraphOptimizationLevel::ORT_ENABLE_ALL);
        if (!profile.empty()) options.EnableProfiling(profile.c_str());
        Ort::Session session(env, model.c_str(), options);
        const int64_t init_ms = std::chrono::duration_cast<std::chrono::milliseconds>(Clock::now() - start).count();

        Ort::AllocatorWithDefaultOptions allocator;
        std::vector<std::string> input_names_storage;
        for (size_t i = 0; i < session.GetInputCount(); ++i) {
            input_names_storage.emplace_back(session.GetInputNameAllocated(i, allocator).get());
        }
        std::vector<std::string> output_names_storage;
        for (size_t i = 0; i < session.GetOutputCount(); ++i) {
            output_names_storage.emplace_back(session.GetOutputNameAllocated(i, allocator).get());
        }
        std::vector<const char*> input_names;
        for (const auto& name : input_names_storage) input_names.push_back(name.c_str());
        std::vector<const char*> output_names;
        for (const auto& name : output_names_storage) output_names.push_back(name.c_str());
        std::cerr << "inputs=";
        for (const auto& n : input_names_storage) std::cerr << n << ",";
        std::cerr << " outputs=";
        for (const auto& n : output_names_storage) std::cerr << n << ",";
        std::cerr << " tokens=" << tokens.size() << "\n";

        auto memory = Ort::MemoryInfo::CreateCpu(OrtArenaAllocator, OrtMemTypeDefault);
        const int64_t batch = 1;
        const int64_t length = static_cast<int64_t>(tokens.size());
        int64_t input_length = length;
        int64_t length_shape[1] = {1};
        int64_t shape[2] = {batch, length};
        float scales[3] = {0.667f, 1.0f, 0.8f};
        int64_t scale_shape[1] = {3};
        std::vector<int64_t> times;
        std::vector<int64_t> sizes;
        for (int run = 0; run < repeats; ++run) {
            std::vector<int64_t> token_copy = tokens;
            std::vector<Ort::Value> inputs;
            inputs.push_back(Ort::Value::CreateTensor<int64_t>(memory, token_copy.data(), token_copy.size(), shape, 2));
            if (input_names.size() >= 2) {
                inputs.push_back(Ort::Value::CreateTensor<int64_t>(memory, &input_length, 1, length_shape, 1));
            }
            if (input_names.size() >= 3) {
                inputs.push_back(Ort::Value::CreateTensor<float>(memory, scales, 3, scale_shape, 1));
            }
            start = Clock::now();
            auto outputs = session.Run(Ort::RunOptions{nullptr}, input_names.data(), inputs.data(), inputs.size(), output_names.data(), 1);
            times.push_back(std::chrono::duration_cast<std::chrono::milliseconds>(Clock::now() - start).count());
            auto info = outputs[0].GetTensorTypeAndShapeInfo();
            sizes.push_back(static_cast<int64_t>(info.GetElementCount()));
        }
        std::cout << "{\"model\":\"" << model_name << "\",\"threads\":" << threads << ",\"tokens\":" << tokens.size()
                  << ",\"initMs\":" << init_ms << ",\"timesMs\":[";
        for (size_t i = 0; i < times.size(); ++i) { if (i) std::cout << ','; std::cout << times[i]; }
        std::cout << "],\"samples\":[";
        for (size_t i = 0; i < sizes.size(); ++i) { if (i) std::cout << ','; std::cout << sizes[i]; }
        std::cout << "]}\n";
        if (!profile.empty()) {
            auto p = session.EndProfilingAllocated(allocator);
            std::cerr << "PROFILE=" << p.get() << "\n";
        }
    } catch (const std::exception& e) {
        std::cerr << "ERROR: " << e.what() << "\n";
        return 1;
    }
    return 0;
}
