#include "voice_tx_device_mute.h"

#include <cstdlib>
#include <iostream>

namespace {
using voicetxmute::ControlBackend;
using voicetxmute::ControlId;
using voicetxmute::ControlInfo;
using voicetxmute::Error;
using voicetxmute::Values;

constexpr Values kMute = {1U, 0xFFFFFFFFU, 20U};
constexpr Values kRestore = {0U, 0xFFFFFFFFU, 20U};

class FakeBackend final : public ControlBackend {
public:
    int cardIndex() const override { return 0; }
    bool list(std::vector<ControlId>* output) override { *output = {{7, 2, "Voice Tx Device Mute"}}; return true; }
    bool info(const ControlId&, ControlInfo* output) override { *output = {2, 2, 3, 2}; return true; }
    bool write(const ControlId&, const Values& values) override { writes.push_back(values); return writeSucceeds; }
    bool writeSucceeds = true;
    std::vector<Values> writes;
};

void require(bool value, const char* message) { if (!value) { std::cerr << message << '\n'; std::exit(1); } }

void fixedContractWritesOnlyExactPayloads() {
    FakeBackend backend;
    auto session = voicetxmute::VoiceTxDeviceMute::preflight(backend);
    require(session.first == Error::kOk, "preflight must accept exact write-only control");
    require(backend.writes.empty(), "preflight must not mutate or read values");
    require(session.second->mute() == Error::kOk, "mute must write");
    require(session.second->restore() == Error::kOk, "restore must write");
    require(backend.writes.size() == 2U && backend.writes[0] == kMute && backend.writes[1] == kRestore, "payloads must be fixed");
}

void rejectsArbitraryHelperArguments() {
    require(voicetxmute::parseOperation("preflight") == voicetxmute::Operation::kPreflight, "preflight accepted");
    require(voicetxmute::parseOperation("mute") == voicetxmute::Operation::kMute, "mute accepted");
    require(voicetxmute::parseOperation("restore") == voicetxmute::Operation::kRestore, "restore accepted");
    require(voicetxmute::parseOperation("Voice Tx Device Mute 1") == voicetxmute::Operation::kInvalid, "arbitrary arguments rejected");
}
}

int main() {
    fixedContractWritesOnlyExactPayloads();
    rejectsArbitraryHelperArguments();
    std::cout << "voice_tx_device_mute_test: PASS\n";
}
