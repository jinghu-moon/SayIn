#include <jni.h>
#include "ggml-backend.h"
#include "llama.h"
#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstdint>
#include <cstdio>
#include <memory>
#include <mutex>
#include <stdexcept>
#include <string>
#include <sys/stat.h>
#include <unistd.h>
#include <vector>

namespace {
using Clock = std::chrono::steady_clock;
enum Status { Complete, Cancelled, Truncated, Error, InputTooLong, Timeout };
struct Session {
    std::atomic<bool> cancelled{false};
    llama_model * model = nullptr;
    int threads = 4;
    ~Session() { if (model) llama_model_free(model); }
};
struct Events {
    JNIEnv * env;
    jobject target;
    jmethodID progress;
    jmethodID piece;
    jmethodID stage;
    bool failed = false;
    Events(JNIEnv * e, jobject t) : env(e), target(t) {
        auto cls = env->GetObjectClass(t);
        progress = env->GetMethodID(cls, "progress", "(F)V");
        piece = env->GetMethodID(cls, "piece", "([B)V");
        stage = env->GetMethodID(cls, "stage", "(I)V");
        env->DeleteLocalRef(cls);
    }
    void check() { if (env->ExceptionCheck()) { env->ExceptionClear(); failed = true; } }
};
struct Loading { Session * session; Events * events; };
bool load_progress(float value, void * opaque) {
    auto & state = *static_cast<Loading *>(opaque);
    if (state.session->cancelled.load()) return false;
    state.events->env->CallVoidMethod(state.events->target, state.events->progress, value);
    state.events->check();
    return !state.events->failed && !state.session->cancelled.load();
}
struct Abort { Session * session; Clock::time_point deadline; };
bool abort_decode(void * opaque) {
    auto & state = *static_cast<Abort *>(opaque);
    return state.session->cancelled.load() || Clock::now() >= state.deadline;
}
Session * session(jlong handle) { return reinterpret_cast<Session *>(handle); }
std::string bytes(JNIEnv * env, jbyteArray array) {
    const auto size = env->GetArrayLength(array);
    std::string out(static_cast<size_t>(size), '\0');
    env->GetByteArrayRegion(array, 0, size, reinterpret_cast<jbyte *>(out.data()));
    return out;
}
jbyteArray byte_array(JNIEnv * env, const std::string & value) {
    auto result = env->NewByteArray(static_cast<jsize>(value.size()));
    if (result) env->SetByteArrayRegion(result, 0, static_cast<jsize>(value.size()), reinterpret_cast<const jbyte *>(value.data()));
    return result;
}
std::vector<llama_token> tokenize(const llama_vocab * vocab, const std::string & text, bool special) {
    int count = llama_tokenize(vocab, text.data(), static_cast<int32_t>(text.size()), nullptr, 0, false, special);
    if (count == 0) return {};
    if (count > 0) throw std::runtime_error("tokenizer");
    std::vector<llama_token> result(static_cast<size_t>(-count));
    count = llama_tokenize(vocab, text.data(), static_cast<int32_t>(text.size()), result.data(), static_cast<int32_t>(result.size()), false, special);
    if (count < 0) throw std::runtime_error("tokenizer");
    result.resize(static_cast<size_t>(count));
    return result;
}
void append(std::vector<llama_token> & to, const std::vector<llama_token> & from) { to.insert(to.end(), from.begin(), from.end()); }
Status finish_loading(Session & s, const std::string & architecture, int threads) {
    if (s.model) {
        char actual[64]{};
        if (llama_model_meta_val_str(s.model, "general.architecture", actual, sizeof(actual)) > 0 &&
            architecture == actual && !s.cancelled.load()) {
            s.threads = threads;
            return Complete;
        }
        llama_model_free(s.model);
        s.model = nullptr;
    }
    return s.cancelled.load() ? Cancelled : Error;
}
int64_t micros(Clock::time_point start) { return std::chrono::duration_cast<std::chrono::microseconds>(Clock::now() - start).count(); }
struct Result {
    int status = Error;
    std::string output;
    int source_tokens = 0, prompt_tokens = 0, generated_tokens = 0;
    int64_t prefill_us = 0, first_us = 0, total_us = 0;
};
jobject java_result(JNIEnv * env, const Result & r) {
    auto cls = env->FindClass("seeyuer/sayin/translation/NativeResult");
    auto ctor = env->GetMethodID(cls, "<init>", "(I[BIIIJJJ)V");
    auto output = byte_array(env, r.output);
    auto result = env->NewObject(cls, ctor, r.status, output, r.source_tokens, r.prompt_tokens, r.generated_tokens,
                                static_cast<jlong>(r.prefill_us), static_cast<jlong>(r.first_us), static_cast<jlong>(r.total_us));
    env->DeleteLocalRef(output);
    env->DeleteLocalRef(cls);
    return result;
}
// Text tokens use one position per token, including in M-RoPE models.
void fill(llama_batch_ext * batch, const llama_token * tokens, int count, int offset) {
    llama_batch_ext_clear(batch);
    for (int i = 0; i < count; ++i) {
        const auto index = llama_batch_ext_add_token(batch, 0, tokens[i]);
        const llama_pos pos = offset + i;
        if (index < 0 || !llama_batch_ext_set_pos(batch, index, &pos)) throw std::runtime_error("batch");
    }
    if (!llama_batch_ext_set_output_logits(batch, count - 1, true)) throw std::runtime_error("logits");
}
bool is_control(const llama_vocab * vocab, llama_token token) {
    const auto type = llama_vocab_get_attr(vocab, token);
    return llama_vocab_is_eog(vocab, token) ||
        (type & (LLAMA_TOKEN_ATTR_CONTROL | LLAMA_TOKEN_ATTR_USER_DEFINED | LLAMA_TOKEN_ATTR_UNKNOWN));
}

std::vector<llama_token> plain_tokens(const llama_vocab * vocab, const std::string & text) {
    auto tokens = tokenize(vocab, text, false);
    std::vector<llama_token> result;
    for (const auto token : tokens) {
        if (!is_control(vocab, token)) {
            result.push_back(token);
            continue;
        }
        // Some chat vocabularies still recognize USER_DEFINED with parse_special=false.
        // Split only those literals into Unicode scalars to preserve their spelling.
        const std::string literal = llama_vocab_get_text(vocab, token);
        for (size_t pos = 0; pos < literal.size();) {
            const auto start = pos++;
            while (pos < literal.size() && (static_cast<unsigned char>(literal[pos]) & 0xc0) == 0x80) ++pos;
            const auto ordinary = tokenize(vocab, literal.substr(start, pos - start), false);
            if (ordinary.empty() || std::any_of(ordinary.begin(), ordinary.end(),
                    [vocab](llama_token item) { return is_control(vocab, item); })) {
                throw std::runtime_error("unrepresentable text token");
            }
            append(result, ordinary);
        }
    }
    return result;
}

Result generate(Session & s, const std::vector<std::string> & segments, const std::vector<jboolean> & trusted,
                bool add_bos, int source_limit, int context_limit, int limit, int timeout_ms,
                bool strict, bool measure_only, const std::vector<std::string> & stops, Events & events) {
    Result r;
    const auto start = Clock::now();
    Abort abort{&s, start + std::chrono::milliseconds(timeout_ms)};
    auto stopped = [&]() { return s.cancelled.load() ? Cancelled : (Clock::now() >= abort.deadline ? Timeout : Error); };
    if (!s.model || segments.empty() || context_limit < 1 || limit < 1 || timeout_ms < 1) return r;
    const auto * vocab = llama_model_get_vocab(s.model);
    std::vector<llama_token> stop_tokens;
    for (const auto & marker : stops) {
        const auto tokens = tokenize(vocab, marker, true);
        if (tokens.size() != 1 || !llama_vocab_is_eog(vocab, tokens.front())) return r;
        stop_tokens.push_back(tokens.front());
    }
    const auto context_size = std::min(context_limit, llama_model_n_ctx_train(s.model));
    if (context_size < 1) return r;
    std::vector<llama_token> prompt;
    if (add_bos && llama_vocab_get_add_bos(vocab)) prompt.push_back(llama_vocab_bos(vocab));
    for (size_t i = 0; i < segments.size(); ++i) {
        if (abort_decode(&abort)) { r.status = stopped(); return r; }
        if (segments[i].size() > 256000) return r;
        const auto tokens = strict && !trusted[i] ? plain_tokens(vocab, segments[i])
                                                  : tokenize(vocab, segments[i], trusted[i]);
        if (!trusted[i]) r.source_tokens += static_cast<int>(tokens.size());
        append(prompt, tokens);
    }
    r.prompt_tokens = static_cast<int>(prompt.size());
    if (prompt.empty()) return r;
    if (r.source_tokens > source_limit || limit > context_size - r.prompt_tokens) {
        r.status = InputTooLong;
        return r;
    }
    if (measure_only) { r.status = Complete; return r; }
    if (abort_decode(&abort)) { r.status = stopped(); return r; }
    auto params = llama_context_default_params();
    params.n_ctx = context_size; params.n_batch = 256; params.n_ubatch = 128;
    params.n_threads = s.threads; params.n_threads_batch = s.threads;
    params.abort_callback = abort_decode; params.abort_callback_data = &abort;
    params.no_perf = true;
    std::unique_ptr<llama_context, decltype(&llama_free)> context(llama_init_from_model(s.model, params), llama_free);
    if (!context) return r;
    std::unique_ptr<llama_batch_ext, decltype(&llama_batch_ext_free)> batch(llama_batch_ext_init(context.get()), llama_batch_ext_free);
    std::unique_ptr<llama_sampler, decltype(&llama_sampler_free)> sampler(llama_sampler_init_greedy(), llama_sampler_free);
    if (!batch || !sampler) return r;
    int pos = 0;
    events.env->CallVoidMethod(events.target, events.stage, 0); events.check();
    if (events.failed) return r;
    for (; pos < r.prompt_tokens; ) {
        if (abort_decode(&abort)) { r.status = stopped(); r.total_us = micros(start); return r; }
        const int count = std::min(256, r.prompt_tokens - pos);
        fill(batch.get(), prompt.data() + pos, count, pos);
        if (llama_process(context.get(), LLAMA_PROCESS_TYPE_DECODE, batch.get()) != 0) { r.status = stopped(); r.total_us = micros(start); return r; }
        pos += count;
    }
    r.prefill_us = micros(start);
    events.env->CallVoidMethod(events.target, events.stage, 1); events.check();
    if (events.failed) return r;
    r.status = Truncated;
    for (int i = 0; i < limit; ++i) {
        if (abort_decode(&abort)) { r.status = stopped(); break; }
        const auto token = llama_sampler_sample(sampler.get(), context.get(), -1);
        if (llama_vocab_is_eog(vocab, token)) {
            r.status = stop_tokens.empty() || std::find(stop_tokens.begin(), stop_tokens.end(), token) != stop_tokens.end()
                ? Complete : Error;
            break;
        }
        if (strict && is_control(vocab, token)) { r.status = Error; break; }
        std::vector<char> piece(256);
        int count = llama_token_to_piece(vocab, token, piece.data(), static_cast<int32_t>(piece.size()), 0, false);
        if (count < 0) { piece.resize(static_cast<size_t>(-count)); count = llama_token_to_piece(vocab, token, piece.data(), static_cast<int32_t>(piece.size()), 0, false); }
        if (count < 0) { r.status = Error; break; }
        if (r.output.size() + static_cast<size_t>(count) > 65536) break;
        r.output.append(piece.data(), static_cast<size_t>(count));
        ++r.generated_tokens;
        if (r.first_us == 0 && count > 0) r.first_us = micros(start);
        auto data = byte_array(events.env, std::string(piece.data(), static_cast<size_t>(count)));
        events.env->CallVoidMethod(events.target, events.piece, data);
        events.env->DeleteLocalRef(data); events.check();
        if (events.failed) { r.status = Error; break; }
        if (i + 1 < limit) {
            fill(batch.get(), &token, 1, pos++);
            if (llama_process(context.get(), LLAMA_PROCESS_TYPE_DECODE, batch.get()) != 0) { r.status = stopped(); break; }
        }
    }
    if (s.cancelled.load()) r.status = Cancelled;
    r.total_us = micros(start);
    return r;
}
} // namespace

void initialize_llama() {
    static std::once_flag init;
    std::call_once(init, [] {
        llama_log_set([](ggml_log_level, const char *, void *) {}, nullptr);
#ifdef SAYIN_ANDROID_CPU_VARIANTS
        // Android can load packaged libraries directly by soname. GGML checks the
        // CPU features in each variant before registering it.
        constexpr const char * variants[] = {
            "libggml-cpu-android_armv9.2_2.so",
            "libggml-cpu-android_armv9.2_1.so",
            "libggml-cpu-android_armv9.0_1.so",
            "libggml-cpu-android_armv8.6_1.so",
            "libggml-cpu-android_armv8.2_2.so",
            "libggml-cpu-android_armv8.2_1.so",
            "libggml-cpu-android_armv8.0_1.so",
        };
        for (const char * variant : variants) {
            if (ggml_backend_load(variant)) break;
        }
        if (!ggml_backend_dev_by_type(GGML_BACKEND_DEVICE_TYPE_CPU)) {
            throw std::runtime_error("No compatible Android CPU backend could be loaded");
        }
#endif
        llama_backend_init();
    });
}

extern "C" JNIEXPORT jlong JNICALL Java_seeyuer_sayin_translation_NativeBindings_create(JNIEnv *, jobject) {
    try {
        initialize_llama();
        return reinterpret_cast<jlong>(new Session());
    } catch (...) { return 0; }
}
extern "C" JNIEXPORT void JNICALL Java_seeyuer_sayin_translation_NativeBindings_reset(JNIEnv *, jobject, jlong h) { session(h)->cancelled.store(false); }
extern "C" JNIEXPORT void JNICALL Java_seeyuer_sayin_translation_NativeBindings_cancel(JNIEnv *, jobject, jlong h) { session(h)->cancelled.store(true); }
extern "C" JNIEXPORT void JNICALL Java_seeyuer_sayin_translation_NativeBindings_destroy(JNIEnv *, jobject, jlong h) { delete session(h); }
// Load an uncompressed APK asset without extracting a second copy.
// The FILE* starts at the asset data; llama reads absolute offsets from it.
// No mmap: the APK also contains unrelated assets, and mapping the whole APK
// would prefetch them and make tensor alignment depend on ZIP layout.
extern "C" JNIEXPORT jint JNICALL Java_seeyuer_sayin_translation_NativeBindings_loadFd(
        JNIEnv * env, jobject, jlong h, jint fd, jlong offset, jlong length, jbyteArray architecture, jint threads, jobject callback) {
    auto & s = *session(h);
    if (s.model || threads < 1 || threads > 8 || fd < 0 || offset < 0 || length <= 0) return Error;
    // Borrow the caller's descriptor; Kotlin closes it after this call returns.
    const int duplicate = ::dup(fd);
    if (duplicate < 0) return Error;
    FILE * file = ::fdopen(duplicate, "rb");
    if (file == nullptr) { ::close(duplicate); return Error; }
    struct FileGuard {
        FILE * value;
        ~FileGuard() { if (value) std::fclose(value); }
    } guard{file};
    try {
        struct stat info{};
        const auto data = static_cast<uint64_t>(offset);
        const auto size = static_cast<uint64_t>(length);
        if (::fstat(::fileno(file), &info) != 0 || data + size < data ||
            data + size > static_cast<uint64_t>(info.st_size)) return Error;
        if (::fseeko(file, static_cast<off_t>(offset), SEEK_SET) != 0) return Error;
        Events events(env, callback); Loading loading{&s, &events};
        auto params = llama_model_default_params();
        params.n_gpu_layers = 0;
        params.progress_callback = load_progress; params.progress_callback_user_data = &loading;
        params.load_mode = LLAMA_LOAD_MODE_NONE;
        s.model = llama_model_load_from_file_ptr(file, params);
        return finish_loading(s, bytes(env, architecture), threads);
    } catch (...) { if (s.model) { llama_model_free(s.model); s.model = nullptr; } return Error; }
}
extern "C" JNIEXPORT jobject JNICALL Java_seeyuer_sayin_translation_NativeBindings_run(JNIEnv * env, jobject, jlong h,
    jobjectArray segments, jbooleanArray trusted, jboolean add_bos, jint source_limit,
    jint context_limit, jint limit, jint timeout_ms, jboolean strict, jboolean measure_only, jobjectArray stop_markers, jobject callback) {
    try {
        Events events(env, callback);
        const auto count = env->GetArrayLength(segments);
        if (count < 1 || count > 32 || count != env->GetArrayLength(trusted)) return java_result(env, Result{});
        std::vector<std::string> parts;
        std::vector<jboolean> flags(count);
        env->GetBooleanArrayRegion(trusted, 0, count, flags.data());
        for (int i = 0; i < count; ++i) {
            auto part = static_cast<jbyteArray>(env->GetObjectArrayElement(segments, i));
            parts.push_back(bytes(env, part));
            env->DeleteLocalRef(part);
        }
        std::vector<std::string> stops;
        const auto stop_count = env->GetArrayLength(stop_markers);
        for (int i = 0; i < stop_count; ++i) {
            auto marker = static_cast<jbyteArray>(env->GetObjectArrayElement(stop_markers, i));
            stops.push_back(bytes(env, marker));
            env->DeleteLocalRef(marker);
        }
        return java_result(env, generate(*session(h), parts, flags, add_bos, source_limit, context_limit,
            limit, timeout_ms, strict, measure_only, stops, events));
    }
    catch (...) { return java_result(env, Result{}); }
}
