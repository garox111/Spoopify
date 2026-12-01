Unicode True
!include "MUI2.nsh"

!ifndef APP_NAME
  !define APP_NAME "Spoopify"
!endif
!ifndef APP_VERSION
  !define APP_VERSION "1.0.0"
!endif
!ifndef STAGE_DIR
  !define STAGE_DIR "..\..\build\windows-dist\Spoopify"
!endif
!ifndef ICON_FILE
  !define ICON_FILE "..\..\src\main\resources\icon.ico"
!endif
!ifndef OUT_FILE
  !define OUT_FILE "..\..\build\windows-dist\Spoopify-Setup.exe"
!endif

!define UNINST_KEY "Software\Microsoft\Windows\CurrentVersion\Uninstall\Spoopify"

Name "${APP_NAME} ${APP_VERSION}"
OutFile "${OUT_FILE}"
InstallDir "$LOCALAPPDATA\Programs\${APP_NAME}"
InstallDirRegKey HKCU "Software\${APP_NAME}" "InstallDir"
RequestExecutionLevel user
SetCompressor /SOLID lzma

VIProductVersion "1.0.0.0"
VIAddVersionKey "ProductName" "${APP_NAME}"
VIAddVersionKey "CompanyName" "Spoopify"
VIAddVersionKey "FileDescription" "${APP_NAME} Windows Installer"
VIAddVersionKey "FileVersion" "${APP_VERSION}.0"
VIAddVersionKey "ProductVersion" "${APP_VERSION}.0"
VIAddVersionKey "OriginalFilename" "Spoopify-Setup.exe"

!define MUI_ICON "${ICON_FILE}"
!define MUI_UNICON "${ICON_FILE}"
!define MUI_ABORTWARNING

!insertmacro MUI_PAGE_WELCOME
!insertmacro MUI_PAGE_DIRECTORY
!insertmacro MUI_PAGE_COMPONENTS
!insertmacro MUI_PAGE_INSTFILES

!define MUI_FINISHPAGE_RUN "$INSTDIR\Spoopify.exe"
!define MUI_FINISHPAGE_RUN_TEXT "Launch Spoopify Desktop"
!insertmacro MUI_PAGE_FINISH

!insertmacro MUI_UNPAGE_CONFIRM
!insertmacro MUI_UNPAGE_INSTFILES

!insertmacro MUI_LANGUAGE "English"

Section "Spoopify Desktop (Required)" SecCore
  SectionIn RO
  SetOutPath "$INSTDIR"
  File /r "${STAGE_DIR}/*"

  WriteRegStr HKCU "Software\${APP_NAME}" "InstallDir" "$INSTDIR"
  WriteUninstaller "$INSTDIR\Uninstall.exe"

  ; Start Menu shortcuts
  CreateDirectory "$SMPROGRAMS\${APP_NAME}"
  CreateShortcut "$SMPROGRAMS\${APP_NAME}\Spoopify.lnk" "$INSTDIR\Spoopify.exe" "" "$INSTDIR\Spoopify.exe" 0
  CreateShortcut "$SMPROGRAMS\${APP_NAME}\Uninstall Spoopify.lnk" "$INSTDIR\Uninstall.exe" "" "$INSTDIR\Uninstall.exe" 0

  ; Add/Remove Programs registration
  WriteRegStr HKCU "${UNINST_KEY}" "DisplayName" "${APP_NAME}"
  WriteRegStr HKCU "${UNINST_KEY}" "DisplayVersion" "${APP_VERSION}"
  WriteRegStr HKCU "${UNINST_KEY}" "Publisher" "Spoopify"
  WriteRegStr HKCU "${UNINST_KEY}" "DisplayIcon" "$INSTDIR\Spoopify.exe,0"
  WriteRegStr HKCU "${UNINST_KEY}" "InstallLocation" "$INSTDIR"
  WriteRegStr HKCU "${UNINST_KEY}" "UninstallString" '"$INSTDIR\Uninstall.exe"'
  WriteRegDWORD HKCU "${UNINST_KEY}" "NoModify" 1
  WriteRegDWORD HKCU "${UNINST_KEY}" "NoRepair" 1
SectionEnd

Section "Desktop Shortcut" SecDesktop
  CreateShortcut "$DESKTOP\Spoopify.lnk" "$INSTDIR\Spoopify.exe" "" "$INSTDIR\Spoopify.exe" 0
SectionEnd

Section "Register spoopify:// Deep Links" SecProtocol
  WriteRegStr HKCU "Software\Classes\spoopify" "" "URL:Spoopify Protocol"
  WriteRegStr HKCU "Software\Classes\spoopify" "URL Protocol" ""
  WriteRegStr HKCU "Software\Classes\spoopify\DefaultIcon" "" "$INSTDIR\Spoopify.exe,0"
  WriteRegStr HKCU "Software\Classes\spoopify\shell\open\command" "" '"$INSTDIR\Spoopify.exe" "%1"'
SectionEnd

LangString DESC_SecCore ${LANG_ENGLISH} "Install Spoopify Desktop application, bundled Java 17 runtime, FFmpeg, and yt-dlp."
LangString DESC_SecDesktop ${LANG_ENGLISH} "Place a Spoopify shortcut on your Desktop."
LangString DESC_SecProtocol ${LANG_ENGLISH} "Open spoopify:// invite and share links directly in Spoopify Desktop."

!insertmacro MUI_FUNCTION_DESCRIPTION_BEGIN
  !insertmacro MUI_DESCRIPTION_TEXT ${SecCore} $(DESC_SecCore)
  !insertmacro MUI_DESCRIPTION_TEXT ${SecDesktop} $(DESC_SecDesktop)
  !insertmacro MUI_DESCRIPTION_TEXT ${SecProtocol} $(DESC_SecProtocol)
!insertmacro MUI_FUNCTION_DESCRIPTION_END

Section "Uninstall"
  RMDir /r "$INSTDIR\app"
  RMDir /r "$INSTDIR\bin"
  RMDir /r "$INSTDIR\runtime"
  Delete "$INSTDIR\Spoopify.exe"
  Delete "$INSTDIR\Uninstall.exe"
  RMDir "$INSTDIR"

  Delete "$DESKTOP\Spoopify.lnk"
  RMDir /r "$SMPROGRAMS\${APP_NAME}"

  DeleteRegKey HKCU "${UNINST_KEY}"
  DeleteRegKey HKCU "Software\${APP_NAME}"
  DeleteRegKey HKCU "Software\Classes\spoopify"
SectionEnd
