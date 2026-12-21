; Windows installer for Mobile DAW Link (Inno Setup 6). Built by .github/workflows/fl-plugin.yml:
;   iscc /DVersion=1.0.0 /DBuildDir=<cmake build dir> windows.iss
; Puts the VST3 where FL Studio looks (C:\Program Files\Common Files\VST3) and the Standalone app
; in Program Files.
#ifndef Version
  #define Version "1.0.0"
#endif
#ifndef BuildDir
  #define BuildDir "..\build"
#endif
#define Artefacts BuildDir + "\MobileDawLink_artefacts\Release"

[Setup]
AppId={{6B2F3C1E-8D4A-4E7B-9A51-3C0F2D7E9B14}
AppName=Mobile DAW Link
AppVersion={#Version}
AppPublisher=Mobile DAW
AppPublisherURL=https://github.com/Carmonavirus/mobile-daw
DefaultDirName={autopf}\Mobile DAW Link
DefaultGroupName=Mobile DAW Link
DisableProgramGroupPage=yes
OutputBaseFilename=Mobile-DAW-Link-Setup-Windows
OutputDir=.
Compression=lzma2
SolidCompression=yes
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
PrivilegesRequired=admin
WizardStyle=modern
UninstallDisplayName=Mobile DAW Link (FL Studio plugin)

[Files]
Source: "{#Artefacts}\VST3\Mobile DAW Link.vst3\*"; DestDir: "{commoncf64}\VST3\Mobile DAW Link.vst3"; Flags: ignoreversion recursesubdirs createallsubdirs
Source: "{#Artefacts}\Standalone\Mobile DAW Link.exe"; DestDir: "{app}"; Flags: ignoreversion

[Icons]
Name: "{group}\Mobile DAW Link (without FL Studio)"; Filename: "{app}\Mobile DAW Link.exe"

[Messages]
FinishedLabel=Mobile DAW Link is installed.%n%nIn FL Studio: Options > Manage plugins > Find installed plugins, then add Mobile DAW Link to the Channel rack and open it to see the QR code.
