#include "LinkSession.h"
#include "BinaryData.h"

namespace {
juce::String megabytes(int64_t bytes) {
    return juce::String(static_cast<double>(bytes) / (1024.0 * 1024.0), 1) + " MB";
}

} // namespace

mdl::PairingServer mdlPairingServer() {
    mdl::PairingServer s;
    s.caPem = std::string(BinaryData::cacert_pem, static_cast<size_t>(BinaryData::cacert_pemSize));
    // For testing against a local PeerServer: MDL_PAIRING_SERVER=127.0.0.1:9000 (plain ws).
    auto local = juce::SystemStats::getEnvironmentVariable("MDL_PAIRING_SERVER", {});
    if (local.containsChar(':')) {
        s.host = local.upToLastOccurrenceOf(":", false, false).toStdString();
        s.port = local.fromLastOccurrenceOf(":", false, false).getIntValue();
        s.secure = false;
    }
    return s;
}

LinkSession::LinkSession() = default;

LinkSession::~LinkSession() {
    receiver_.reset(); // joins the link's thread; late events find no session and are dropped
}

juce::File LinkSession::incomingFile() const {
    return juce::File::getSpecialLocation(juce::File::tempDirectory)
        .getChildFile("Mobile DAW Link")
        .getChildFile("incoming.zip");
}

void LinkSession::set(Stage s, juce::String title, juce::String text, float progress) {
    // Test hook (fl-plugin/tests/plugin-test.mjs): MDL_STATUS_FILE gets "<stage>\t<link>\t<title>\t<text>".
    static const auto statusFile = juce::SystemStats::getEnvironmentVariable("MDL_STATUS_FILE", {});
    if (statusFile.isNotEmpty() && (s != stage_ || title != title_ || text != text_)) {
        static const char* names[] = {"idle", "showing", "working", "done", "failed"};
        juce::File(statusFile).appendText(juce::String(names[static_cast<int>(s)]) + "\t" + link_ + "\t" + title + "\t" + text + "\n");
    }
    stage_ = s;
    if (s != Stage::Working) busy_ = false;
    title_ = std::move(title);
    text_ = std::move(text);
    progress_ = progress;
    sendChangeMessage();
}

void LinkSession::begin() {
    if (stage_ != Stage::Idle && stage_ != Stage::Failed) return;
    if (receiver_ == nullptr) {
        juce::WeakReference<LinkSession> weak(this);
        // Every event comes from the link's own thread: hop to the message thread.
        auto onMain = [weak](std::function<void(LinkSession&)> fn) {
            juce::MessageManager::callAsync([weak, fn] {
                if (auto* s = weak.get()) fn(*s);
            });
        };
        mdl::ReceiverEvents ev;
        ev.code = [onMain](const std::string& code) {
            onMain([code](LinkSession& s) {
                if (s.stage_ != Stage::Showing && s.stage_ != Stage::Working) return;
                s.link_ = mdl::QrReceiver::link(code);
                s.trouble_.clear();
                s.set(Stage::Showing);
            });
        };
        ev.trouble = [onMain](const std::string& text) {
            onMain([text](LinkSession& s) {
                s.trouble_ = juce::String::fromUTF8(text.c_str());
                s.sendChangeMessage();
            });
        };
        ev.connecting = [onMain] {
            onMain([](LinkSession& s) {
                s.set(Stage::Working, "Connecting", juce::String::fromUTF8("Found your phone, linking up\u2026"));
                s.busy_ = true;
            });
        };
        ev.connected = [onMain] {
            onMain([](LinkSession& s) { s.set(Stage::Working, "Connected", juce::String::fromUTF8("Your phone is getting the project ready\u2026")); });
        };
        ev.incoming = [onMain](const std::string& name, int64_t size, int stems) {
            onMain([name, size, stems](LinkSession& s) {
                s.incomingName_ = juce::String::fromUTF8(name.c_str());
                s.set(Stage::Working, "Receiving \"" + s.incomingName_ + "\"",
                      megabytes(size) + (stems > 0 ? ", " + juce::String(stems) + (stems == 1 ? " stem" : " stems") : juce::String())
                          + ". Keep the phone's screen on.",
                      0.0f);
            });
        };
        ev.progress = [onMain](int64_t done, int64_t total) {
            onMain([done, total](LinkSession& s) {
                if (s.stage_ != Stage::Working) return;
                s.progress_ = total > 0 ? static_cast<float>(static_cast<double>(done) / static_cast<double>(total)) : -1.0f;
                s.sendChangeMessage();
            });
        };
        ev.received = [onMain](const std::string& path) {
            onMain([path](LinkSession& s) { s.received(juce::String::fromUTF8(path.c_str())); });
        };
        ev.failed = [onMain](const std::string& text) {
            onMain([text](LinkSession& s) { s.set(Stage::Failed, "Transfer stopped", juce::String::fromUTF8(text.c_str())); });
        };
        receiver_ = std::make_unique<mdl::QrReceiver>(mdlPairingServer(), std::move(ev),
                                                      incomingFile().getFullPathName().toStdString());
    }
    link_.clear();
    trouble_.clear();
    set(Stage::Working, "One moment", juce::String::fromUTF8("Making a QR code\u2026"));
    receiver_->start();
}

void LinkSession::pause() {
    if (stage_ != Stage::Showing && !(stage_ == Stage::Working && !busy_)) return;
    if (receiver_ != nullptr) receiver_->stop();
    link_.clear();
    set(Stage::Idle);
}

void LinkSession::receiveAnother() {
    project_ = {};
    stage_ = Stage::Idle;
    begin();
}

void LinkSession::restore(const juce::File& folder) {
    if (busy_) return; // don't cut off a transfer that is coming in
    auto p = ReceivedProject::load(folder);
    if (!p.valid()) return;
    if (receiver_ != nullptr) receiver_->stop();
    project_ = std::move(p);
    set(Stage::Done);
}

void LinkSession::received(const juce::String& path) {
    set(Stage::Working, "Unpacking", "Saving \"" + incomingName_ + juce::String::fromUTF8("\" next to your FL Studio projects\u2026"), 1.0f);
    juce::WeakReference<LinkSession> weak(this);
    juce::File zip(path);
    juce::Thread::launch([weak, zip] {
        juce::String error;
        auto p = ReceivedProject::unpack(zip, ReceivedProject::defaultRoot(), error);
        zip.deleteFile();
        juce::MessageManager::callAsync([weak, p, error] {
            if (auto* s = weak.get()) s->unpacked(p, error);
        });
    });
}

void LinkSession::unpacked(ReceivedProject p, juce::String error) {
    if (receiver_ == nullptr) return;
    if (!p.valid()) {
        receiver_->reply(false, error.toStdString());
        set(Stage::Failed, "Couldn't open it", error);
        return;
    }
    const int stems = p.count("Stems");
    receiver_->reply(true, ("\"" + p.name + "\" is in FL Studio" + (stems > 0 ? " with " + juce::String(stems) + (stems == 1 ? " stem" : " stems") : juce::String())
                            + ". Drag the stems from the Mobile DAW Link window onto the Playlist.").toStdString());
    project_ = std::move(p);
    set(Stage::Done);
}
