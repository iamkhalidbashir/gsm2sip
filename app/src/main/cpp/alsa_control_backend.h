#pragma once

#include "voice_tx_device_mute.h"

namespace voicetxmute {

class AlsaControlBackend final : public ControlBackend {
public:
    static std::pair<Error, std::unique_ptr<AlsaControlBackend>> openControl();
    ~AlsaControlBackend() override;
    int cardIndex() const override;
    bool list(std::vector<ControlId>* output) override;
    bool info(const ControlId& id, ControlInfo* output) override;
    bool write(const ControlId& id, const Values& values) override;

private:
    AlsaControlBackend(int fileDescriptor, int cardIndex);
    int fileDescriptor_;
    int cardIndex_;
};

}
