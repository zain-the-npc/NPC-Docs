<br>

<div align="center">

# NPC Docs

### Scan it. Read it. Share it.

A free, offline document app for Android.<br>
Scan paper, open PDF, Word, PowerPoint and Excel files, and edit PDFs in one lightweight app.

<br>

![Version](https://img.shields.io/badge/version-2.0-000000?style=for-the-badge)
![Platform](https://img.shields.io/badge/Android-7.0%2B-000000?style=for-the-badge)
![License](https://img.shields.io/badge/license-MIT-000000?style=for-the-badge)

<br>

### [Download the APK](https://github.com/zain-the-npc/NPC-Scanner-CV-Sem-Project/releases/latest)

<br>

</div>

<table align="center">
  <tr>
    <td align="center"><img src="docs/screenshots/home.png" width="220" alt="Home"></td>
    <td align="center"><img src="docs/screenshots/review.png" width="220" alt="Scan review"></td>
    <td align="center"><img src="docs/screenshots/open-with.png" width="220" alt="Open with NPC Docs"></td>
    <td align="center"><img src="docs/screenshots/pdf-tools.png" width="220" alt="PDF tools"></td>
  </tr>
  <tr>
    <td align="center"><sub><b>Home</b></sub></td>
    <td align="center"><sub><b>Scan review</b></sub></td>
    <td align="center"><sub><b>Open with</b></sub></td>
    <td align="center"><sub><b>PDF tools</b></sub></td>
  </tr>
</table>

<br>

---

<br>

## Why

I needed a scanner and a document opener, and I could not find one app that did both well. Every free option was cluttered, watermarked or locked behind a plan. So I built the one I wanted: simple, fast and honest.

NPC Docs started as a scanner-only app (v1.0). Version 2.0 turns it into a complete document app.

<br>

## Features

| | |
|:--|:--|
| **Scan** | Automatic edge detection, crop, rotate, and Magic, Gray or B&W looks. Export as PDF. |
| **Read** | PDF, DOCX, PPTX, XLSX, CSV, text and images. Opens from any file manager through "Open with". |
| **Edit PDFs** | Merge, split, reorder, rotate, delete pages and compress. |
| **Design** | Monochrome interface. Light and dark mode follow your system. |
| **Free** | No subscription, no ads, no watermark. |
| **Private** | Fully offline. No account, no tracking. Files stay on your device. |

<br>

## Install

1. Download `app-release.apk` from the [latest release](https://github.com/zain-the-npc/NPC-Scanner-CV-Sem-Project/releases/latest).
2. Open it on your phone and tap **Install**. Allow "install unknown apps" if Android asks.
3. Open **NPC Docs**.

**Requirements:** Android 7.0 or newer, ARM (nearly every phone and tablet).
Exported files are saved to `Downloads/NPC Docs`.

<br>

## Build from source

```bash
git clone https://github.com/zain-the-npc/NPC-Scanner-CV-Sem-Project.git
```

1. Open the folder in Android Studio.
2. Let Gradle sync.
3. Run on a device, or use **Build > Generate Signed App Bundle / APK** for a release build.

<br>

## Tech

- Kotlin and Jetpack Compose
- OpenCV for page detection, perspective correction and image filters
- Inter typeface, bundled
- R8 shrinking for a smaller release build

<br>

## Roadmap

- In-app light / dark / system toggle
- Remember last page per document

<br>

---

<br>

<div align="center">

**zainthenpc**<br>
BS Artificial Intelligence, PAF-IAST, Haripur, Pakistan

[GitHub](https://github.com/zain-the-npc) · [zxn.npc@gmail.com](mailto:zxn.npc@gmail.com)

<br>

<sub>MIT License · © 2026 NPC Docs</sub>

</div>
