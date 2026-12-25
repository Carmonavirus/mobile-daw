#include "QrReceiver.h"

#include <rtc/rtc.hpp>
#include <nlohmann/json.hpp>

#include <atomic>
#include <chrono>
#include <condition_variable>
#include <deque>
#include <filesystem>
#include <fstream>
#include <mutex>
#include <random>
#include <thread>

namespace mdl {

using json = nlohmann::json;
using Clock = std::chrono::steady_clock;

namespace {
constexpr int kVersion = 1;
constexpr const char* kPrefix = "mobile-daw-qr-"; // same as qr-transfer.js
constexpr const char* kPeerJsVersion = "1.5.5";   // the PeerJS the phone bundles
constexpr auto kHeartbeat = std::chrono::seconds(5);
constexpr auto kConnectTimeout = std::chrono::seconds(30);
constexpr auto kRetry = std::chrono::seconds(3);
constexpr size_t kChunk = 64 * 1024;          // same as qr-transfer.js
constexpr size_t kHighWater = 1024 * 1024;    // pause sending above this much in flight

const char* const kNoServer = "Couldn't reach the pairing server. Check that this computer is online; it tries again by itself.";
const char* const kNoConnect = "The phone and this computer couldn't connect. Put both on the same Wi-Fi (or the phone on mobile data) and scan again.";
const char* const kDropped = "The connection dropped before the whole project was here. Keep the phone's screen on and try again.";

std::string randomToken(int n) {
    static const char abc[] = "abcdefghijkmnpqrstuvwxyz23456789";
    std::random_device rd;
    std::string s;
    for (int i = 0; i < n; ++i) s += abc[rd() % (sizeof(abc) - 1)];
    return s;
}
} // namespace

std::string QrReceiver::newCode() { return randomToken(12); }

struct QrReceiver::Impl : std::enable_shared_from_this<QrReceiver::Impl> {
    PairingServer server;
    ReceiverEvents events;
    std::string path;

    // Worker thread: every state change happens here, one task at a time.
    std::thread worker;
    std::mutex m;
    std::condition_variable cv;
    std::deque<std::function<void()>> tasks;
    bool quit = false;

    // Bumped on every start/stop: callbacks from an older connection are dropped.
    std::atomic<int> gen{0};

    // ---- state (worker thread only)
    bool running = false;
    std::string code;
    std::shared_ptr<rtc::WebSocket> ws;
    std::shared_ptr<rtc::PeerConnection> pc;
    std::shared_ptr<rtc::DataChannel> dc;
    std::string remote, connectionId;
    bool helloSent = false, ready = false, finished = false, done = false, wsOpen = false;
    std::ofstream file;
    int64_t size = 0, got = 0;

    // Sending (FL Studio -> phone).
    bool sending = false;
    std::string sendPath, sendName;
    int sendSounds = 0;
    std::ifstream source;
    bool pumping = false, sentAll = false;
    Clock::time_point lastProgress{}, nextHeartbeat{}, connectDeadline = Clock::time_point::max(),
                      closeAt = Clock::time_point::max(), reconnectAt = Clock::time_point::max();

    Impl(PairingServer s, ReceiverEvents e, std::string p) : server(std::move(s)), events(std::move(e)), path(std::move(p)) {}

    void launch() {
        worker = std::thread([this] { loop(); });
    }

    void shutdown() {
        post([this] { teardown(); running = false; });
        {
            std::lock_guard<std::mutex> lock(m);
            quit = true;
        }
        cv.notify_all();
        if (worker.joinable()) worker.join();
    }

    void post(std::function<void()> fn) {
        {
            std::lock_guard<std::mutex> lock(m);
            tasks.push_back(std::move(fn));
        }
        cv.notify_all();
    }

    /** For library callbacks: runs [fn] on the worker unless the connection has moved on. */
    template <typename F> auto guard(F fn) {
        std::weak_ptr<Impl> weak = shared_from_this();
        int g = gen.load();
        return [weak, g, fn](auto&&... args) {
            auto self = weak.lock();
            if (!self || self->gen.load() != g) return;
            auto bound = std::bind(fn, self.get(), std::forward<decltype(args)>(args)...);
            self->post([self = self.get(), g, bound]() mutable {
                if (self->gen.load() == g) bound();
            });
        };
    }

    void loop() {
        for (;;) {
            std::deque<std::function<void()>> now;
            {
                std::unique_lock<std::mutex> lock(m);
                cv.wait_for(lock, std::chrono::milliseconds(200), [this] { return quit || !tasks.empty(); });
                now.swap(tasks);
                if (quit && now.empty()) break;
            }
            for (auto& t : now) {
                try { t(); } catch (const std::exception& e) { fail(std::string("Something went wrong: ") + e.what()); }
            }
            try { tick(); } catch (...) {}
            std::lock_guard<std::mutex> lock(m);
            if (quit && tasks.empty()) break;
        }
        teardown();
    }

    void tick() {
        if (!running) return;
        auto now = Clock::now();
        if (wsOpen && now >= nextHeartbeat) {
            sendServer({{"type", "HEARTBEAT"}});
            nextHeartbeat = now + kHeartbeat;
        }
        if (now >= connectDeadline && !ready) { fail(kNoConnect); return; }
        if (now >= closeAt) { teardown(); running = false; return; }
        if (now >= reconnectAt) { reconnectAt = Clock::time_point::max(); openSocket(); }
    }

    // ---------------------------------------------------------------- lifecycle

    void begin() {
        teardown();
        running = true;
        code = newCode();
        openSocket();
    }

    void teardown() {
        ++gen;
        auto d = std::move(dc);
        auto p = std::move(pc);
        auto w = std::move(ws);
        if (d) { d->resetCallbacks(); try { d->close(); } catch (...) {} }
        if (p) { p->resetCallbacks(); try { p->close(); } catch (...) {} }
        if (w) { w->resetCallbacks(); try { w->close(); } catch (...) {} }
        if (file.is_open()) file.close();
        if (source.is_open()) source.close();
        pumping = sentAll = false;
        remote.clear();
        connectionId.clear();
        helloSent = ready = finished = done = wsOpen = false;
        size = got = 0;
        connectDeadline = closeAt = reconnectAt = Clock::time_point::max();
    }

    void fail(const std::string& text) {
        if (!running) return;
        if (dc && dc->isOpen()) { try { dc->send(json{{"t", "bye"}}.dump()); } catch (...) {} }
        teardown();
        running = false;
        if (events.failed) events.failed(text);
    }

    // ---------------------------------------------------------------- pairing server

    std::string socketUrl() const {
        std::string url = (server.secure ? "wss://" : "ws://") + server.host + ":" + std::to_string(server.port) + server.path;
        if (url.back() != '/') url += '/';
        url += "peerjs?key=" + server.key + "&id=" + kPrefix + code + "&token=" + randomToken(10) + "&version=" + kPeerJsVersion;
        return url;
    }

    void openSocket() {
        if (ws) { ws->resetCallbacks(); try { ws->close(); } catch (...) {} ws.reset(); }
        rtc::WebSocket::Configuration cfg;
        if (server.secure) {
            if (server.caPem.empty()) cfg.disableTlsVerification = true;
            else cfg.caCertificatePemFile = server.caPem; // PEM text is accepted too (Mbed TLS)
        }
        cfg.connectionTimeout = std::chrono::milliseconds(15000);
        ws = std::make_shared<rtc::WebSocket>(cfg);
        ws->onOpen(guard([](Impl* s) { s->wsOpen = true; s->nextHeartbeat = Clock::now() + kHeartbeat; }));
        ws->onClosed(guard([](Impl* s) { s->socketLost(); }));
        ws->onError(guard([](Impl* s, std::string) { s->socketLost(); }));
        ws->onMessage(guard([](Impl* s, rtc::message_variant msg) {
            if (auto* text = std::get_if<std::string>(&msg)) s->onServer(*text);
        }));
        ws->open(socketUrl());
    }

    void socketLost() {
        wsOpen = false;
        if (!running || pc) return; // once the phone talks to us directly the server isn't needed
        // Waiting for a scan: keep the same code and quietly try again; say so after two misses.
        reconnectAt = Clock::now() + kRetry;
        if (++misses == 2 && events.trouble) events.trouble(kNoServer);
    }
    int misses = 0;

    void sendServer(const json& j) {
        if (ws && ws->isOpen()) ws->send(j.dump());
    }

    void onServer(const std::string& text) {
        json m = json::parse(text, nullptr, false);
        if (m.is_discarded() || !m.is_object()) return;
        const std::string type = m.value("type", "");
        const std::string src = m.value("src", "");
        if (type == "OPEN") {
            misses = 0;
            wsOpen = true;
            if (events.code && !pc) events.code(code);
        } else if (type == "ID-TAKEN") {
            code = newCode(); // someone has this code: pick another
            reconnectAt = Clock::now();
        } else if (type == "ERROR" || type == "INVALID-KEY") {
            if (!pc) fail(kNoServer);
        } else if (type == "OFFER") {
            onOffer(src, m.value("payload", json::object()));
        } else if (type == "CANDIDATE") {
            if (!pc || src != remote) return;
            const json& c = m["payload"]["candidate"];
            if (!c.is_object()) return;
            std::string cand = c.value("candidate", "");
            std::string mid = c.contains("sdpMid") && c["sdpMid"].is_string() ? c["sdpMid"].get<std::string>() : "0";
            if (cand.empty()) return;
            try { pc->addRemoteCandidate(rtc::Candidate(cand, mid)); } catch (...) {}
        } else if (type == "LEAVE" || type == "EXPIRE") {
            if (src == remote && !ready && pc) fail("The phone stopped before the project was sent. Scan the code again.");
        }
    }

    // ---------------------------------------------------------------- WebRTC

    rtc::Configuration iceConfig() const {
        rtc::Configuration c;
        std::vector<std::string> urls = server.iceServers;
        if (server.defaultIce && urls.empty()) {
            // PeerJS's own defaults, the same the phone uses.
            urls = {"stun:stun.l.google.com:19302",
                    "turn:peerjs:peerjsp@eu-0.turn.peerjs.com:3478",
                    "turn:peerjs:peerjsp@us-0.turn.peerjs.com:3478"};
        }
        for (auto& u : urls) {
            try { c.iceServers.emplace_back(u); } catch (...) {}
        }
        c.maxMessageSize = 1024 * 1024;
        return c;
    }

    void onOffer(const std::string& src, const json& payload) {
        if (pc || src.empty()) return; // already busy with a phone
        if (payload.value("type", "data") != "data") return;
        const json& sdp = payload["sdp"];
        if (!sdp.is_object()) return;
        remote = src;
        connectionId = payload.value("connectionId", "");
        pc = std::make_shared<rtc::PeerConnection>(iceConfig());
        pc->onLocalDescription(guard([](Impl* s, rtc::Description d) {
            s->sendServer({{"type", "ANSWER"},
                           {"dst", s->remote},
                           {"payload", {{"sdp", {{"type", d.typeString()}, {"sdp", std::string(d)}}},
                                        {"type", "data"},
                                        {"connectionId", s->connectionId},
                                        {"browser", "mobile-daw-link"}}}});
        }));
        pc->onLocalCandidate(guard([](Impl* s, rtc::Candidate c) {
            s->sendServer({{"type", "CANDIDATE"},
                           {"dst", s->remote},
                           {"payload", {{"candidate", {{"candidate", c.candidate()}, {"sdpMid", c.mid()}, {"sdpMLineIndex", 0}}},
                                        {"type", "data"},
                                        {"connectionId", s->connectionId}}}});
        }));
        pc->onStateChange(guard([](Impl* s, rtc::PeerConnection::State st) {
            using S = rtc::PeerConnection::State;
            if (st == S::Failed) s->fail(s->ready ? kDropped : kNoConnect);
            else if ((st == S::Disconnected || st == S::Closed) && !s->done && !s->waitingOk()) s->fail(s->ready ? s->droppedText() : kNoConnect);
        }));
        pc->onDataChannel(guard([](Impl* s, std::shared_ptr<rtc::DataChannel> channel) { s->attach(std::move(channel)); }));
        if (events.connecting) events.connecting();
        connectDeadline = Clock::now() + kConnectTimeout;
        pc->setRemoteDescription(rtc::Description(sdp.value("sdp", ""), sdp.value("type", "offer")));
    }

    void attach(std::shared_ptr<rtc::DataChannel> channel) {
        if (dc) { try { channel->close(); } catch (...) {} return; }
        dc = std::move(channel);
        dc->onOpen(guard([](Impl* s) { s->hello(); }));
        dc->onClosed(guard([](Impl* s) {
            if (!s->done && !s->waitingOk()) s->fail(s->ready ? s->droppedText() : "The phone closed the connection.");
        }));
        dc->onMessage(guard([](Impl* s, rtc::message_variant msg) { s->onData(std::move(msg)); }));
        if (dc->isOpen()) hello();
    }

    /** Receiving: all bytes are in, a closed connection is fine. Sending: the phone must answer first. */
    bool waitingOk() const { return finished && !sending; }
    std::string droppedText() const {
        if (sending && sentAll) return "The phone hung up before it said the project opened. Look on the phone; if it isn't there, send again.";
        return sending ? "The connection dropped before the whole project was on the phone. Keep the phone's screen on and try again." : kDropped;
    }

    void hello() {
        if (helloSent || !dc) return;
        helloSent = true;
        dc->send(json{{"t", "hello"}, {"v", kVersion}, {"role", sending ? "send" : "receive"}, {"app", "fl"}}.dump());
    }

    // ---------------------------------------------------------------- the transfer

    void onData(rtc::message_variant msg) {
        if (auto* bin = std::get_if<rtc::binary>(&msg)) { onChunk(*bin); return; }
        json m = json::parse(std::get<std::string>(msg), nullptr, false);
        if (m.is_discarded() || !m.is_object()) return;
        const std::string t = m.value("t", "");
        if (t == "hello") {
            if (m.value("v", 0) > kVersion) { fail("The phone has a newer Mobile DAW. Update Mobile DAW Link in FL Studio first."); return; }
            if (m.value("role", "") != (sending ? "receive" : "send")) {
                fail(sending ? "The phone is set to send. On the phone choose \"FL Studio \xE2\x86\x92 this phone\" and scan the code again."
                             : "The phone is set to receive. On the phone choose \"This phone \xE2\x86\x92 FL Studio\" and scan the code again.");
                try { dc->send(json{{"t", "bye"}}.dump()); } catch (...) {}
                return;
            }
            ready = true;
            connectDeadline = Clock::time_point::max();
            if (events.connected) events.connected();
            if (sending) beginSending();
        } else if (t == "meta") {
            size = m.value("size", int64_t{0});
            got = 0;
            std::error_code ec;
            auto p = std::filesystem::u8path(path);
            std::filesystem::create_directories(p.parent_path(), ec);
            if (file.is_open()) file.close();
            file.open(p, std::ios::binary | std::ios::trunc);
            if (!file) { fail("Couldn't save the project on this computer (no space, or the folder is read-only)."); return; }
            if (events.incoming) events.incoming(m.value("name", std::string("Project")), size, m.value("sounds", 0));
        } else if (t == "end") {
            if (file.is_open()) file.close();
            if (got != size) { fail("Part of the project went missing on the way. Try again."); return; }
            finished = true;
            if (events.progress) events.progress(size, size);
            if (events.received) events.received(path);
        } else if (t == "saved") {
            if (!sending) return;
            done = true;
            if (events.saved) events.saved(m.value("ok", false), m.value("text", std::string()));
            closeAt = Clock::now() + std::chrono::milliseconds(500);
        } else if (t == "bye") {
            if (!done) fail("The phone stopped the transfer.");
        }
    }

    // ---------------------------------------------------------------- sending

    void beginSending() {
        source.open(std::filesystem::u8path(sendPath), std::ios::binary);
        if (!source) { fail("The package to send is gone. Make it again."); return; }
        source.seekg(0, std::ios::end);
        size = static_cast<int64_t>(source.tellg());
        source.seekg(0);
        got = 0;
        dc->send(json{{"t", "meta"}, {"name", sendName}, {"size", size}, {"sounds", sendSounds}}.dump());
        dc->setBufferedAmountLowThreshold(kHighWater / 4);
        dc->onBufferedAmountLow(guard([](Impl* s) { s->pump(); }));
        pumping = true;
        pump();
    }

    /** Sends chunks until the channel's buffer is full; onBufferedAmountLow brings us back. */
    void pump() {
        if (!pumping || !dc || !dc->isOpen()) return;
        std::vector<std::byte> buf(kChunk);
        while (got < size) {
            if (dc->bufferedAmount() > kHighWater) return;
            const auto n = static_cast<size_t>(std::min<int64_t>(static_cast<int64_t>(kChunk), size - got));
            source.read(reinterpret_cast<char*>(buf.data()), static_cast<std::streamsize>(n));
            if (static_cast<size_t>(source.gcount()) != n) { fail("Couldn't read the package to send."); return; }
            dc->send(buf.data(), n);
            got += static_cast<int64_t>(n);
            auto now = Clock::now();
            if (now - lastProgress >= std::chrono::milliseconds(150) || got >= size) {
                lastProgress = now;
                if (events.progress) events.progress(got, size);
            }
        }
        pumping = false;
        source.close();
        dc->send(json{{"t", "end"}}.dump());
        finished = true; // the phone may close once it has everything
        sentAll = true;
        if (events.sent) events.sent();
    }

    void onChunk(const rtc::binary& bytes) {
        if (!file.is_open()) return;
        file.write(reinterpret_cast<const char*>(bytes.data()), static_cast<std::streamsize>(bytes.size()));
        if (!file) { fail("Couldn't save the project on this computer (is the disk full?)."); return; }
        got += static_cast<int64_t>(bytes.size());
        auto now = Clock::now();
        if (now - lastProgress >= std::chrono::milliseconds(150) || got >= size) {
            lastProgress = now;
            if (events.progress) events.progress(got, size);
        }
    }

    void replyNow(bool ok, const std::string& text) {
        if (!dc || !running) return;
        done = true;
        try { dc->send(json{{"t", "saved"}, {"ok", ok}, {"text", text}}.dump()); } catch (...) {}
        closeAt = Clock::now() + std::chrono::milliseconds(1500);
    }
};

QrReceiver::QrReceiver(PairingServer server, ReceiverEvents events, std::string downloadPath)
    : impl(std::make_shared<Impl>(std::move(server), std::move(events), std::move(downloadPath))) {
    impl->launch();
}

QrReceiver::~QrReceiver() { impl->shutdown(); }

void QrReceiver::start() {
    auto* i = impl.get();
    i->post([i] { i->sending = false; i->begin(); });
}

void QrReceiver::startSending(const std::string& zipPath, const std::string& name, int sounds) {
    auto* i = impl.get();
    i->post([i, zipPath, name, sounds] {
        i->sending = true;
        i->sendPath = zipPath;
        i->sendName = name;
        i->sendSounds = sounds;
        i->begin();
    });
}

void QrReceiver::reply(bool ok, const std::string& text) {
    auto* i = impl.get();
    i->post([i, ok, text] { i->replyNow(ok, text); });
}

void QrReceiver::stop() {
    auto* i = impl.get();
    i->post([i] { i->teardown(); i->running = false; });
}

} // namespace mdl
