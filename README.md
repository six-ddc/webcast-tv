# WebCast TV

Put your vibe-coded web pages on the TV.

![A 3D page on the TV, controlled from a phone that shows the same picture](docs/images/hero.png)

AI makes it quick to build a page: a 3D model, a dashboard, a slide deck, a small game for the kids. Showing it on the big screen is the slow part, because you usually have to deploy it, mirror your phone, and then struggle with the TV remote. WebCast TV skips all that. Send an HTML file or a URL from your phone, the TV opens it full screen, and you control it from your phone while seeing the TV picture.

- **No deployment**: send a single HTML file and open it, or cast any URL.
- **Rendered by the TV**: the page is laid out for the big screen instead of being a stretched copy of your phone.
- **Feels like touching the page**: taps, swipes, pinches and other multi-finger gestures go straight to the page.

It runs on Android TV and Android phones. Install the same APK on both and connect them to the same Wi-Fi. There is no account and no cloud service. The app follows your device's language, in English or Simplified Chinese.

## Screens

| Home | Album | TV files | History | Trackpad |
| --- | --- | --- | --- | --- |
| ![Home screen with the page now on the TV](docs/images/home.png) | ![Photo grid with one photo on the TV](docs/images/album.png) | ![Files on the TV with free space and actions](docs/images/files.png) | ![Pages and files opened before](docs/images/history.png) | ![One-finger trackpad with a scroll strip and keys](docs/images/trackpad.png) |

These are design mockups with sample content in Chinese. The app may look slightly different.

## Features

- **One APK, two modes**: it acts as the receiver on a TV and as the remote on a phone. You can also switch modes by hand.
- **Automatic discovery**: the phone finds the TV over UDP broadcast and mDNS. If that fails, enter the TV's IP address. Phones without the app can scan the QR code on the TV to open the web remote.
- **Live view control**: shows the TV picture on your phone in landscape and forwards your touches to the page. It suits 3D models, maps and other multi-touch pages.
  - The TV records its screen and streams it as H.264. Allow this once with the TV remote, and again each time the TV app restarts.
  - Choose between sharp (up to 1080p) and smooth (540p with lower latency). Zoom enlarges only the picture on your phone.
  - The TV streams only while this screen is open on the phone and the TV app is in the foreground.
- **Trackpad**: slide one finger to move the pointer, tap to click, hold and slide to drag, and use the strip on the right to scroll. The same screen has arrow keys, Space, Backspace, Esc and text input.
- **TV files**: save files on the TV, check free space, open single-file HTML pages, view images, play videos and install APKs.
  - Files are stored in the app's own folder and are removed when you uninstall the app. APKs are deleted after they install successfully.
  - The app always leaves 500 MB free on the TV. APK installs must be confirmed on the TV, and split packages (`.xapk`, `.apks`) are not supported.
  - Any device on the same network can send, list and delete files without pairing.
- **Web remote**: open `http://<TV IP>:8765` in any browser on the same network. The page adapts to phones and computers.
  - Drop files on it, or paste HTML code straight from an AI chat, and the TV opens the page. Sending a page with the same name replaces the old version.
  - Cast `localhost` addresses to show a development server on your computer. The server must accept connections from the network, for example with `vite --host`.
  - Control the TV page with your mouse and keyboard, or turn on the live view and click directly on the picture.
- **History**: search, favorite and reopen the pages and files you have shown. History stays on the phone.
- **Album**: browse the photos and videos on your phone and tap one to show it on the TV. Nothing is copied to the TV. Skip between items, turn pages automatically, and pause or seek videos. Keep the phone on Wi-Fi while casting.
- **Share menu**: share something to WebCast TV from another app, and it goes to the right place:
  - Links open on the TV.
  - Photos and videos play from the phone, like in the album.
  - A single HTML page is saved on the TV and opens right away.
  - A single APK goes straight to the TV's installer without being saved.
  - Several files at once are saved on the TV.

## Build

You need **JDK 17**, **Android SDK 35** and **Gradle 8.9**:

```bash
gradle :app:assembleRelease
```

The APK is written to `app/build/outputs/apk/release/`.

## Ports

| Port | Protocol | Purpose |
| --- | --- | --- |
| `8765` | HTTP | Web remote and file transfer |
| `8766` | WebSocket | Casting, pointer, touch and keyboard commands, and the live TV picture |
| `8767` | UDP | Device discovery on the local network |
