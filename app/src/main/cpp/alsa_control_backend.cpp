#include "alsa_control_backend.h"

#include <fcntl.h>
#include <sound/asound.h>
#include <sys/ioctl.h>
#include <unistd.h>

#include <cerrno>
#include <cstring>

namespace voicetxmute {
namespace {
constexpr const char* kControlDevice = "/dev/snd/controlC0";
}

std::pair<Error, std::unique_ptr<AlsaControlBackend>> AlsaControlBackend::openControl() {
    const int fileDescriptor = open(kControlDevice, O_RDWR | O_CLOEXEC);
    if (fileDescriptor < 0) {
        return {errno == EACCES || errno == EPERM ? Error::kPermissionDenied : Error::kOpenFailed, nullptr};
    }
    snd_ctl_card_info cardInfo{};
    if (ioctl(fileDescriptor, SNDRV_CTL_IOCTL_CARD_INFO, &cardInfo) < 0) {
        close(fileDescriptor);
        return {Error::kWrongCard, nullptr};
    }
    return {Error::kOk, std::unique_ptr<AlsaControlBackend>(new AlsaControlBackend(fileDescriptor, cardInfo.card))};
}

AlsaControlBackend::AlsaControlBackend(int fileDescriptor, int cardIndex)
    : fileDescriptor_(fileDescriptor), cardIndex_(cardIndex) {}

AlsaControlBackend::~AlsaControlBackend() { close(fileDescriptor_); }
int AlsaControlBackend::cardIndex() const { return cardIndex_; }

bool AlsaControlBackend::list(std::vector<ControlId>* output) {
    snd_ctl_elem_list query{};
    if (ioctl(fileDescriptor_, SNDRV_CTL_IOCTL_ELEM_LIST, &query) < 0) return false;
    std::vector<snd_ctl_elem_id> ids(query.count);
    query.space = query.count;
    query.pids = ids.data();
    if (ioctl(fileDescriptor_, SNDRV_CTL_IOCTL_ELEM_LIST, &query) < 0 || query.used > ids.size()) return false;
    output->clear();
    for (std::uint32_t index = 0; index < query.used; ++index) {
        const snd_ctl_elem_id& id = ids[index];
        output->push_back({id.numid, static_cast<int>(id.iface), std::string(reinterpret_cast<const char*>(id.name), strnlen(reinterpret_cast<const char*>(id.name), sizeof(id.name)))});
    }
    return true;
}

bool AlsaControlBackend::info(const ControlId& id, ControlInfo* output) {
    snd_ctl_elem_info nativeInfo{};
    nativeInfo.id.numid = id.number;
    if (ioctl(fileDescriptor_, SNDRV_CTL_IOCTL_ELEM_INFO, &nativeInfo) < 0) return false;
    *output = {static_cast<int>(nativeInfo.type), static_cast<int>(nativeInfo.id.iface), nativeInfo.count, nativeInfo.access};
    return true;
}

bool AlsaControlBackend::write(const ControlId& id, const Values& values) {
    snd_ctl_elem_value value{};
    value.id.numid = id.number;
    for (std::size_t index = 0; index < values.size(); ++index) value.value.integer.value[index] = static_cast<long>(static_cast<std::int32_t>(values[index]));
    return ioctl(fileDescriptor_, SNDRV_CTL_IOCTL_ELEM_WRITE, &value) == 0;
}

}
