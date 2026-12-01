#pragma once

#include <array>
#include <cstdint>
#include <memory>
#include <string>
#include <vector>

namespace voicetxmute {

using Values = std::array<std::uint32_t, 3>;

struct ControlId {
    std::uint32_t number;
    int interfaceType;
    std::string name;
};

struct ControlInfo {
    int valueType;
    int interfaceType;
    std::uint32_t count;
    std::uint32_t access;
};

enum class Error {
    kOk,
    kOpenFailed,
    kPermissionDenied,
    kWrongCard,
    kListFailed,
    kMissing,
    kDuplicate,
    kWrongInterface,
    kInfoFailed,
    kWrongType,
    kWrongCount,
    kAccessDenied,
    kWriteFailed,
};

enum class Operation { kPreflight, kMute, kRestore, kInvalid };

const char* errorName(Error error);
Operation parseOperation(const char* argument);

class ControlBackend {
public:
    virtual ~ControlBackend() = default;
    virtual int cardIndex() const = 0;
    virtual bool list(std::vector<ControlId>* output) = 0;
    virtual bool info(const ControlId& id, ControlInfo* output) = 0;
    virtual bool write(const ControlId& id, const Values& values) = 0;
};

class VoiceTxDeviceMute final {
public:
    static std::pair<Error, std::unique_ptr<VoiceTxDeviceMute>> preflight(ControlBackend& backend);
    Error mute();
    Error restore();

private:
    VoiceTxDeviceMute(ControlBackend& backend, ControlId id);

    ControlBackend& backend_;
    ControlId id_;
};

}
