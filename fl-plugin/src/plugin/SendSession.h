#pragma once
#include <juce_events/juce_events.h>
#include <atomic>
#include "PhonePackage.h"
#include "QrReceiver.h"

/**
 * FL Studio -> phone, kept by the plugin instance like LinkSession: the files the user dropped
 * (a saved .flp, audio, MIDI), then the package, the "send" QR code and the transfer.
 * Everything here runs on the message thread.
 */
class SendSession : public juce::ChangeBroadcaster {
public:
    enum class Stage { Picking, Packing, Showing, Working, Done, Failed };

    explicit SendSession(std::atomic<double>& hostBpm);
    ~SendSession() override;

    Stage stage() const { return stage_; }
    juce::String link() const { return link_; }
    juce::String title() const { return title_; }
    juce::String text() const { return text_; }
    float progress() const { return progress_; }
    juce::String trouble() const { return trouble_; }

    /** What will be sent: the .flp (at most one) and audio / MIDI files. */
    const juce::File& flp() const { return flp_; }
    const juce::Array<juce::File>& files() const { return files_; }
    bool hasInput() const { return flp_ != juce::File() || !files_.isEmpty(); }
    /** Picking: files that were dropped but can't go (not .flp, audio or MIDI). */
    juce::String skipped() const { return skipped_; }

    /** The package being sent (Showing / Working / Done). */
    const PhonePackage& package() const { return package_; }

    /** Adds dropped files and folders (folders: what's inside). */
    void add(const juce::StringArray& paths);
    void remove(const juce::File& f);
    void clear();
    /** Packs everything and shows a code. Also "send again". */
    void send();
    /** Back to the list of files (stops a code that is up). */
    void back();
    /** Stops any code or transfer (the other tab was opened). */
    void pause();

    /** FL's tempo, or 0 when the host hasn't said. */
    double hostBpm() const { return hostBpm_.load(); }

    static bool wanted(const juce::File& f);

private:
    void set(Stage s, juce::String title = {}, juce::String text = {}, float progress = -1.0f);
    void packed(PhonePackage p, juce::String error, int generation);
    void ensureLink();
    juce::File workDir() const;

    std::atomic<double>& hostBpm_;
    Stage stage_ = Stage::Picking;
    juce::String link_, title_, text_, trouble_, skipped_;
    float progress_ = -1.0f;
    juce::File flp_;
    juce::Array<juce::File> files_;
    PhonePackage package_;
    int generation_ = 0;
    std::unique_ptr<mdl::QrReceiver> peer_;

    JUCE_DECLARE_WEAK_REFERENCEABLE(SendSession)
};
