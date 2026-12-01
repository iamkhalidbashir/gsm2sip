cmake_minimum_required(VERSION 3.22.1)
project(gsm2sip_voice_tx_device_mute LANGUAGES CXX)

add_executable(voice_tx_device_mute_helper
    alsa_control_backend.cpp
    voice_tx_device_mute.cpp
    voice_tx_device_mute_helper_main.cpp)

set_target_properties(voice_tx_device_mute_helper PROPERTIES
    OUTPUT_NAME voice_tx_device_mute_helper
    PREFIX lib
    SUFFIX .so)
target_compile_features(voice_tx_device_mute_helper PRIVATE cxx_std_17)
target_compile_options(voice_tx_device_mute_helper PRIVATE -Wall -Wextra -Werror)
