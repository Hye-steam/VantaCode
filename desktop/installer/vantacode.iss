; VantaCode 桌面版 Windows 安装器（Inno Setup 6）
; 简体中文向导；产物：VantaCode-<版本>.exe
; 由 Gradle 任务 :desktop:packageExeZh 调用（ISCC.exe）。
; 版本号不要手改：由 /DAppVersion 从 build.gradle.kts 传入。
; 替代 Compose 的 packageExe（jpackage + WiX）：jpackage 不向 Exe 步骤传
; --resource-dir，WiX 向导语言改不成中文；Inno Setup 自带简体中文向导。
; 安装位置与原来一致：每用户安装到 %LOCALAPPDATA%\Programs\VantaCode。
; AppId 沿用 WiX 的 upgradeUuid，升级时能识别旧版。
; 注意：从 WiX 版升级上来的用户，Add/Remove Programs 里可能同时出现
; 新旧两条（WiX 与 Inno Setup 注册方式不同），卸载旧版即可，不影响使用。

#define MyAppName "VantaCode"
#define MyAppPublisher "VantaCode"

[Setup]
AppName={#MyAppName}
AppVersion={#AppVersion}
AppPublisher={#MyAppPublisher}
AppId={{3f6a1c2e-7b4d-4c2a-9a9c-9f2a3e5b6c01}
AppCopyright=GPL-3.0
AppComments=VantaCode - AI coding agent for desktop
DefaultDirName={localappdata}\Programs\VantaCode
DefaultGroupName=VantaCode
PrivilegesRequired=lowest
OutputDir=..\build\compose\binaries\main\exe
OutputBaseFilename=VantaCode-{#AppVersion}
SetupIconFile=..\..\icons\icon.ico
LicenseFile=..\..\LICENSE
WizardStyle=modern
Compression=lzma2
SolidCompression=yes
ArchitecturesAllowed=x64
ArchitecturesInstallIn64BitMode=x64
UninstallDisplayIcon={app}\VantaCode.exe
DisableProgramGroupPage=yes

[Languages]
; 中文语言文件随仓库自带（desktop/installer/languages/ChineseSimplified.isl，
; 取自 Inno Setup 官方仓库 jrsoftware/issrc），不依赖 runner 上 Inno Setup
; 安装目录里有没有这个文件（choco 装的就没有）。
Name: "chinesesimplified"; MessagesFile: "languages\ChineseSimplified.isl"

[Tasks]
Name: "desktopicon"; Description: "{cm:CreateDesktopIcon}"; GroupDescription: "{cm:AdditionalIcons}"

[Files]
Source: "..\build\compose\binaries\main\app\VantaCode\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs createallsubdirs

[Icons]
Name: "{autoprograms}\{#MyAppName}"; Filename: "{app}\VantaCode.exe"
Name: "{autodesktop}\{#MyAppName}"; Filename: "{app}\VantaCode.exe"; Tasks: desktopicon

[Run]
Filename: "{app}\VantaCode.exe"; Description: "{cm:LaunchProgram,{#MyAppName}}"; Flags: nowait postinstall skipifsilent
