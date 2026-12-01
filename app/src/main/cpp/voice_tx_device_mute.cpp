#include "voice_tx_device_mute.h"

#include <algorithm>
#include <cstring>
#include <utility>

namespace voicetxmute {
namespace {
constexpr const char* kControlName = "Voice Tx Device Mute";
constexpr int kMixerInterface = 2;
constexpr int kIntegerType = 2;
constexpr std::uint32_t kWriteAccess = 1U << 1U;
constexpr std::uint32_t kInactiveAccess = 1U << 8U;
constexpr std::uint32_t kLockedAccess = 1U << 9U;
constexpr Values kMuteValues = {1U, 0xFFFFFFFFU, 20U};
constexpr Values kRestoreValues = {0U, 0xFFFFFFFFU, 20U};
}

const char* errorName(Error error) {
    switch (error) {
        case Error::kOk: return "OK";
        case Error::kOpenFailed: return "OPEN_FAILED";
        case Error::kPermissionDenied: return "PERMISSION_DENIED";
        case Error::kWrongCard: return "WRONG_CARD";
        case Error::kListFailed: return "LIST_FAILED";
        case Error::kMissing: return "CONTROL_MISSING";
        case Error::kDuplicate: return "CONTROL_DUPLICATE";
        case Error::kWrongInterface: return "WRONG_INTERFACE";
        case Error::kInfoFailed: return "INFO_FAILED";
        case Error::kWrongType: return "WRONG_TYPE";
        case Error::kWrongCount: return "WRONG_COUNT";
        case Error::kAccessDenied: return "ACCESS_DENIED";
        case Error::kWriteFailed: return "WRITE_FAILED";
    }
    return "UNKNOWN";
}

Operation parseOperation(const char* argument) {
    if (std::strcmp(argument, "preflight") == 0) return Operation::kPreflight;
    if (std::strcmp(argument, "mute") == 0) return Operation::kMute;
    if (std::strcmp(argument, "restore") == 0) return Operation::kRestore;
    return Operation::kInvalid;
}

std::pair<Error, std::unique_ptr<VoiceTxDeviceMute>> VoiceTxDeviceMute::preflight(ControlBackend& backend) {
    if (backend.cardIndex() != 0) return {Error::kWrongCard, nullptr};
    std::vector<ControlId> controls;
    if (!backend.list(&controls)) return {Error::kListFailed, nullptr};
    std::vector<ControlId> matches;
    std::copy_if(controls.begin(), controls.end(), std::back_inserter(matches), [](const ControlId& id) { return id.name == kControlName; });
    if (matches.empty()) return {Error::kMissing, nullptr};
    if (matches.size() != 1U) return {Error::kDuplicate, nullptr};
    const ControlId& id = matches.front();
    if (id.interfaceType != kMixerInterface) return {Error::kWrongInterface, nullptr};
    ControlInfo info{};
    if (!backend.info(id, &info)) return {Error::kInfoFailed, nullptr};
    if (info.interfaceType != kMixerInterface) return {Error::kWrongInterface, nullptr};
    if (info.valueType != kIntegerType) return {Error::kWrongType, nullptr};
    if (info.count != 3U) return {Error::kWrongCount, nullptr};
    if ((info.access & kWriteAccess) == 0U || (info.access & (kInactiveAccess | kLockedAccess)) != 0U) return {Error::kAccessDenied, nullptr};
    return {Error::kOk, std::unique_ptr<VoiceTxDeviceMute>(new VoiceTxDeviceMute(backend, id))};
}

VoiceTxDeviceMute::VoiceTxDeviceMute(ControlBackend& backend, ControlId id) : backend_(backend), id_(std::move(id)) {}
Error VoiceTxDeviceMute::mute() { return backend_.write(id_, kMuteValues) ? Error::kOk : Error::kWriteFailed; }
Error VoiceTxDeviceMute::restore() { return backend_.write(id_, kRestoreValues) ? Error::kOk : Error::kWriteFailed; }

}
