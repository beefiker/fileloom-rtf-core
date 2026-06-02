# fileloom-rtf-core

Pure Kotlin/JVM Rich Text Format parser core for Fileloom.

Coordinates, once published:

```kotlin
implementation("dev.jaeyoung:fileloom-rtf-core:0.1.0-SNAPSHOT")
```

## Requirements

- JDK 17
- Gradle

Run tests:

```bash
./gradlew test
```

## Goal

Provide a small dependency-free RTF extraction layer that Fileloom can use to open `.rtf` files as readable documents without bundling Apache POI, LibreOfficeKit, FBReader, CRengine, KOReader, WebView editors, or native format engines.

## Scope

Initial support focuses on readable text and lightweight inline style metadata:

- paragraphs, line breaks, and tabs;
- escaped braces, backslashes, and hex bytes;
- Unicode `\uN` with `\ucN` fallback skipping;
- basic styles: bold, italic, underline, strikethrough;
- skipped metadata and binary destinations such as font tables, color tables, style sheets, info, pictures, objects, headers, footers, and footnotes;
- bounded output with warnings instead of UI freezes.

Out of scope:

- editing RTF;
- page-layout fidelity;
- embedded image rendering;
- Office `.doc` parsing;
- Android UI code.
