// FL Studio -> phone without FL Studio: builds the same project .zip the plugin sends.
//
//   mdl-phone-package <work dir> [--bpm <host bpm>] <file.flp | audio | .mid>...
//
// Prints "ZIP <path>", "NAME <name>", "COUNTS <channels> <patterns> <clips> <audio clips> <sounds>",
// a "NOTE <text>" line per note, or "ERROR <text>". Used by tests/phone-package-test.sh.
#include "PhonePackage.h"

#include <iostream>

int main(int argc, char** argv) {
    if (argc < 3) {
        std::cerr << "usage: mdl-phone-package <work dir> [--bpm n] <files>...\n";
        return 2;
    }
    PhonePackage::Input in;
    for (int i = 2; i < argc; ++i) {
        juce::String a = juce::String::fromUTF8(argv[i]);
        if (a == "--bpm" && i + 1 < argc) { in.hostBpm = juce::String(argv[++i]).getDoubleValue(); continue; }
        juce::File f = juce::File::getCurrentWorkingDirectory().getChildFile(a);
        if (PhonePackage::isFlp(f)) in.flp = f;
        else in.files.add(f);
    }
    PhonePackage out;
    juce::String error;
    const auto work = juce::File::getCurrentWorkingDirectory().getChildFile(juce::String::fromUTF8(argv[1]));
    if (!PhonePackage::build(in, work, out, error)) {
        std::cout << "ERROR " << error.toStdString() << std::endl;
        return 1;
    }
    std::cout << "ZIP " << out.zip.getFullPathName().toStdString() << "\n"
              << "NAME " << out.name.toStdString() << "\n"
              << "BPM " << out.bpm << "\n"
              << "COUNTS " << out.channels << " " << out.patterns << " " << out.clips << " " << out.audioClips << " " << out.sounds << "\n";
    for (auto& n : out.notes) std::cout << "NOTE " << n.toStdString() << "\n";
    return 0;
}
