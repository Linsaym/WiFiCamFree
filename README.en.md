# WiFiCam Free

<img src="docs/WiFiCam-logo.png" width="120" alt="WiFiCam Free logo">

WiFiCam Free turns an Android phone into a free wireless webcam for a Windows PC. Preview the camera over your local network or use it in OBS Studio for streaming and video calls. The app interface is in Russian.

[Инструкция на русском](README.md) · [Latest release](https://github.com/Linsaym/WiFiCamFree/releases/latest)

| Device | Download | Requirements |
| --- | --- | --- |
| Phone | [Android APK](https://github.com/Linsaym/WiFiCamFree/releases/latest/download/WiFiCam-android.apk) | Android 8.0 or later |
| PC | [Windows x64 installer](https://github.com/Linsaym/WiFiCamFree/releases/latest/download/WiFiCam-windows-x64-setup.exe) · [Portable ZIP](https://github.com/Linsaym/WiFiCamFree/releases/latest/download/WiFiCam-windows-x64.zip) | Windows x64, tested on Windows 11. The .NET runtime is bundled |

> [!IMPORTANT]
> After installing and opening WiFiCam for the first time, **restart both your Android phone and your Windows PC**. Open WiFiCam again on both devices after the restart.

## Get the camera feed on Windows

1. Install the APK and open WiFiCam on the phone. If Android prompts you to allow installation from the app that opened the APK, grant that permission.
2. Run the installer and open **WiFiCam Free** from the Start menu. If you downloaded the ZIP, extract it and run `WiFiCam.exe`.
3. Restart both devices, then open WiFiCam on each. Connect them to the same trusted local network. The PC can use Ethernet.
4. On the phone, tap **Начать трансляцию** (Start streaming) and grant camera access when prompted. If the PC cannot find the phone automatically, enter the IPv4 address shown on the phone and click **Подключиться по IP** (Connect by IP).

You can select the front or rear camera, resolution, frame rate and JPEG quality. Once the stream is running, you can lock the phone's screen. WiFiCam on Windows tries to reconnect automatically if the connection drops. The video uses HTTP without encryption or authentication, so stream on a trusted network.

## Use it in OBS Studio or a call

1. Once the video is visible on the PC, click **Скопировать URL для OBS** (Copy OBS URL) in WiFiCam.
2. Add a **Browser** source in OBS Studio, paste `http://127.0.0.1:47473/`, and enter your canvas dimensions, such as 1920 × 1080.
3. For calls, click **Start Virtual Camera** in OBS, then select **OBS Virtual Camera** and your microphone in the calling app. Keep WiFiCam and OBS open.

[OBS Browser Source](https://obsproject.com/kb/browser-source) · [OBS Virtual Camera](https://obsproject.com/kb/virtual-camera-guide)

If discovery fails, make sure both devices are on the same subnet and try connecting by IP. Guest Wi-Fi may block communication between devices. If Android rejects an update over a previous debug APK, uninstall the debug build and install the release APK. This clears WiFiCam settings.

[Report an issue](https://github.com/Linsaym/WiFiCamFree/issues/new) · [Build instructions in Russian](README.md#сборка-из-исходников)
