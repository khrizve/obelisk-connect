#ifndef AppVersion
  #define AppVersion "0.1.0"
#endif
#ifndef StageDir
  #define StageDir "..\..\..\dist\obelisk-0.1.0-windows-x64"
#endif
#ifndef OutputDir
  #define OutputDir "..\..\..\dist"
#endif

[Setup]
AppId={{8E9B7D4C-41F2-4D5A-9C3B-8F1A2B3C4D5E}
AppName=Obelisk
AppVersion={#AppVersion}
AppPublisher=Obelisk
DefaultDirName={autopf}\Obelisk
DefaultGroupName=Obelisk
AllowNoIcons=yes
LicenseFile=..\..\..\LICENSE
OutputDir={#OutputDir}
OutputBaseFilename=obelisk-{#AppVersion}-windows-x64-setup
Compression=lzma2/max
SolidCompression=yes
WizardStyle=modern
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
UninstallDisplayIcon={app}\obelisk.exe

[Languages]
Name: "english"; MessagesFile: "compiler:Default.isl"

[Tasks]
Name: "desktopicon"; Description: "{cm:CreateDesktopIcon}"; GroupDescription: "{cm:AdditionalIcons}"; Flags: unchecked

[Files]
Source: "{#StageDir}\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs createallsubdirs

[Icons]
Name: "{group}\Obelisk"; Filename: "{app}\obelisk.exe"
Name: "{group}\{cm:UninstallProgram,Obelisk}"; Filename: "{uninstallexe}"
Name: "{autodesktop}\Obelisk"; Filename: "{app}\obelisk.exe"; Tasks: desktopicon

[Run]
Filename: "{app}\obelisk.exe"; Description: "{cm:LaunchProgram,Obelisk}"; Flags: nowait postinstall skipifsilent
