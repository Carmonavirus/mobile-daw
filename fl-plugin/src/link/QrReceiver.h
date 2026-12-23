#pragma once
// The computer side of Transfer by QR, in C++. It speaks exactly what the phone's
// assets/qr/qr-transfer.js speaks: it registers a random code with the PeerJS pairing server
// (signalling only), the phone scans mobiledaw://qr/<code>/fl and connects, and the project
// .zip comes over a WebRTC data channel, device to device:
//
//   phone -> {"t":"hello","v":1,"role":"send"}       us -> {"t":"hello","v":1,"role":"receive","app":"fl"}
//   phone -> {"t":"meta","name":..,"size":..,"sounds":..}, binary chunks..., {"t":"end"}
//   us    -> {"t":"saved","ok":true|false,"text":".."}  (after reply())
//
// It can also send (FL Studio -> phone): startSending() shows mobiledaw://qr/<code>/send, the
// phone scans it with "FL Studio -> this phone" (or any receive), and the roles swap:
//
//   us    -> {"t":"hello","v":1,"role":"send","app":"fl"}, meta, binary chunks..., end
//   phone -> {"t":"saved","ok":..,"text":..} once it has opened the project
//
// Every event is delivered on the receiver's own worker thread; the plugin hops them to its
// message thread. Nothing here blocks the caller.
#include <cstdint>
#include <functional>
#include <memory>
#include <string>
#include <vector>

namespace mdl {

struct PairingServer {
    std::string host = "0.peerjs.com";
    int port = 443;
    std::string path = "/";
    bool secure = true;
    std::string key = "peerjs";
    /** PEM bundle of trusted roots for the secure WebSocket (empty: don't verify). */
    std::string caPem;
    /** ICE servers ("stun:host:port", "turn:user:pass@host:port"); empty list = PeerJS's defaults. */
    std::vector<std::string> iceServers;
    bool defaultIce = true;
};

struct ReceiverEvents {
    std::function<void(const std::string& code)> code;  // show qrLink(code) now
    std::function<void()> connecting;                   // the phone found us
    std::function<void()> connected;                    // said hello; waiting for the project
    std::function<void(const std::string& name, int64_t size, int sounds)> incoming;
    std::function<void(int64_t done, int64_t total)> progress;
    std::function<void(const std::string& path)> received;  // all bytes are in path; call reply()
    std::function<void(const std::string& text)> failed;    // stopped, with a text for the user
    std::function<void(const std::string& text)> trouble;   // can't reach the server; still retrying
    // Sending only:
    std::function<void()> sent;                                  // every byte is out; waiting for the phone
    std::function<void(bool ok, const std::string& text)> saved; // the phone's answer
};

class QrReceiver {
public:
    /** [downloadPath]: where the incoming .zip is written (replaced each time). */
    QrReceiver(PairingServer server, ReceiverEvents events, std::string downloadPath);
    ~QrReceiver();

    QrReceiver(const QrReceiver&) = delete;
    QrReceiver& operator=(const QrReceiver&) = delete;

    /** Registers a fresh code and waits for a phone. Restarts if already running. */
    void start();
    /**
     * Registers a fresh code and sends the file at [zipPath] (a Mobile DAW project .zip named
     * [name], with [sounds] sounds) to the phone that scans it. Restarts if already running.
     */
    void startSending(const std::string& zipPath, const std::string& name, int sounds);
    /** After received(): tells the phone how it went, then hangs up. */
    void reply(bool ok, const std::string& text);
    void stop();

    /** What the QR code holds. "fl" tells the phone to send the FL Studio package. */
    static std::string link(const std::string& code) { return "mobiledaw://qr/" + code + "/fl"; }
    /** The QR code while sending: "send" is what any Mobile DAW receives from. */
    static std::string sendLink(const std::string& code) { return "mobiledaw://qr/" + code + "/send"; }
    static std::string newCode();

    struct Impl;

private:
    std::shared_ptr<Impl> impl;
};

} // namespace mdl
