// JNI binding of the punctuation model to the ONNX Runtime C API exported by sherpa-onnx's libonnxruntime.so.
#include <dlfcn.h>
#include <jni.h>

#include <cstdint>
#include <cstring>

#include "onnxruntime_c_api.h"

namespace {

struct Session {
    OrtEnv* env = nullptr;
    OrtSession* session = nullptr;
    OrtMemoryInfo* memory = nullptr;
};

const OrtApi* api(JNIEnv* env) {
    static const OrtApi* cached = [] () -> const OrtApi* {
        void* library = dlopen("libonnxruntime.so", RTLD_NOW | RTLD_NOLOAD);
        if (library == nullptr) library = dlopen("libonnxruntime.so", RTLD_NOW);
        if (library == nullptr) return nullptr;
        auto base = reinterpret_cast<const OrtApiBase* (*)()>(dlsym(library, "OrtGetApiBase"));
        return base == nullptr ? nullptr : base()->GetApi(ORT_API_VERSION);
    }();
    if (cached == nullptr) env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), "ONNX Runtime API unavailable");
    return cached;
}

/** Throws a RuntimeException for a failed [status]; returns true when the call succeeded. */
bool ok(JNIEnv* env, const OrtApi* ort, OrtStatus* status) {
    if (status == nullptr) return true;
    env->ThrowNew(env->FindClass("java/lang/RuntimeException"), ort->GetErrorMessage(status));
    ort->ReleaseStatus(status);
    return false;
}

void release(const OrtApi* ort, Session* handle) {
    if (handle->memory != nullptr) ort->ReleaseMemoryInfo(handle->memory);
    if (handle->session != nullptr) ort->ReleaseSession(handle->session);
    if (handle->env != nullptr) ort->ReleaseEnv(handle->env);
    delete handle;
}

}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_seeyuer_sayin_asr_PunctuationOnnx_create(JNIEnv* env, jobject, jbyteArray model, jint threads) {
    const OrtApi* ort = api(env);
    if (ort == nullptr) return 0;
    auto* handle = new Session();
    OrtSessionOptions* options = nullptr;
    jbyte* bytes = nullptr;
    bool created = ok(env, ort, ort->CreateEnv(ORT_LOGGING_LEVEL_WARNING, "sayin-punctuation", &handle->env)) &&
        ok(env, ort, ort->CreateSessionOptions(&options)) &&
        ok(env, ort, ort->SetIntraOpNumThreads(options, threads)) &&
        ok(env, ort, ort->SetInterOpNumThreads(options, 1)) &&
        ok(env, ort, ort->SetSessionGraphOptimizationLevel(options, ORT_ENABLE_ALL)) &&
        (bytes = env->GetByteArrayElements(model, nullptr)) != nullptr;
    if (created) {
        created = ok(env, ort, ort->CreateSessionFromArray(handle->env, bytes, env->GetArrayLength(model), options,
            &handle->session)) &&
            ok(env, ort, ort->CreateCpuMemoryInfo(OrtArenaAllocator, OrtMemTypeDefault, &handle->memory));
    }
    if (bytes != nullptr) env->ReleaseByteArrayElements(model, bytes, JNI_ABORT);
    if (options != nullptr) ort->ReleaseSessionOptions(options);
    if (!created) {
        release(ort, handle);
        return 0;
    }
    return reinterpret_cast<jlong>(handle);
}

extern "C" JNIEXPORT jstring JNICALL
Java_seeyuer_sayin_asr_PunctuationOnnx_metadata(JNIEnv* env, jobject, jlong pointer, jstring key) {
    const OrtApi* ort = api(env);
    if (ort == nullptr) return nullptr;
    auto* handle = reinterpret_cast<Session*>(pointer);
    OrtAllocator* allocator = nullptr;
    OrtModelMetadata* metadata = nullptr;
    if (!ok(env, ort, ort->GetAllocatorWithDefaultOptions(&allocator)) ||
        !ok(env, ort, ort->SessionGetModelMetadata(handle->session, &metadata))) return nullptr;
    const char* name = env->GetStringUTFChars(key, nullptr);
    char* value = nullptr;
    bool found = name != nullptr &&
        ok(env, ort, ort->ModelMetadataLookupCustomMetadataMap(metadata, allocator, name, &value));
    if (name != nullptr) env->ReleaseStringUTFChars(key, name);
    ort->ReleaseModelMetadata(metadata);
    if (!found || value == nullptr) return nullptr;
    // Metadata values written by l1.py are ASCII, so modified UTF-8 is exact.
    jstring result = env->NewStringUTF(value);
    if (OrtStatus* status = ort->AllocatorFree(allocator, value)) ort->ReleaseStatus(status);
    return result;
}

extern "C" JNIEXPORT jfloatArray JNICALL
Java_seeyuer_sayin_asr_PunctuationOnnx_run(JNIEnv* env, jobject, jlong pointer, jlongArray ids) {
    const OrtApi* ort = api(env);
    if (ort == nullptr) return nullptr;
    auto* handle = reinterpret_cast<Session*>(pointer);
    const jsize length = env->GetArrayLength(ids);
    jlong* data = env->GetLongArrayElements(ids, nullptr);
    if (data == nullptr) return nullptr;
    const int64_t shape[] = {1, length};
    OrtValue* input = nullptr;
    OrtValue* output = nullptr;
    const char* inputs[] = {"input_ids"};
    const char* outputs[] = {"logits"};
    jfloatArray result = nullptr;
    if (ok(env, ort, ort->CreateTensorWithDataAsOrtValue(handle->memory, data, sizeof(jlong) * length, shape, 2,
            ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64, &input)) &&
        ok(env, ort, ort->Run(handle->session, nullptr, inputs, &input, 1, outputs, 1, &output))) {
        OrtTensorTypeAndShapeInfo* info = nullptr;
        size_t count = 0;
        float* logits = nullptr;
        if (ok(env, ort, ort->GetTensorTypeAndShape(output, &info)) &&
            ok(env, ort, ort->GetTensorShapeElementCount(info, &count)) &&
            ok(env, ort, ort->GetTensorMutableData(output, reinterpret_cast<void**>(&logits)))) {
            result = env->NewFloatArray(static_cast<jsize>(count));
            if (result != nullptr) env->SetFloatArrayRegion(result, 0, static_cast<jsize>(count), logits);
        }
        if (info != nullptr) ort->ReleaseTensorTypeAndShapeInfo(info);
    }
    if (output != nullptr) ort->ReleaseValue(output);
    if (input != nullptr) ort->ReleaseValue(input);
    env->ReleaseLongArrayElements(ids, data, JNI_ABORT);
    return result;
}

extern "C" JNIEXPORT void JNICALL
Java_seeyuer_sayin_asr_PunctuationOnnx_release(JNIEnv* env, jobject, jlong pointer) {
    const OrtApi* ort = api(env);
    if (ort != nullptr) release(ort, reinterpret_cast<Session*>(pointer));
}
