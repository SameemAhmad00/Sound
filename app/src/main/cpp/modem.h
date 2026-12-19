#pragma once

#include "ggwave/ggwave.h"

constexpr int sampleRate = 48000;
constexpr int maxPacketBytes = 96;

inline GGWave::Parameters modemParameters() {
    auto parameters = GGWave::getDefaultParameters();
    parameters.sampleRateInp = sampleRate;
    parameters.sampleRateOut = sampleRate;
    parameters.sampleRate = sampleRate;
    parameters.sampleFormatInp = GGWAVE_SAMPLE_FORMAT_I16;
    parameters.sampleFormatOut = GGWAVE_SAMPLE_FORMAT_I16;
    return parameters;
}

inline void selectAudibleProtocols(GGWave &modem) {
    for (int id = 0; id < GGWAVE_PROTOCOL_COUNT; ++id) {
        modem.rxProtocols().toggle(
            static_cast<GGWave::ProtocolId>(id),
            id == GGWAVE_PROTOCOL_AUDIBLE_FAST || id == GGWAVE_PROTOCOL_AUDIBLE_FASTEST
        );
    }
}

inline int encodePacket(GGWave &modem, const char *data, int bytes, bool fastest) {
    const auto protocol = fastest ? GGWAVE_PROTOCOL_AUDIBLE_FASTEST : GGWAVE_PROTOCOL_AUDIBLE_FAST;
    if (bytes <= 0 || bytes > maxPacketBytes ||
        !modem.init(bytes, data, protocol, 65)) {
        return 0;
    }
    return modem.encode() / sizeof(int16_t);
}
