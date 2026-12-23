// Command line receiver: the plugin's link without the plugin. Prints the QR link, waits for one
// project, saves it and answers the phone. Used by tests/link-test.mjs (and handy for debugging).
//
//   mdl-receive <out.zip> [--server host:port] [--insecure-ws] [--no-ice] [--reply-fail]
//               [--ca <pem file>] [--until-code]
//   mdl-receive --send <project.zip> [--name <name>] [same options]   (FL Studio -> phone)
//
// --until-code stops once the pairing server has given out the code (CI checks the real
// 0.peerjs.com over verified TLS with the plugin's own CA bundle this way).
//
// Prints lines the test reads: "LINK <link>", "INCOMING <name> <size> <sounds>", "RECEIVED <path>",
// "FAILED <text>"; when sending also "SENT" and "SAVED <ok> <text>".
#include "QrReceiver.h"

#include <condition_variable>
#include <cstdio>
#include <cstring>
#include <fstream>
#include <iterator>
#include <iostream>
#include <mutex>
#include <string>
#include <thread>
#include <chrono>

int main(int argc, char** argv) {
    if (argc < 2) {
        std::fprintf(stderr, "usage: mdl-receive <out.zip> [--server host:port] [--insecure-ws] [--no-ice] [--reply-fail]\n");
        return 2;
    }
    mdl::PairingServer server;
    bool replyFail = false, untilCode = false;
    std::string sendPath, sendName = "FL project";
    const bool sending = std::string(argv[1]) == "--send";
    if (sending && argc < 3) return 2;
    if (sending) sendPath = argv[2];
    for (int i = sending ? 3 : 2; i < argc; ++i) {
        std::string a = argv[i];
        if (a == "--name" && i + 1 < argc) {
            sendName = argv[++i];
        } else if (a == "--server" && i + 1 < argc) {
            std::string hp = argv[++i];
            auto colon = hp.rfind(':');
            server.host = hp.substr(0, colon);
            server.port = std::stoi(hp.substr(colon + 1));
        } else if (a == "--insecure-ws") {
            server.secure = false;
        } else if (a == "--no-ice") {
            server.defaultIce = false;
        } else if (a == "--reply-fail") {
            replyFail = true;
        } else if (a == "--until-code") {
            untilCode = true;
        } else if (a == "--ca" && i + 1 < argc) {
            std::ifstream in(argv[++i], std::ios::binary);
            server.caPem.assign(std::istreambuf_iterator<char>(in), std::istreambuf_iterator<char>());
        }
    }

    std::mutex m;
    std::condition_variable cv;
    bool over = false;
    int status = 1;
    mdl::QrReceiver* self = nullptr;

    mdl::ReceiverEvents ev;
    ev.code = [&](const std::string& code) {
        std::cout << "LINK " << (sending ? mdl::QrReceiver::sendLink(code) : mdl::QrReceiver::link(code)) << std::endl;
        if (!untilCode) return;
        std::lock_guard<std::mutex> lock(m);
        over = true;
        status = 0;
        cv.notify_all();
    };
    ev.connecting = [] { std::cout << "CONNECTING" << std::endl; };
    ev.connected = [] { std::cout << "CONNECTED" << std::endl; };
    ev.incoming = [](const std::string& name, int64_t size, int sounds) {
        std::cout << "INCOMING " << name << " " << size << " " << sounds << std::endl;
    };
    ev.progress = [](int64_t done, int64_t total) { std::cout << "PROGRESS " << done << " " << total << std::endl; };
    ev.trouble = [&](const std::string& text) {
        std::cout << "TROUBLE " << text << std::endl;
        if (!untilCode) return;
        std::lock_guard<std::mutex> lock(m);
        over = true;
        cv.notify_all();
    };
    ev.received = [&](const std::string& path) {
        std::cout << "RECEIVED " << path << std::endl;
        if (replyFail) self->reply(false, "Test: couldn't open it.");
        else self->reply(true, "Test: it's in FL Studio.");
        std::lock_guard<std::mutex> lock(m);
        over = true;
        status = 0;
        cv.notify_all();
    };
    ev.sent = [] { std::cout << "SENT" << std::endl; };
    ev.saved = [&](bool ok, const std::string& text) {
        std::cout << "SAVED " << (ok ? "ok" : "fail") << " " << text << std::endl;
        std::lock_guard<std::mutex> lock(m);
        over = true;
        status = ok ? 0 : 3;
        cv.notify_all();
    };
    ev.failed = [&](const std::string& text) {
        std::cout << "FAILED " << text << std::endl;
        std::lock_guard<std::mutex> lock(m);
        over = true;
        cv.notify_all();
    };

    mdl::QrReceiver receiver(server, ev, sending ? std::string() : std::string(argv[1]));
    self = &receiver;
    if (sending) receiver.startSending(sendPath, sendName, 0);
    else receiver.start();
    std::unique_lock<std::mutex> lock(m);
    cv.wait(lock, [&] { return over; });
    lock.unlock();
    // Let the "saved" answer reach the phone before hanging up.
    if (!untilCode) std::this_thread::sleep_for(std::chrono::milliseconds(2000));
    return status;
}
