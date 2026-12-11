# AppControl Free (Android Native — Tanpa PRO, Tanpa Root, Tanpa Shizuku)

Aplikasi pengelola aplikasi Android bergaya ADB AppControl dengan seluruh fitur terbuka gratis:
- **Select Multiple (Batch Mode)** gratis tanpa batasan PRO (Batch Disable, Enable, Uninstall, Backup APK).
- **Backup APK & Split APK (`.apks`)** langsung ke `Download/AppControlBackup` (bisa jalan tanpa koneksi ADB).
- **Disable / Enable / Uninstall / Restore System App / Force Stop / Block Network** via Local ADB murni (tanpa root, tanpa Shizuku, tanpa hapus akun Device Owner).
- **Auto-detect port Wireless Debugging** via Android mDNS (`_adb-tls-connect._tcp`) + dukungan impor `adbkey` Termux atau Local TCP `5555`.

## Build APK via Termux -> GitHub Actions
1. Ekstrak `appcontrol-free-android-project.zip` ke folder repo git kamu di Termux.
2. Push ke branch `main` di GitHub.
3. Unduh hasil APK dari tab **Actions -> Build AppControl Free APK -> Artifacts**.

## Koneksi Local ADB (Pilih Salah Satu)
- **Opsi 1 (Langsung Wireless Debugging pakai key Termux — cukup impor 1x):**
  1. Jika Termux sudah pernah `adb pair`, jalankan di Termux:
     ```bash
     termux-setup-storage
     cp ~/.android/adbkey ~/storage/downloads/adbkey.pem
     ```
  2. Di aplikasi **AppControl Free**, klik **Import adbkey Termux** lalu pilih `adbkey.pem`.
  3. Nyalakan **Wireless Debugging**, port otomatis terdeteksi -> klik **Connect**.
- **Opsi 2 (Local TCP 5555):**
  1. Jalankan `adb tcpip 5555` dari Termux/PC.
  2. Pilih port `5555 (TCP)` -> klik **Connect** -> ketuk **Allow** pada popup USB Debugging di layar.
