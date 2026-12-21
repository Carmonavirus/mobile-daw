# The plugin itself (VST3 for FL Studio on Windows and Mac, AU for Mac, and a Standalone app
# that is handy for trying the link without FL Studio).
FetchContent_Declare(juce
    GIT_REPOSITORY https://github.com/juce-framework/JUCE.git
    GIT_TAG 8.0.15
    GIT_SHALLOW TRUE
    EXCLUDE_FROM_ALL)
FetchContent_MakeAvailable(juce)

# QR codes (nayuki, MIT).
FetchContent_Declare(qrcodegen
    GIT_REPOSITORY https://github.com/nayuki/QR-Code-generator.git
    GIT_TAG v1.8.0
    GIT_SHALLOW TRUE)
FetchContent_MakeAvailable(qrcodegen)

set(MDL_FORMATS VST3 Standalone)
if(APPLE)
    list(APPEND MDL_FORMATS AU)
endif()

juce_add_plugin(MobileDawLink
    COMPANY_NAME "Mobile DAW"
    COMPANY_WEBSITE "https://github.com/Carmonavirus/mobile-daw"
    PRODUCT_NAME "Mobile DAW Link"
    BUNDLE_ID com.mobiledaw.link
    PLUGIN_MANUFACTURER_CODE Mdaw
    PLUGIN_CODE Mdlk
    FORMATS ${MDL_FORMATS}
    IS_SYNTH TRUE
    NEEDS_MIDI_INPUT FALSE
    NEEDS_MIDI_OUTPUT FALSE
    IS_MIDI_EFFECT FALSE
    EDITOR_WANTS_KEYBOARD_FOCUS FALSE
    COPY_PLUGIN_AFTER_BUILD FALSE
    VST3_CATEGORIES Instrument Tools
    AU_MAIN_TYPE kAudioUnitType_MusicDevice
    MICROPHONE_PERMISSION_ENABLED FALSE)

juce_add_binary_data(MdlAssets SOURCES ${CMAKE_CURRENT_SOURCE_DIR}/resources/cacert.pem)

target_sources(MobileDawLink PRIVATE
    src/plugin/PluginProcessor.cpp
    src/plugin/LinkSession.cpp
    src/plugin/ReceivedProject.cpp
    src/plugin/PluginEditor.cpp
    ${qrcodegen_SOURCE_DIR}/cpp/qrcodegen.cpp)
target_include_directories(MobileDawLink PRIVATE src/plugin ${qrcodegen_SOURCE_DIR}/cpp)

target_compile_definitions(MobileDawLink PUBLIC
    JUCE_WEB_BROWSER=0
    JUCE_USE_CURL=0
    JUCE_VST3_CAN_REPLACE_VST2=0
    JUCE_DISPLAY_SPLASH_SCREEN=0
    JUCE_REPORT_APP_USAGE=0
    MDL_VERSION="${PROJECT_VERSION}")

target_link_libraries(MobileDawLink
    PRIVATE
        MdlAssets
        mdl_link
        juce::juce_audio_utils
        juce::juce_gui_extra
    PUBLIC
        juce::juce_recommended_config_flags
        juce::juce_recommended_lto_flags)
