# The plugins themselves (VST3 for FL Studio on Windows and Mac, AU for Mac, and a Standalone app
# that is handy for trying them without FL Studio).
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
    src/plugin/PhonePackage.cpp
    src/plugin/SendSession.cpp
    src/plugin/PluginEditor.cpp
    ${qrcodegen_SOURCE_DIR}/cpp/qrcodegen.cpp)
target_include_directories(MobileDawLink PRIVATE src/plugin ${qrcodegen_SOURCE_DIR}/cpp)

target_compile_definitions(MobileDawLink PUBLIC
    JUCE_WEB_BROWSER=0
    JUCE_USE_CURL=0
    JUCE_VST3_CAN_REPLACE_VST2=0
    JUCE_DISPLAY_SPLASH_SCREEN=0
    JUCE_REPORT_APP_USAGE=0
    JUCE_USE_MP3AUDIOFORMAT=1
    MDL_VERSION="${PROJECT_VERSION}")

target_link_libraries(MobileDawLink
    PRIVATE
        MdlAssets
        mdl_link
        mdl_flp
        mdl_stretch
        juce::juce_audio_utils
        juce::juce_gui_extra
    PUBLIC
        juce::juce_recommended_config_flags
        juce::juce_recommended_lto_flags)

# ---------------------------------------------------------------- Mobile DAW Photo Notes
# A picture of a piano roll in, editable notes out (src/photo reads the picture, src/photo-plugin
# is the plugin). Ships in the same installers as Mobile DAW Link.
juce_add_plugin(MobileDawPhotoNotes
    COMPANY_NAME "Mobile DAW"
    COMPANY_WEBSITE "https://github.com/Carmonavirus/mobile-daw"
    PRODUCT_NAME "Mobile DAW Photo Notes"
    BUNDLE_ID com.mobiledaw.photonotes
    PLUGIN_MANUFACTURER_CODE Mdaw
    PLUGIN_CODE Mdpn
    FORMATS ${MDL_FORMATS}
    IS_SYNTH TRUE
    NEEDS_MIDI_INPUT TRUE
    NEEDS_MIDI_OUTPUT FALSE
    IS_MIDI_EFFECT FALSE
    EDITOR_WANTS_KEYBOARD_FOCUS TRUE
    COPY_PLUGIN_AFTER_BUILD FALSE
    VST3_CATEGORIES Instrument Tools
    AU_MAIN_TYPE kAudioUnitType_MusicDevice
    MICROPHONE_PERMISSION_ENABLED FALSE)

set(MDPN_SOURCES
    src/photo-plugin/ClipboardPicture.cpp
    src/photo-plugin/FlScript.cpp
    src/photo-plugin/PhotoEditor.cpp
    src/photo-plugin/PhotoProcessor.cpp
    src/photo-plugin/PreviewSynth.cpp
    src/photo-plugin/RollModel.cpp
    src/photo-plugin/RollView.cpp)
if(APPLE)
    list(APPEND MDPN_SOURCES src/photo-plugin/ClipboardPicture.mm)
endif()

target_sources(MobileDawPhotoNotes PRIVATE ${MDPN_SOURCES})
target_include_directories(MobileDawPhotoNotes PRIVATE src/photo-plugin)
target_compile_definitions(MobileDawPhotoNotes PUBLIC
    JUCE_WEB_BROWSER=0
    JUCE_USE_CURL=0
    JUCE_VST3_CAN_REPLACE_VST2=0
    JUCE_DISPLAY_SPLASH_SCREEN=0
    JUCE_REPORT_APP_USAGE=0
    MDL_VERSION="${PROJECT_VERSION}")
target_link_libraries(MobileDawPhotoNotes
    PRIVATE
        mdl_photo
        juce::juce_audio_utils
        juce::juce_gui_extra
    PUBLIC
        juce::juce_recommended_config_flags
        juce::juce_recommended_lto_flags)

# FL Studio -> phone without a DAW: .flp + audio/MIDI in, the phone's project .zip out.
if(MDL_TESTS)
    juce_add_console_app(mdl-phone-package PRODUCT_NAME "mdl-phone-package")
    target_sources(mdl-phone-package PRIVATE tools/phone_package_cli.cpp src/plugin/PhonePackage.cpp)
    target_include_directories(mdl-phone-package PRIVATE src/plugin)
    target_compile_definitions(mdl-phone-package PRIVATE
        JUCE_WEB_BROWSER=0
        JUCE_USE_CURL=0
        JUCE_USE_MP3AUDIOFORMAT=1)
    target_link_libraries(mdl-phone-package PRIVATE
        mdl_flp
        mdl_stretch
        juce::juce_audio_formats
        juce::juce_recommended_config_flags)
endif()

# The same code without a DAW around it: reading, editing, undo, saving, MIDI, the FL script.
if(MDL_TESTS)
    juce_add_console_app(photo-plugin-test PRODUCT_NAME "photo-plugin-test")
    target_sources(photo-plugin-test PRIVATE tests/photo_plugin_test.cpp ${MDPN_SOURCES})
    target_include_directories(photo-plugin-test PRIVATE src/photo-plugin)
    target_compile_definitions(photo-plugin-test PRIVATE
        JUCE_WEB_BROWSER=0
        JUCE_USE_CURL=0
        JUCE_MODAL_LOOPS_PERMITTED=1
        MDL_VERSION="${PROJECT_VERSION}")
    target_link_libraries(photo-plugin-test PRIVATE
        mdl_photo
        juce::juce_audio_utils
        juce::juce_gui_extra
        juce::juce_recommended_config_flags)
endif()
