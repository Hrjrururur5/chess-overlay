# ChessVision Stockfish Overlay (Android / Kotlin)

Floating-overlay Android app that requests **Display over other apps** (`SYSTEM_ALERT_WINDOW`) and **Screen Capture** (`MediaProjection`), calibrates to any chessboard theme in 1 tap, detects settled moves automatically, runs **Stockfish (UCI)** locally, and draws the best-move guide arrow directly over the board.

> **Fair-Play Note:** Intended strictly for offline play, study, and bot-vs-engine matches (e.g., Maximum AI vs. Stockfish).

## Before Building the APK
1. Download the official **Stockfish Android ARM64** binary (`stockfish-android-armv8`) from https://stockfishchess.org/download/.
2. Rename it to `libstockfish.so`.
3. Put it in `app/src/main/jniLibs/arm64-v8a/libstockfish.so`.

## Build Options
- **Android Studio / AndroidIDE:** Open the `ChessVisionStockfishOverlay` folder and run **Build APK**.
- **GitHub Actions (No PC):** Push this folder (with `libstockfish.so`) to a GitHub repo and download the compiled debug APK from the **Actions** tab.
