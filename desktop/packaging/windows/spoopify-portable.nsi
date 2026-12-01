Unicode True
!include "FileFunc.nsh"

!ifndef APP_NAME
  !define APP_NAME "Spoopify"
!endif
!ifndef APP_VERSION
  !define APP_VERSION "1.0.0"
!endif
!ifndef BUILD_STAMP
  !define BUILD_STAMP "dev"
!endif
!ifndef STAGE_DIR
  !define STAGE_DIR "..\..\build\windows-dist\Spoopify"
!endif
!ifndef ICON_FILE
  !define ICON_FILE "..\..\src\main\resources\icon.ico"
!endif
!ifndef OUT_FILE
  !define OUT_FILE "..\..\build\windows-dist\Spoopify.exe"
!endif

Name "${APP_NAME}"
OutFile "${OUT_FILE}"
Icon "${ICON_FILE}"
SilentInstall silent
RequestExecutionLevel user
SetCompressor /SOLID lzma

VIProductVersion "1.0.0.0"
VIAddVersionKey "ProductName" "${APP_NAME} Portable"
VIAddVersionKey "CompanyName" "Spoopify"
VIAddVersionKey "FileDescription" "${APP_NAME} Portable Desktop Player"
VIAddVersionKey "FileVersion" "${APP_VERSION}.0"
VIAddVersionKey "ProductVersion" "${APP_VERSION}.0"
VIAddVersionKey "OriginalFilename" "Spoopify.exe"

Section ""
  StrCpy $0 "$LOCALAPPDATA\SpoopifyPortable\${APP_VERSION}-${BUILD_STAMP}"
  IfFileExists "$0\.spoopify_ready" launch_app extract_payload

extract_payload:
  SetOutPath "$0"
  File /r "${STAGE_DIR}/*"
  FileOpen $1 "$0\.spoopify_ready" w
  FileWrite $1 "${APP_VERSION}-${BUILD_STAMP}"
  FileClose $1

launch_app:
  ${GetParameters} $2
  Exec '"$0\Spoopify.exe" $2'
SectionEnd
