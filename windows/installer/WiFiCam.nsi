Unicode true
RequestExecutionLevel user
SetCompressor /SOLID lzma

!include "MUI2.nsh"
!include "x64.nsh"

!define PRODUCT "WiFiCam Free"
!define UNINSTALL_KEY "Software\Microsoft\Windows\CurrentVersion\Uninstall\WiFiCamFree"
!define PROJECT_URL "https://github.com/Linsaym/WiFiCamFree"

Name "${PRODUCT}"
OutFile "${OUTPUT}"
InstallDir "$LOCALAPPDATA\Programs\${PRODUCT}"

!define MUI_ICON "..\WiFiCam\WiFiCam.ico"
!define MUI_UNICON "..\WiFiCam\WiFiCam.ico"
!define MUI_FINISHPAGE_RUN "$INSTDIR\WiFiCam.exe"
!define MUI_FINISHPAGE_RUN_NOTCHECKED
!insertmacro MUI_PAGE_WELCOME
!insertmacro MUI_PAGE_INSTFILES
!insertmacro MUI_PAGE_FINISH
!insertmacro MUI_UNPAGE_CONFIRM
!insertmacro MUI_UNPAGE_INSTFILES
!insertmacro MUI_LANGUAGE "English"
!insertmacro MUI_LANGUAGE "Russian"

LangString NeedX64 ${LANG_ENGLISH} "WiFiCam Free requires 64-bit Windows."
LangString NeedX64 ${LANG_RUSSIAN} "Для WiFiCam Free нужна 64-разрядная версия Windows."
LangString CloseApp ${LANG_ENGLISH} "Close WiFiCam and try again."
LangString CloseApp ${LANG_RUSSIAN} "Закройте WiFiCam и повторите попытку."

VIProductVersion "${VERSION}"
VIAddVersionKey /LANG=0 "ProductName" "${PRODUCT}"
VIAddVersionKey /LANG=0 "FileDescription" "${PRODUCT} Setup"
VIAddVersionKey /LANG=0 "FileVersion" "${VERSION}"
VIAddVersionKey /LANG=0 "LegalCopyright" "WiFiCam Free contributors"

!macro RequireClosedApp
    FindWindow $0 "" "WiFiCam"
    ${If} $0 != 0
        MessageBox MB_OK|MB_ICONEXCLAMATION "$(CloseApp)" /SD IDOK
        SetErrorLevel 2
        Abort
    ${EndIf}
!macroend

Function .onInit
    ${IfNot} ${RunningX64}
        MessageBox MB_OK|MB_ICONSTOP "$(NeedX64)" /SD IDOK
        SetErrorLevel 2
        Abort
    ${EndIf}
    !insertmacro RequireClosedApp
FunctionEnd

Function un.onInit
    !insertmacro RequireClosedApp
FunctionEnd

Section "${PRODUCT}"
    SetOutPath "$INSTDIR"
    ClearErrors
    File /r /x "*.pdb" "${PAYLOAD}\*"
    IfErrors 0 +3
        SetErrorLevel 2
        Abort

    WriteUninstaller "$INSTDIR\Uninstall.exe"
    CreateShortCut "$SMPROGRAMS\${PRODUCT}.lnk" "$INSTDIR\WiFiCam.exe"
    WriteRegStr HKCU "${UNINSTALL_KEY}" "DisplayName" "${PRODUCT}"
    WriteRegStr HKCU "${UNINSTALL_KEY}" "DisplayVersion" "${VERSION}"
    WriteRegStr HKCU "${UNINSTALL_KEY}" "DisplayIcon" "$INSTDIR\WiFiCam.exe,0"
    WriteRegStr HKCU "${UNINSTALL_KEY}" "InstallLocation" "$INSTDIR"
    WriteRegStr HKCU "${UNINSTALL_KEY}" "UninstallString" '"$INSTDIR\Uninstall.exe"'
    WriteRegStr HKCU "${UNINSTALL_KEY}" "URLInfoAbout" "${PROJECT_URL}"
    WriteRegDWORD HKCU "${UNINSTALL_KEY}" "NoModify" 1
    WriteRegDWORD HKCU "${UNINSTALL_KEY}" "NoRepair" 1
SectionEnd

Section "Uninstall"
    !include "${UNINSTALL_LIST}"
    Delete "$SMPROGRAMS\${PRODUCT}.lnk"
    DeleteRegKey HKCU "${UNINSTALL_KEY}"
    Delete "$INSTDIR\Uninstall.exe"
    RMDir "$INSTDIR"
SectionEnd
