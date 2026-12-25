# KURT & JAMBO CASHIER — HARDWARE & PRINTER READINESS

**Audit Date:** 2026-12-24
**Scope:** Thermal printers, ESC/POS, Bluetooth, USB, LAN printing, cash drawer, barcode/QR scanning, and Android hardware test readiness.

---

## 1. Hardware Capability Matrix (Current Verified State)

| Hardware Feature | Source Evidence | Manifest Permissions | Readiness Status |
|---|---|---|---|
| **ESC/POS Thermal Printer** | Only **1** comment reference (`ReceiptModels.kt:218`: *"Default honest printer stub until ESC/POS hardware model, transport, and paper width are specified."*). Zero encoder/command builder/transport code. | None | **BLOCKED (`KJ-BLK-002`) — Awaiting Printer Spec** |
| **Bluetooth Printing** | **0** Bluetooth API usages or libraries. | None (`BLUETOOTH*` absent) | **NOT IMPLEMENTED** |
| **USB OTG Printing** | **0** `UsbManager` usages or USB filters. | None | **NOT IMPLEMENTED** |
| **LAN / Network Printer** | **0** `Socket` / `ServerSocket` / HTTP printer calls. | None (`INTERNET` absent) | **NOT IMPLEMENTED** |
| **Cash Drawer Kick** | **0** pulse/ESC/POS drawer-kick implementations. | None | **NOT IMPLEMENTED** |
| **Barcode / QR Scanner (Camera)** | Only **1** comment reference (`OwnerConnectionModels.kt:147`: *"Never fabricates endpoints, QR formats, credentials, tokens, or business IDs."*). `CameraX`, `MLKit`, `ZXing` all disabled/absent. | None (`CAMERA` absent) | **NOT IMPLEMENTED** |
| **External USB/HID Barcode Wedge** | Product schema carries `barcode` column & search index, no dedicated HID keystroke interceptor tested on hardware. | None | **SCHEMA ONLY / UNTESTED** |
| **In-App Receipt Preview & Text Formatting** | `ReceiptModels.kt`, `KJReceiptPreviewDialog.kt`, `SaleSuccessScreen.kt` generate structured receipt content locally. | None | **IMPLEMENTED** *(uses implicit device timezone — `KJ-TMP-001`)* |
| **Physical Test Device Inventory** | Linux gVisor container (`Linux 4.19.0-gvisor x86_64`), `/dev/bus/usb=False`, `/dev/kvm=False`, **0 connected devices**. | N/A | **BLOCKED (`KJ-VIS-001`)** |

---

## 2. Information Required Before Implementing Printing (`KJ-BLK-002`)

Do **not** invent a printer SDK, vendor library, or paper layout. Supply:
1. Target printer manufacturer/model(s) and ESC/POS dialect compatibility.
2. Transport type(s): Bluetooth Classic (SPP), BLE, USB OTG, and/or TCP/LAN (port 9100).
3. Paper width(s): `58 mm` (typically 32 chars) vs `80 mm` (typically 48 chars).
4. Character set / Amharic or Ethiopic script support (raster bitmap vs font page).
5. Cash drawer kick requirement (pin/duration) and auto-cut behavior.
6. Official receipt layout fields: Business name, address, phone, TIN/VAT number, footer text, duplicate/reprint labeling (`"COPY"`), and timezone (`Africa/Addis_Ababa` or configurable).
7. Reconnect, retry, and paper-out error UX expectations.

---

## 3. Physical Qualification Devices Still Required (`KJ-VIS-001`)

Before commercial release, execute Step 3 QA on:
1. One low-end Android device (~2 GB RAM, constrained CPU, preferably Android 7.0–10).
2. One modern Android device (Android 12–15+) to validate `dataExtractionRules`, edge-to-edge insets, and backup/transfer exclusions.
3. One actual target thermal printer (once `KJ-BLK-002` is supplied).
