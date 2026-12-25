#import <AppKit/AppKit.h>
#include "ClipboardPicture.h"

juce::Image pictureFromClipboard() {
    @autoreleasepool {
        NSPasteboard* board = [NSPasteboard generalPasteboard];
        // A picture file copied in Finder: the file itself, not its icon.
        NSArray* urls = [board readObjectsForClasses:@[ [NSURL class] ] options:@{NSPasteboardURLReadingFileURLsOnlyKey : @YES}];
        for (NSURL* url in urls) {
            auto image = juce::ImageFileFormat::loadFrom(juce::File(juce::String::fromUTF8(url.path.UTF8String)));
            if (image.isValid()) return image;
        }
        NSData* png = [board dataForType:NSPasteboardTypePNG];
        if (png == nil) {
            if (NSData* tiff = [board dataForType:NSPasteboardTypeTIFF])
                png = [[NSBitmapImageRep imageRepWithData:tiff] representationUsingType:NSBitmapImageFileTypePNG properties:@{}];
        }
        if (png == nil) return {};
        return juce::ImageFileFormat::loadFrom(png.bytes, static_cast<size_t>(png.length));
    }
}
