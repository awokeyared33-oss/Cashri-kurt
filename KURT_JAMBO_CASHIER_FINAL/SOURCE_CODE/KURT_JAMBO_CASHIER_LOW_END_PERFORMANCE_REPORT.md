# Kurt & Jambo Cashier — Step 3 Low-End (~2 GB RAM) Performance Report

**Date:** 2026-12-20  
**Stage:** Step 3 — Physical Android Device Qualification  
**Hardware Performance Verdict:** **BLOCKED (`KJ-VIS-001`) — No ~2 GB RAM Android Hardware Available**

---

## 1. Runtime Metrics Requiring Physical Hardware (Unmeasured — Not Invented)

| Metric | Target Device | Measured Value | Status |
| --- | --- | --- | --- |
| Cold startup time (ms) | ~2 GB RAM, Android 7.0+ | *Unmeasured* | **BLOCKED (`KJ-VIS-001`)** |
| Warm startup time (ms) | ~2 GB RAM, Android 7.0+ | *Unmeasured* | **BLOCKED (`KJ-VIS-001`)** |
| Peak / steady-state PSS RAM (MB) | ~2 GB RAM, Android 7.0+ | *Unmeasured* | **BLOCKED (`KJ-VIS-001`)** |
| CPU usage during catalog/reports/export | ~2 GB RAM, Android 7.0+ | *Unmeasured* | **BLOCKED (`KJ-VIS-001`)** |
| Frame pacing / scrolling smoothness (jank %) | ~2 GB RAM, Android 7.0+ | *Unmeasured* | **BLOCKED (`KJ-VIS-001`)** |
| Search, cart, checkout & DB query latency (ms) | ~2 GB RAM, Android 7.0+ | *Unmeasured* | **BLOCKED (`KJ-VIS-001`)** |
| Memory pressure / background kill & battery | ~2 GB RAM, Android 7.0+ | *Unmeasured* | **BLOCKED (`KJ-VIS-001`)** |

*Zero synthetic benchmarks or estimated timings have been fabricated.*

---

## 2. Measured Build-Time Lightweight Footprint (Container Verified)

| Footprint Indicator | Measured Value | Assessment |
| --- | ---: | --- |
| Clean Debug APK (`app-debug.apk`) | **21,028,915 B** (~20.05 MB) | **-22.9%** vs 27,277,938 B pre-Step 2A baseline |
| Release R8 `classes.dex` (uncompressed) | **3,042,096 B** (~2.90 MB) | Single DEX file (zero multidex overhead on API 24+!) |
| Release R8 `classes.dex` (zlib-6 compressed) | **1,534,155 B** (~1.46 MB) | **-93.8%** vs 24,650,545 B baseline compressed DEX |
| Release shrunk resources (proto format) | **678,628 B** (~663 KB) | Zero `res/raw/*` video/audio assets remaining |
| Bundled fonts (`inter.ttf` / `manrope.ttf`) | **66,592 B** / **36,440 B** | Lightweight (103,032 B combined) |
| Launcher foreground JPEG (`kj_launcher_icon_1797758161546.jpg`) | **374,570 B** (~366 KB) | **Optimization note (`KJ-REL-001`):** convert to compressed WebP |
| `FirebaseInitProvider` cold-start overhead | **Removed (Step 2A)** | Eliminates unnecessary launch initialization |

## 3. Source-Level Lightweight Architecture Audit (Verified)

- **`Dispatchers.IO` off-main-thread I/O:** **10** usages across repositories/storage.
- **`LazyColumn` / `LazyVerticalGrid`:** **8** lazy list/grid surfaces for bounded memory rendering.
- **Main-thread DB queries (`allowMainThreadQueries`):** **0** occurrences.
- **Background services / polling (`WorkManager`, `Service(`, `Timer(`, `while (true)`, `Thread.sleep`):** **0** occurrences.
- **Heavy animation / video / image libraries:** **0** (`Coil`, `CameraX`, `Firebase AI`, `recaptcha`, `videoplayback.mp4`, `hello.wav` absent).
- **Minimum SDK:** `minSdk = 24` (Android 7.0+) preserved.
