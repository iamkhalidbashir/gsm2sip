#include "alsa_control_backend.h"

#include <cstdio>
#include <memory>
#include <utility>

int main(int argumentCount, char** arguments) {
    if (argumentCount != 2) return 64;
    const voicetxmute::Operation operation = voicetxmute::parseOperation(arguments[1]);
    if (operation == voicetxmute::Operation::kInvalid) return 64;
    auto opened = voicetxmute::AlsaControlBackend::openControl();
    if (opened.first != voicetxmute::Error::kOk) { std::fprintf(stderr, "%s\n", voicetxmute::errorName(opened.first)); return 65; }
    std::unique_ptr<voicetxmute::AlsaControlBackend> backend = std::move(opened.second);
    auto session = voicetxmute::VoiceTxDeviceMute::preflight(*backend);
    if (session.first != voicetxmute::Error::kOk) { std::fprintf(stderr, "%s\n", voicetxmute::errorName(session.first)); return 66; }
    voicetxmute::Error result = voicetxmute::Error::kOk;
    if (operation == voicetxmute::Operation::kMute) result = session.second->mute();
    if (operation == voicetxmute::Operation::kRestore) result = session.second->restore();
    if (result != voicetxmute::Error::kOk) { std::fprintf(stderr, "%s\n", voicetxmute::errorName(result)); return 67; }
    std::fputs("OK\n", stdout);
    return 0;
}
