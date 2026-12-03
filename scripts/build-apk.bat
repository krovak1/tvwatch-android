@echo off
rem Sestaví ladicí APK na Windows. Vyžaduje JDK 17-21 (JAVA_HOME) a Android SDK (ANDROID_HOME nebo %LOCALAPPDATA%\Android\Sdk).
cd /d "%~dp0\.."
if "%ANDROID_HOME%"=="" set "ANDROID_HOME=%LOCALAPPDATA%\Android\Sdk"
if not exist "%ANDROID_HOME%\platforms\android-35" (
  echo CHYBA: v "%ANDROID_HOME%" chybi platforma android-35. Nainstalujte Android Studio nebo command-line tools:
  echo   sdkmanager "platforms;android-35" "build-tools;35.0.0"
  pause & exit /b 1
)
echo sdk.dir=%ANDROID_HOME:\=/%> local.properties
call gradlew.bat --no-daemon assembleDebug
if errorlevel 1 ( echo Build selhal. & pause & exit /b 1 )
if not exist dist mkdir dist
copy /y app\build\outputs\apk\debug\*.apk dist\ >nul
echo Hotovo: dist\app-debug.apk
pause
