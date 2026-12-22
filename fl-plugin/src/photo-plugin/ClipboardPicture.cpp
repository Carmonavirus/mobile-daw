#include "ClipboardPicture.h"

#if JUCE_WINDOWS
 #define WIN32_LEAN_AND_MEAN
 #define NOMINMAX
 #include <windows.h>
 #include <shellapi.h>

namespace {
juce::Image fromBitmap(HBITMAP bitmap) {
    BITMAP info{};
    if (GetObjectW(bitmap, sizeof(info), &info) == 0 || info.bmWidth <= 0 || info.bmHeight <= 0) return {};
    const int w = info.bmWidth, h = info.bmHeight;
    if (static_cast<juce::int64>(w) * h > 100'000'000) return {};
    BITMAPINFO want{};
    want.bmiHeader.biSize = sizeof(BITMAPINFOHEADER);
    want.bmiHeader.biWidth = w;
    want.bmiHeader.biHeight = -h; // top row first
    want.bmiHeader.biPlanes = 1;
    want.bmiHeader.biBitCount = 32;
    want.bmiHeader.biCompression = BI_RGB;
    std::vector<juce::uint32> px(static_cast<size_t>(w) * static_cast<size_t>(h));
    HDC dc = GetDC(nullptr);
    const int rows = GetDIBits(dc, bitmap, 0, static_cast<UINT>(h), px.data(), &want, DIB_RGB_COLORS);
    ReleaseDC(nullptr, dc);
    if (rows != h) return {};
    juce::Image image(juce::Image::RGB, w, h, false, juce::SoftwareImageType());
    juce::Image::BitmapData data(image, juce::Image::BitmapData::writeOnly);
    for (int y = 0; y < h; ++y)
        for (int x = 0; x < w; ++x) data.setPixelColour(x, y, juce::Colour(px[static_cast<size_t>(y) * static_cast<size_t>(w) + static_cast<size_t>(x)] | 0xff000000u));
    return image;
}
} // namespace

juce::Image pictureFromClipboard() {
    // Another program may hold it for a moment.
    bool open = false;
    for (int i = 0; i < 10 && !open; ++i) {
        open = OpenClipboard(nullptr) != 0;
        if (!open) Sleep(20);
    }
    if (!open) return {};
    juce::Image image;
    // Windows makes a CF_BITMAP out of whatever kind of bitmap was copied.
    if (auto bitmap = static_cast<HBITMAP>(GetClipboardData(CF_BITMAP))) image = fromBitmap(bitmap);
    if (!image.isValid()) {
        if (auto drop = static_cast<HDROP>(GetClipboardData(CF_HDROP))) {
            std::vector<wchar_t> path(static_cast<size_t>(DragQueryFileW(drop, 0, nullptr, 0)) + 1);
            if (DragQueryFileW(drop, 0, path.data(), static_cast<UINT>(path.size())) > 0) image = juce::ImageFileFormat::loadFrom(juce::File(juce::String(path.data())));
        }
    }
    CloseClipboard();
    return image;
}

#elif !JUCE_MAC // the Mac one is in ClipboardPicture.mm
juce::Image pictureFromClipboard() { return {}; }
#endif
