#include <jni.h>
#include <array>
#include "modem.h"

extern "C" JNIEXPORT jlong JNICALL
Java_io_soundfi_Modem_open(JNIEnv *, jobject) {
    auto *modem = new GGWave(modemParameters());
    selectAudibleProtocols(*modem);
    return reinterpret_cast<jlong>(modem);
}

extern "C" JNIEXPORT void JNICALL
Java_io_soundfi_Modem_close(JNIEnv *, jobject, jlong handle) {
    delete reinterpret_cast<GGWave *>(handle);
}

extern "C" JNIEXPORT jshortArray JNICALL
Java_io_soundfi_Modem_encode(JNIEnv *env, jobject, jlong handle, jbyteArray packet, jboolean fastest) {
    const int length = env->GetArrayLength(packet);
    if (length <= 0 || length > maxPacketBytes) return nullptr;

    std::array<jbyte, maxPacketBytes> bytes;
    env->GetByteArrayRegion(packet, 0, length, bytes.data());
    auto &modem = *reinterpret_cast<GGWave *>(handle);
    const int samples = encodePacket(modem, reinterpret_cast<const char *>(bytes.data()), length, fastest);
    if (samples <= 0) return nullptr;

    auto result = env->NewShortArray(samples);
    if (result) {
        env->SetShortArrayRegion(result, 0, samples, static_cast<const jshort *>(modem.txWaveform()));
    }
    return result;
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_io_soundfi_Modem_decode(JNIEnv *env, jobject, jlong handle, jshortArray audio, jint samples) {
    auto &modem = *reinterpret_cast<GGWave *>(handle);
    auto *pcm = env->GetShortArrayElements(audio, nullptr);
    if (!pcm) return nullptr;
    const bool decoded = modem.decode(pcm, samples * sizeof(jshort));
    env->ReleaseShortArrayElements(audio, pcm, JNI_ABORT);
    if (!decoded) return nullptr;

    GGWave::TxRxData data;
    const int bytes = modem.rxTakeData(data);
    if (bytes <= 0 || bytes > maxPacketBytes) return nullptr;
    auto packet = env->NewByteArray(bytes);
    if (packet) env->SetByteArrayRegion(packet, 0, bytes, reinterpret_cast<const jbyte *>(data.data()));
    return packet;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_io_soundfi_Modem_receiving(JNIEnv *, jobject, jlong handle) {
    return reinterpret_cast<GGWave *>(handle)->rxReceiving();
}

extern "C" JNIEXPORT jboolean JNICALL
Java_io_soundfi_Modem_receivedFastest(JNIEnv *, jobject, jlong handle) {
    return reinterpret_cast<GGWave *>(handle)->rxProtocolId() == GGWAVE_PROTOCOL_AUDIBLE_FASTEST;
}
