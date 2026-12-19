# SoundFi

A OnePlus router fetches a small live website or runs a web search after hearing a request over its microphone. It sends the result back as audible tones. The Android APK can also act as a client. The Windows client uses the laptop's speaker and microphone and renders the result inside its own window.

Enter a public HTTP or HTTPS address and select **Open page**. SoundFi uses the same reader for public HTML and plain text pages. The default address is `https://phone.imnowhereinthe.space/`. Try `https://httpbingo.org/uuid` to see a fresh server request ID and HTTP Date header with each live fetch.

Type words or paste a browser search link into the field and select **Search web**. The router queries Bing's RSS search feed and returns up to two result titles and source domains. Pressing Enter opens a web address or searches for words in the same field. The client renders results locally.

The router fetches the page body on the standard HTTP or HTTPS port and checks that each redirect leads to a public address. It reads up to 128 KiB from a page, then sends up to 4 KiB of readable text in at most eight audio packets. A shortened page is marked in the reader. Images, scripts, styles, and sign-in flows are outside the reader. Long addresses and queries are split across audio packets.

## Install and run

To install the same APK on an Android phone with USB debugging authorized:

```powershell
adb install -r -g .\app\build\outputs\apk\debug\app-debug.apk
```

Open SoundFi on the internet-connected phone, choose **Router**, and tap **Start Router**. Keep SoundFi visible. For a laptop demo, put the phone and laptop around 15–30 cm apart, use built-in speakers and microphones, and start the laptop client from this folder:

```powershell
.\windows\run-client.ps1
```

Try **Test Hello World** first. Then select **Open page** to open the prefilled PhoneCel page or replace the URL with search terms and select **Search web**. For a fresh request ID, enter `https://httpbingo.org/uuid` and select **Open page** twice. Keep the environment quiet and use audible media volume on both devices. If the connection cuts out, enable **Slower audio mode** on the client. If Windows selects a different recording device, list devices with `python -m sounddevice` after installing the requirements, then run the client with `--input <id> --output <id>`.

For the two-phone demo, choose **Client** on the second phone. Repeat the Hello World and website tests. Then unplug the client, enable airplane mode, leave Wi-Fi and Bluetooth off, and fetch again. For an offline laptop demo, switch off its Wi-Fi and Bluetooth and disconnect Ethernet before starting a fetch. Leave internet access enabled on the router.

Throughput is the number of reply payload bytes received divided by elapsed time from ggwave's first detected reply marker to the final decoded packet. It includes gaps between reply packets. The packet count is shown separately.

See [the measured test results](TEST-RESULTS.md) for the OnePlus and Windows run.

## Build

Use JDK 17 and the Android SDK with platform 36, NDK 27.1.12297006, and CMake 3.22.1. Set `JAVA_HOME` and `ANDROID_HOME` as needed, then run:

```powershell
.\gradlew.bat :app:assembleDebug
```

The Windows client needs 64-bit Python with Tk and the sounddevice package. To rebuild its modem DLL, use a 64-bit MinGW-w64 GCC on the PATH.

```powershell
.\windows\build.ps1
python -m pip install --target .\windows\build\python -r .\windows\requirements.txt
.\windows\run-client.ps1 --self-test
```

The native code uses [ggwave](https://github.com/ggerganov/ggwave) at commit `060aec73dd7123ccac200442f75bdc7369795ffe`. Both apps use 48 kHz mono PCM and ggwave's Audible Fastest or Audible Fast protocol. The router answers at the speed used by the client. SoundFi adds a request ID, packet numbering, and CRC-32. Responses use gzip when it saves bytes.
