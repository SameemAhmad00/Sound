#include <cstring>
#include "modem.h"

extern "C" {

__declspec(dllexport) GGWave *soundfi_open() {
    auto *modem = new GGWave(modemParameters());
    selectAudibleProtocols(*modem);
    return modem;
}

__declspec(dllexport) void soundfi_close(GGWave *modem) {
    delete modem;
}

__declspec(dllexport) const void *soundfi_encode(
    GGWave *modem, const char *packet, int size, bool fastest, int *samples
) {
    *samples = encodePacket(*modem, packet, size, fastest);
    return *samples > 0 ? modem->txWaveform() : nullptr;
}

__declspec(dllexport) int soundfi_decode(
    GGWave *modem, const char *pcm, int bytes, char *packet
) {
    if (!modem->decode(pcm, bytes)) return 0;
    GGWave::TxRxData decoded;
    const int size = modem->rxTakeData(decoded);
    if (size <= 0 || size > maxPacketBytes) return 0;
    std::memcpy(packet, decoded.data(), size);
    return size;
}

__declspec(dllexport) bool soundfi_receiving(GGWave *modem) {
    return modem->rxReceiving();
}

}
