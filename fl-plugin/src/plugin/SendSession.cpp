#include "SendSession.h"
#include "LinkSession.h"

namespace {
juce::String megabytes(int64_t bytes) {
    return juce::String(juce::jmax(0.1, static_cast<double>(bytes) / (1024.0 * 1024.0)), 1) + " MB";
}
} // namespace

SendSession::SendSession(std::atomic<double>& hostBpm) : hostBpm_(hostBpm) {
    // Test hook (fl-plugin/tests/plugin-test.mjs): MDL_SEND_FILES="a.flp|b.wav" sends them at once.
    auto files = juce::SystemStats::getEnvironmentVariable("MDL_SEND_FILES", {});
    if (files.isNotEmpty()) {
        add(juce::StringArray::fromTokens(files, "|", ""));
        juce::WeakReference<SendSession> weak(this);
        juce::MessageManager::callAsync([weak] { if (auto* s = weak.get()) s->send(); });
    }
}

SendSession::~SendSession() {
    ++generation_;
    peer_.reset();
}

bool SendSession::wanted(const juce::File& f) {
    return PhonePackage::isFlp(f) || PhonePackage::isAudio(f) || PhonePackage::isMidi(f);
}

juce::File SendSession::workDir() const {
    return juce::File::getSpecialLocation(juce::File::tempDirectory).getChildFile("Mobile DAW Link").getChildFile("to-phone");
}

void SendSession::set(Stage s, juce::String title, juce::String text, float progress) {
    static const auto statusFile = juce::SystemStats::getEnvironmentVariable("MDL_STATUS_FILE", {});
    if (statusFile.isNotEmpty() && (s != stage_ || title != title_ || text != text_)) {
        static const char* names[] = {"send-picking", "send-packing", "send-showing", "send-working", "send-done", "send-failed"};
        juce::File(statusFile).appendText(juce::String(names[static_cast<int>(s)]) + "\t" + link_ + "\t" + title + "\t" + text.replaceCharacter('\n', ' ') + "\n");
    }
    stage_ = s;
    title_ = std::move(title);
    text_ = std::move(text);
    progress_ = progress;
    sendChangeMessage();
}

void SendSession::add(const juce::StringArray& paths) {
    if (stage_ != Stage::Picking) back();
    juce::StringArray skipped;
    auto take = [&](const juce::File& f) {
        if (PhonePackage::isFlp(f)) flp_ = f; // one project at a time: the last one wins
        else if (wanted(f)) files_.addIfNotAlreadyThere(f);
        else skipped.add(f.getFileName());
    };
    for (auto& p : paths) {
        juce::File f(p);
        if (f.isDirectory()) {
            int n = 0;
            for (const auto& e : juce::RangedDirectoryIterator(f, true, "*", juce::File::findFiles)) {
                if (wanted(e.getFile())) take(e.getFile());
                if (++n > 2000) break;
            }
        } else if (f.existsAsFile()) {
            take(f);
        }
    }
    skipped_ = skipped.isEmpty() ? juce::String()
                                 : "Left out (not an .flp, audio or MIDI file): " + skipped.joinIntoString(", ");
    set(Stage::Picking);
}

void SendSession::remove(const juce::File& f) {
    if (f == flp_) flp_ = juce::File();
    files_.removeAllInstancesOf(f);
    skipped_.clear();
    set(Stage::Picking);
}

void SendSession::clear() {
    back();
    flp_ = juce::File();
    files_.clear();
    skipped_.clear();
    set(Stage::Picking);
}

void SendSession::back() {
    ++generation_;
    if (peer_ != nullptr) peer_->stop();
    link_.clear();
    trouble_.clear();
    set(Stage::Picking);
}

void SendSession::pause() {
    // Keep a transfer that is running; otherwise drop the code (it would wait forever).
    if (stage_ == Stage::Working) return;
    if (stage_ == Stage::Showing || stage_ == Stage::Packing) back();
}

void SendSession::send() {
    if (!hasInput()) return;
    if (peer_ != nullptr) peer_->stop();
    const int gen = ++generation_;
    link_.clear();
    trouble_.clear();
    set(Stage::Packing, "Packing", juce::String::fromUTF8("Reading the project and converting its sounds\u2026"));
    PhonePackage::Input in{flp_, files_, hostBpm_.load()};
    juce::WeakReference<SendSession> weak(this);
    const auto dir = workDir();
    juce::Thread::launch([weak, in, dir, gen] {
        PhonePackage p;
        juce::String error;
        if (!PhonePackage::build(in, dir, p, error) && error.isEmpty()) error = "Couldn't make the package.";
        juce::MessageManager::callAsync([weak, p, error, gen] {
            if (auto* s = weak.get()) s->packed(p, error, gen);
        });
    });
}

void SendSession::packed(PhonePackage p, juce::String error, int generation) {
    if (generation != generation_) return; // the user moved on
    if (error.isNotEmpty() && !p.zip.existsAsFile()) {
        set(Stage::Failed, "Couldn't send that", error);
        return;
    }
    package_ = std::move(p);
    ensureLink();
    set(Stage::Packing, "One moment", juce::String::fromUTF8("Making a QR code\u2026"));
    peer_->startSending(package_.zip.getFullPathName().toStdString(), package_.name.toStdString(), package_.sounds);
}

void SendSession::ensureLink() {
    if (peer_ != nullptr) return;
    juce::WeakReference<SendSession> weak(this);
    auto onMain = [weak](std::function<void(SendSession&)> fn) {
        juce::MessageManager::callAsync([weak, fn] {
            if (auto* s = weak.get()) fn(*s);
        });
    };
    mdl::ReceiverEvents ev;
    ev.code = [onMain](const std::string& code) {
        onMain([code](SendSession& s) {
            if (s.stage_ != Stage::Packing && s.stage_ != Stage::Showing) return;
            s.link_ = mdl::QrReceiver::sendLink(code);
            s.trouble_.clear();
            s.set(Stage::Showing);
        });
    };
    ev.trouble = [onMain](const std::string& text) {
        onMain([text](SendSession& s) {
            s.trouble_ = juce::String::fromUTF8(text.c_str());
            s.sendChangeMessage();
        });
    };
    ev.connecting = [onMain] {
        onMain([](SendSession& s) { s.set(Stage::Working, "Connecting", juce::String::fromUTF8("Found your phone, linking up\u2026")); });
    };
    ev.connected = [onMain] {
        onMain([](SendSession& s) {
            s.set(Stage::Working, "Sending \"" + s.package_.name + "\"",
                  megabytes(s.package_.zip.getSize()) + ". Keep the phone's screen on.", 0.0f);
        });
    };
    ev.progress = [onMain](int64_t done, int64_t total) {
        onMain([done, total](SendSession& s) {
            if (s.stage_ != Stage::Working) return;
            s.progress_ = total > 0 ? static_cast<float>(static_cast<double>(done) / static_cast<double>(total)) : -1.0f;
            s.sendChangeMessage();
        });
    };
    ev.sent = [onMain] {
        onMain([](SendSession& s) { s.set(Stage::Working, "Sent", juce::String::fromUTF8("Waiting for your phone to open it\u2026"), 1.0f); });
    };
    ev.saved = [onMain](bool ok, const std::string& text) {
        onMain([ok, text](SendSession& s) {
            auto t = juce::String::fromUTF8(text.c_str());
            if (ok) s.set(Stage::Done, "On your phone", t.isEmpty() ? "\"" + s.package_.name + "\" is open on your phone." : t);
            else s.set(Stage::Failed, "The phone couldn't open it", t.isEmpty() ? juce::String("The phone couldn't read the project.") : t);
        });
    };
    ev.failed = [onMain](const std::string& text) {
        onMain([text](SendSession& s) { s.set(Stage::Failed, "Transfer stopped", juce::String::fromUTF8(text.c_str())); });
    };
    peer_ = std::make_unique<mdl::QrReceiver>(mdlPairingServer(), std::move(ev), std::string());
}
