#include <jni.h>
#include <audiocpp.h>

#include <climits>
#include <mutex>
#include <string>
#include <vector>

namespace {
std::mutex g_mutex;
audiocpp_registry *g_registry = nullptr;
audiocpp_model *g_model = nullptr;
int g_threads = 2;
int g_last_output_sample_rate = 0;

void throw_illegal_state(JNIEnv *env, const std::string &message) {
    jclass cls = env->FindClass("java/lang/IllegalStateException");
    if (cls != nullptr) env->ThrowNew(cls, message.c_str());
}

std::string last_error(const char *fallback) {
    const char *detail = audiocpp_last_error();
    return detail != nullptr && detail[0] != '\0' ? detail : fallback;
}

void clear_model() {
    audiocpp_model_free(g_model);
    g_model = nullptr;
    audiocpp_registry_free(g_registry);
    g_registry = nullptr;
}
}  // namespace

extern "C" JNIEXPORT void JNICALL
Java_com_voicestudio_phone_SongCoverEngine_nativeLoadModel(
    JNIEnv *env, jclass, jstring model_path, jint threads) {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (model_path == nullptr) {
        throw_illegal_state(env, "Falta la ruta del modelo Seed-VC.");
        return;
    }

    const char *path = env->GetStringUTFChars(model_path, nullptr);
    if (path == nullptr) return;

    clear_model();
    audiocpp_status status = audiocpp_registry_create(nullptr, &g_registry);
    if (status != AUDIOCPP_OK) {
        const std::string error = last_error("No se pudo iniciar el motor de audio.");
        env->ReleaseStringUTFChars(model_path, path);
        clear_model();
        throw_illegal_state(env, error);
        return;
    }

    const audiocpp_model_config config = {"seed_vc", nullptr, nullptr, nullptr};
    status = audiocpp_model_load(g_registry, path, &config, nullptr, &g_model);
    env->ReleaseStringUTFChars(model_path, path);
    if (status != AUDIOCPP_OK) {
        const std::string error = last_error("No se pudo cargar el modelo Seed-VC.");
        clear_model();
        throw_illegal_state(env, error);
        return;
    }
    g_threads = threads > 0 ? threads : 2;
}

extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_voicestudio_phone_SongCoverEngine_nativeConvert(
    JNIEnv *env, jclass, jfloatArray source_audio, jint source_rate,
    jfloatArray target_voice, jint target_rate, jint steps,
    jboolean auto_f0_adjust, jint semitone_shift) {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (g_model == nullptr) {
        throw_illegal_state(env, "Primero debes cargar el modelo de conversión.");
        return nullptr;
    }
    if (source_audio == nullptr || target_voice == nullptr ||
        source_rate <= 0 || target_rate <= 0) {
        throw_illegal_state(env, "El audio de la canción o la muestra de voz no es válido.");
        return nullptr;
    }

    const jsize source_count = env->GetArrayLength(source_audio);
    const jsize target_count = env->GetArrayLength(target_voice);
    if (source_count <= 0 || target_count <= 0) {
        throw_illegal_state(env, "Los audios no pueden estar vacíos.");
        return nullptr;
    }

    jboolean source_copy = JNI_FALSE;
    jboolean target_copy = JNI_FALSE;
    jfloat *source = env->GetFloatArrayElements(source_audio, &source_copy);
    if (source == nullptr) return nullptr;
    jfloat *target = env->GetFloatArrayElements(target_voice, &target_copy);
    if (target == nullptr) {
        env->ReleaseFloatArrayElements(source_audio, source, JNI_ABORT);
        return nullptr;
    }

    audiocpp_session *session = nullptr;
    audiocpp_request *request = nullptr;
    audiocpp_result *result = nullptr;
    jfloatArray output = nullptr;
    std::string error;

    const audiocpp_backend_config backend = {"best", 0, g_threads};
    audiocpp_status status = audiocpp_session_create(
        g_model, "svc", "offline", &backend, nullptr, &session);
    if (status != AUDIOCPP_OK) {
        error = last_error("No se pudo iniciar la conversión de canto.");
        goto cleanup;
    }

    request = audiocpp_request_create();
    if (request == nullptr) {
        error = "No hay memoria suficiente para preparar la conversión.";
        goto cleanup;
    }

    status = audiocpp_request_set_audio(
        request, source, static_cast<size_t>(source_count), source_rate, 1);
    if (status != AUDIOCPP_OK) {
        error = last_error("No se pudo leer la voz aislada de la canción.");
        goto cleanup;
    }

    status = audiocpp_request_set_voice_audio(
        request, target, static_cast<size_t>(target_count), target_rate, 1);
    if (status != AUDIOCPP_OK) {
        error = last_error("No se pudo leer tu muestra de voz.");
        goto cleanup;
    }

    status = audiocpp_request_set_option(request, "route", "v1_svc");
    if (status != AUDIOCPP_OK) {
        error = last_error("No se pudo seleccionar el modo de conversión de canto.");
        goto cleanup;
    }
    if (steps > 0) {
        const std::string step_value = std::to_string(steps);
        status = audiocpp_request_set_option(request, "num_inference_steps", step_value.c_str());
        if (status != AUDIOCPP_OK) {
            error = last_error("No se pudo configurar la calidad de conversión.");
            goto cleanup;
        }
    }
    status = audiocpp_request_set_option(
        request, "auto_f0_adjust", auto_f0_adjust == JNI_TRUE ? "true" : "false");
    if (status != AUDIOCPP_OK) {
        error = last_error("No se pudo configurar el ajuste de tono.");
        goto cleanup;
    }
    if (semitone_shift != 0) {
        const std::string shift_value = std::to_string(semitone_shift);
        status = audiocpp_request_set_option(request, "semitone_shift", shift_value.c_str());
        if (status != AUDIOCPP_OK) {
            error = last_error("No se pudo configurar el cambio de tonalidad.");
            goto cleanup;
        }
    }

    status = audiocpp_session_run(session, request, &result);
    if (status != AUDIOCPP_OK) {
        error = last_error("La conversión de voz no terminó correctamente.");
        goto cleanup;
    }

    {
        const float *samples = nullptr;
        size_t frames = 0;
        int output_rate = 0;
        int channels = 0;
        status = audiocpp_result_audio(result, &samples, &frames, &output_rate, &channels);
        if (status != AUDIOCPP_OK || samples == nullptr || channels <= 0 ||
            frames > static_cast<size_t>(INT_MAX) / static_cast<size_t>(channels)) {
            error = status == AUDIOCPP_OK
                ? "El motor devolvió un audio de salida inválido."
                : last_error("No se pudo recuperar el audio convertido.");
            goto cleanup;
        }
        std::vector<jfloat> mono(frames);
        for (size_t frame = 0; frame < frames; ++frame) {
            double sum = 0.0;
            for (int channel = 0; channel < channels; ++channel) {
                sum += samples[frame * static_cast<size_t>(channels) + static_cast<size_t>(channel)];
            }
            mono[frame] = static_cast<jfloat>(sum / static_cast<double>(channels));
        }
        output = env->NewFloatArray(static_cast<jsize>(frames));
        if (output == nullptr) {
            error = "No hay memoria suficiente para devolver el audio convertido.";
            goto cleanup;
        }
        env->SetFloatArrayRegion(output, 0, static_cast<jsize>(frames), mono.data());
        if (env->ExceptionCheck()) {
            output = nullptr;
            goto cleanup;
        }
        g_last_output_sample_rate = output_rate;
    }

cleanup:
    audiocpp_result_free(result);
    audiocpp_request_free(request);
    audiocpp_session_free(session);
    env->ReleaseFloatArrayElements(source_audio, source, JNI_ABORT);
    env->ReleaseFloatArrayElements(target_voice, target, JNI_ABORT);
    if (!error.empty()) {
        throw_illegal_state(env, error);
        return nullptr;
    }
    return output;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_voicestudio_phone_SongCoverEngine_nativeOutputSampleRate(JNIEnv *, jclass) {
    std::lock_guard<std::mutex> lock(g_mutex);
    return static_cast<jint>(g_last_output_sample_rate);
}

extern "C" JNIEXPORT void JNICALL
Java_com_voicestudio_phone_SongCoverEngine_nativeReleaseModel(JNIEnv *, jclass) {
    std::lock_guard<std::mutex> lock(g_mutex);
    clear_model();
}
