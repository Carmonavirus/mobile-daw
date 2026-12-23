#pragma once
#include <juce_events/juce_events.h>
#include "QrReceiver.h"
#include "ReceivedProject.h"

/** The PeerJS pairing server (0.peerjs.com, or MDL_PAIRING_SERVER=host:port for tests). */
mdl::PairingServer mdlPairingServer();

/**
 * What the plugin window shows, kept by the plugin instance (so closing the window doesn't stop a
 * transfer). Everything here runs on the message thread; the link's events are hopped over.
 */
class LinkSession : public juce::ChangeBroadcaster {
public:
    enum class Stage { Idle, Showing, Working, Done, Failed };

    LinkSession();
    ~LinkSession() override;

    Stage stage() const { return stage_; }
    /** Showing: what the QR code holds. */
    juce::String link() const { return link_; }
    /** Working / Failed: what is happening, in words. */
    juce::String title() const { return title_; }
    juce::String text() const { return text_; }
    /** Working: 0..1, or < 0 when unknown. */
    float progress() const { return progress_; }
    /** Showing: a note when the pairing server can't be reached (still retrying). */
    juce::String trouble() const { return trouble_; }
    /** Done: the project that arrived. */
    const ReceivedProject& project() const { return project_; }

    /** Shows a code unless one is up, a transfer runs or a project is shown. */
    void begin();
    /** Drops a code that is up (the other tab was opened); a transfer that runs goes on. */
    void pause();
    /** Leaves the shown project and waits for the next one. */
    void receiveAnother();
    /** Shows an earlier project again (plugin state restored with a saved FL project). */
    void restore(const juce::File& folder);

private:
    void set(Stage s, juce::String title = {}, juce::String text = {}, float progress = -1.0f);
    void received(const juce::String& path);
    void unpacked(ReceivedProject p, juce::String error);
    juce::File incomingFile() const;

    Stage stage_ = Stage::Idle;
    juce::String link_, title_, text_, trouble_, incomingName_;
    float progress_ = -1.0f;
    bool busy_ = false; // a phone is connected and sending
    ReceivedProject project_;
    std::unique_ptr<mdl::QrReceiver> receiver_;

    JUCE_DECLARE_WEAK_REFERENCEABLE(LinkSession)
};
