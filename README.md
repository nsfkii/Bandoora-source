<div align="center">
  <img src="app/src/main/res/drawable-xxxhdpi/ic_bandoora_logo.png" alt="Logo Bandoora: penanda lokasi di antara pegunungan" width="148" />
  <h1>Bandoora</h1>
  <p><strong>Panduan Eksplorasi Wisata Bandung Raya</strong></p>
  <p>Temukan tempat wisata favoritmu di Bandoora.</p>
  <p>
    <img alt="Android API 33 atau lebih baru" src="https://img.shields.io/badge/Android-API%2033%2B-3DDC84?logo=android&logoColor=white" />
    <img alt="Kotlin Android" src="https://img.shields.io/badge/Kotlin-Android-7F52FF?logo=kotlin&logoColor=white" />
    <img alt="XML Views dan Material Components" src="https://img.shields.io/badge/UI-XML%20%2B%20Material-6B5148" />
    <img alt="Rilis Bandoora 1.0" src="https://img.shields.io/badge/Release-v1.0-6B5148" />
  </p>
</div>

> **Snapshot source akademik dan portofolio publik.** Master pengembangan tetap berada di [nsfkii/Bandoora](https://github.com/nsfkii/Bandoora) (privat); materi distribusi pengguna berada terpisah di [nsfkii/Bandoora-release](https://github.com/nsfkii/Bandoora-release) (publik). Snapshot ini memakai riwayat Git baru dan tidak membawa riwayat master privat.

## Daftar isi

- [Tentang proyek](#tentang-proyek)
- [Latar belakang, tujuan, dan pengguna](#latar-belakang-tujuan-dan-pengguna)
- [Cakupan aplikasi](#cakupan-aplikasi)
- [Fitur menurut peran](#fitur-menurut-peran)
- [Galeri aplikasi](#galeri-aplikasi)
- [Arsitektur sistem](#arsitektur-sistem)
- [Teknologi](#teknologi)
- [Struktur repository](#struktur-repository)
- [Persyaratan pengembangan](#persyaratan-pengembangan)
- [Menyiapkan proyek lokal](#menyiapkan-proyek-lokal)
- [Build dan pengujian](#build-dan-pengujian)
- [Backend dan layanan eksternal](#backend-dan-layanan-eksternal)
- [Keamanan dan privasi](#keamanan-dan-privasi)
- [Rilis dan distribusi](#rilis-dan-distribusi)
- [Keterbatasan dan status verifikasi](#keterbatasan-dan-status-verifikasi)
- [Tim dan konteks akademik](#tim-dan-konteks-akademik)
- [Dokumentasi dan kontak](#dokumentasi-dan-kontak)
- [Repository proyek](#repository-proyek)

## Tentang proyek

Bandoora adalah aplikasi panduan wisata Android untuk membantu pengguna menemukan dan menjelajahi destinasi di Bandung Raya. Pengguna dapat menelusuri informasi destinasi, mencari dan menyaring katalog, melihat peta, menyimpan favorit, serta menerima informasi destinasi terbaru.

Bandoora bukan aplikasi pemesanan tiket, pembayaran, checkout, atau marketplace. Informasi tiket dan operasional yang ditampilkan berasal dari konten destinasi yang dikelola Admin dan dapat berubah.

## Latar belakang, tujuan, dan pengguna

Bandung Raya mencakup beragam destinasi pada empat wilayah utama: Kota Bandung, Kabupaten Bandung, Kabupaten Bandung Barat, dan Kota Cimahi. Bandoora menggabungkan katalog, penemuan berbasis pencarian dan filter, peta, serta favorit dalam satu aplikasi Android.

Tujuan aplikasi:

1. Memudahkan penemuan destinasi wisata Bandung Raya.
2. Menyajikan informasi praktis sebelum pengguna berkunjung.
3. Membantu pengguna menyimpan destinasi untuk dilihat kembali.
4. Menyediakan alat bagi Admin berwenang untuk memelihara informasi destinasi dan media.

Pengguna yang dituju adalah pengunjung yang menjelajahi destinasi, pengguna terdaftar yang ingin menyinkronkan favorit, serta Admin yang mengelola konten. Katalog dan fitur publik dapat dijelajahi sebagai Guest tanpa membuat akun. Kelengkapan konten bukan prasyarat untuk menghentikan pengembangan pascarilis; Admin dapat memperkaya katalog melalui alur yang tersedia setelah rilis.

## Cakupan aplikasi

- Katalog destinasi untuk empat wilayah Bandung Raya dan enam kategori: **Alam, Keluarga, Edukasi, Sejarah, Rekreasi,** dan **Kuliner**.
- Pencarian, filter wilayah/kategori/harga, pengurutan, dan detail destinasi.
- Favorit Guest lokal dan favorit USER dengan penyimpanan lokal serta sinkronisasi akun.
- Peta publik MapLibre, rekomendasi terdekat, dan petunjuk arah melalui aplikasi peta eksternal.
- Informasi, bantuan, kebijakan privasi, notifikasi, dan preferensi push.
- Panel Admin dengan pratinjau publik, manajemen destinasi, unggulan, dan media.

Visibilitas publik mengikuti status publikasi `PUBLISHED`. Destinasi `DRAFT`, `HIDDEN`, dan `ARCHIVED` bukan bagian dari katalog publik. Status operasional terpisah dari status publikasi.

## Fitur menurut peran

### Guest

- Membuka katalog destinasi `PUBLISHED`, pencarian, filter wilayah/kategori/harga, dan pengurutan.
- Membaca detail serta foto destinasi, membuka peta MapLibre, dan melanjutkan petunjuk arah ke aplikasi peta eksternal.
- Memakai lokasi foreground satu kali setelah tindakan pengguna untuk fitur sekitar/urut terdekat; aplikasi tidak melakukan pelacakan background kontinu.
- Menyimpan favorit lokal pada ruang Guest yang terpisah dari akun USER; membuka Lainnya, bantuan, informasi, kebijakan privasi, dan preferensi push.

### USER

- Mengakses fitur publik setelah mendaftar/masuk melalui Supabase Auth; alur mencakup verifikasi email, pemulihan kata sandi, pemulihan sesi, dan halaman akun.
- Menyimpan favorit pada ruang milik akun serta menyinkronkan perubahan dengan backend; feed notifikasi terikat pada akun.
- Data Guest tidak otomatis digabung ke akun. Perilaku saat Auth masih tidak pasti dilindungi oleh policy deterministik, sedangkan pengujian runtime Xiaomi untuk skenario transient Auth tertentu masih tercatat sebagai belum terverifikasi.

### ADMIN

- Mengakses Dashboard, pratinjau publik, serta alur create/edit/archive/delete destinasi dan pengelolaan media.
- Mengelola maksimal lima destinasi unggulan dengan urutan rapat. Operasi Admin istimewa diverifikasi server; status/role lokal bukan sumber otorisasi.
- Tidak memakai namespace favorit Guest/USER dan tidak termasuk penerima notifikasi pengguna biasa.

Ringkasan ini menjelaskan kapabilitas yang ada pada source dan penerapan backend. Bukti runtime yang tersedia dan keterbatasannya dirangkum di [status verifikasi](#keterbatasan-dan-status-verifikasi); keberadaan fitur di source sendiri bukan bukti bahwa setiap alur telah diuji pada perangkat.

## Galeri aplikasi

Logo pada header adalah aset aplikasi yang ada di `app/src/main/res/drawable-xxxhdpi/ic_bandoora_logo.png`.

### Guest dan katalog publik

Empat tangkapan PNG berikut berasal dari signed R1 pada Xiaomi. Masing-masing memperlihatkan UI dan placeholder aplikasi; tidak ada foto destinasi dalam bingkai tangkapan ini.

<table>
  <tr>
    <td align="center"><img src="docs/assets/screenshots/bandoora-guest-catalog.png" alt="Katalog destinasi publik Bandoora dengan placeholder foto" width="220" /><br /><em>Halaman Destinasi</em></td>
    <td align="center"><img src="docs/assets/screenshots/bandoora-guest-search.png" alt="Pencarian destinasi publik Bandoora dengan keyboard tampil" width="220" /><br /><em>Pencarian</em></td>
  </tr>
  <tr>
    <td align="center"><img src="docs/assets/screenshots/bandoora-guest-detail.png" alt="Detail destinasi dengan placeholder foto" width="220" /><br /><em>Detail destinasi</em></td>
    <td align="center"><img src="docs/assets/screenshots/bandoora-guest-more.png" alt="Menu Lainnya Guest dengan tautan informasi dan bantuan" width="220" /><br /><em>Lainnya</em></td>
  </tr>
</table>

### Peta wisata (sesi USER)

Screenshot peta tidak disertakan sementara karena memuat tile basemap pihak ketiga. Hak penggunaan ulang tile dalam screenshot belum ditetapkan untuk snapshot publik.

### Admin: pengelolaan wisata dan unggulan

Screenshot Kelola Wisata dan Kelola Unggulan tidak disertakan karena menampilkan foto destinasi yang sumber dan hak publikasinya belum dikonfirmasi.

## Arsitektur sistem

Diagram ini merangkum alur yang terlihat di source: aplikasi Android menggunakan repository/policy, Supabase untuk Auth dan data, Firebase Cloud Messaging untuk push, serta layanan peta eksternal. Otorisasi Admin dan akses data ditegakkan di backend; nilai role yang tersimpan lokal bukan sumber otorisasi.

```mermaid
flowchart LR
    subgraph Android["Aplikasi Android Bandoora"]
        UI["XML Views dan Activities"] --> Domain["Policy dan repository"]
        Domain --> Local["Penyimpanan lokal dan cache"]
        Domain --> AuthClient["Supabase Auth client"]
        Domain --> DataClient["Supabase data dan Storage client"]
        Domain --> FcmClient["Firebase Messaging client"]
        UI --> MapSdk["MapLibre Native"]
        UI --> Location["Android foreground location"]
    end

    AuthClient --> Auth["Supabase Auth"]
    DataClient --> Api["Supabase PostgREST dan Storage"]
    Api --> Database["Postgres, RLS, grants, dan RPC"]
    FcmClient --> FCM["Firebase Cloud Messaging"]
    Server["Supabase Edge Functions"] --> FCM
    Server --> Database
    MapSdk --> Tiles["OpenFreeMap style dan tiles"]
    UI --> ExternalMaps["Aplikasi peta eksternal untuk arah"]
```

Kotlin source saat ini diletakkan langsung di package `com.example.bandoora`; tidak ada direktori on-disk terpisah bernama `activities`, `repositories`, atau `models`.

## Teknologi

| Area | Konfigurasi proyek |
| --- | --- |
| Platform | Native Android, Kotlin, XML Views, AppCompatActivity, Material Components |
| Application ID | `com.example.bandoora` |
| Android | minSdk 33; compileSdk dan targetSdk 37 |
| Android Gradle Plugin | 9.5.3 |
| Gradle Wrapper | 9.6.0 |
| Java compile compatibility | Java 11 source/target |
| Kotlin | Kotlin source digunakan. Versi compiler/plugin Kotlin standalone belum dinyatakan sebagai versi compiler proyek; katalog mencatat plugin serialization 2.4.21. |
| Backend | Supabase Kotlin SDK 3.9.0: Auth, PostgREST, dan Storage |
| HTTP | Ktor 3.6.0 dengan OkHttp engine; verifikasi TLS standar aktif |
| Push | Firebase Messaging melalui Firebase BoM 35.3.0 |
| Peta | MapLibre Android Native OpenGL 13.8.0; OpenFreeMap Liberty style |
| Uji JVM | JUnit 4.13.2 |

Versi dependency dikelola dalam `gradle/libs.versions.toml`. `sourceCompatibility` dan `targetCompatibility` adalah target kompilasi Java, bukan versi JDK yang menjalankan Gradle. File `gradle/gradle-daemon-jvm.properties` meminta JDK 25; JDK runtime aktual tetap bergantung pada lingkungan pengembang.

## Struktur repository

```text
Bandoora-source/
  app/
    build.gradle.kts
    src/main/                         Source Kotlin, manifest, XML, dan resource non-raster
    src/test/                         Uji unit JVM
    src/androidTest/                  Sumber uji Android
  gradle/                             Version catalog dan Gradle Wrapper
  supabase/
    migrations/                       14 migration SQL beserta batas keamanan
    functions/                        Implementasi Edge Function yang disanitasi
    README.md                         Batas source backend publik dan tooling yang dikecualikan
  docs/
    assets/screenshots/               Empat tangkapan UI tanpa foto destinasi
    PUBLIC_SOURCE_SCOPE.md            Cakupan snapshot, pengecualian, dan status lisensi
  local.properties.example            Contoh konfigurasi kosong
  README.md                           Dokumentasi proyek
```

## Persyaratan pengembangan

- Clone repository snapshot publik `nsfkii/Bandoora-source`; master pengembangan tetap privat.
- Android Studio yang kompatibel dengan AGP 9.5.3.
- Android SDK Platform 37 dan Android SDK Build Tools yang diperlukan AGP.
- JDK 25 sesuai permintaan toolchain Gradle proyek. Pastikan JDK lokal terpasang sebelum menjalankan build.
- Windows memakai `gradlew.bat`; macOS/Linux memakai `./gradlew`.
- Konfigurasi lokal Supabase dan Firebase yang disediakan melalui prosedur proyek. Jangan meminta atau menaruh nilai rahasia di chat, issue, README, atau log.

## Menyiapkan proyek lokal

Clone snapshot source publik:

```bash
git clone https://github.com/nsfkii/Bandoora-source.git
cd Bandoora
```

Buka proyek di Android Studio dan biarkan IDE mengisi `sdk.dir` pada `local.properties`. Tambahkan konfigurasi client Supabase secara lokal:

```properties
supabase.url=https://<project-ref>.supabase.co
supabase.publishableKey=sb_publishable_<publishable-key>
```

Gunakan hanya HTTPS project URL dan publishable key dari proyek Supabase yang diotorisasi. Validasi konfigurasi release menolak nilai yang tidak valid dan pola key privileged yang dikenali. Jangan gunakan Supabase secret/service-role key, database password, secret Edge Function, atau kredensial server di Android.

Untuk Firebase Messaging, letakkan file konfigurasi Android client yang sesuai di `app/google-services.json`. File ini dikecualikan dari Git. Jangan masukkan Firebase service-account credential ke aplikasi atau repository.

`local.properties.example` berisi field Supabase kosong. Pertahankan `sdk.dir` saat menambahkan konfigurasi. File lokal, konfigurasi Firebase client, APK/AAB, signing key, dan file credential harus tetap di luar Git sebagaimana diatur `.gitignore`. Periksa staged inventory dan lakukan secret scan sebelum commit.

## Build dan pengujian

Jalankan dari root proyek.

Windows PowerShell:

```powershell
.\gradlew.bat :app:testDebugUnitTest
.\gradlew.bat :app:assembleDebug
.\gradlew.bat :app:lintDebug
```

Build offline bila wrapper, plugin, SDK, dan dependency sudah tersedia dalam cache:

```powershell
.\gradlew.bat --offline :app:testDebugUnitTest
```

macOS/Linux:

```bash
./gradlew :app:testDebugUnitTest
./gradlew :app:assembleDebug
./gradlew :app:lintDebug
./gradlew --offline :app:testDebugUnitTest
```

Pemeriksaan build release:

```powershell
.\gradlew.bat :app:validateReleaseSupabaseConfiguration
.\gradlew.bat :app:assembleRelease
.\gradlew.bat :app:lintRelease
```

`assembleRelease` memvalidasi konfigurasi client, menjalankan optimisasi release, dan membuat APK unsigned. Gradle tidak menyimpan signing key atau menandatangani APK. Penandatanganan dilakukan terpisah oleh maintainer yang berwenang memakai key yang dijaga. Jangan tulis password di command line atau log. Simpan keystore dan kredensial penandatanganan di luar repository dan batasi aksesnya kepada maintainer berwenang.

Uji JVM mencakup policy dan utility yang ditentukan. Uji instrumentasi memerlukan emulator terisolasi atau perangkat uji yang disetujui. Jangan jalankan pengujian destruktif pada perangkat yang menyimpan data pengguna. Gunakan emulator atau perangkat uji khusus; untuk update pada perangkat yang harus mempertahankan data, gunakan `adb install -r` setelah verifikasi identitas paket dan tanda tangan.

**Bukti historis yang diterima, bukan pengujian baru README:** 259/259 unit test pada 42 suite; fokus 32/32 policy regression; build debug/release offline, R8 dan lint release yang diterima. Bukti tersebut tidak dijalankan ulang saat README direvisi. Uji policy deterministik tidak membuktikan setiap perilaku runtime Android/Supabase.

## Backend dan layanan eksternal

- **Supabase Auth** menangani autentikasi email, verifikasi, pemulihan akun, dan sesi. Profil/peran terverifikasi dari layanan; nilai role lokal bukan sumber otorisasi.
- **Supabase PostgREST/Postgres** menyimpan konten dan data akun. RLS, grants, dan fungsi/RPC terproteksi menjadi batas akses server.
- **Supabase Storage** menyimpan media. Alur Admin dan lifecycle media mengikuti kontrak dan kontrol backend.
- **Supabase Edge Functions** menangani pekerjaan server-side seperti dispatch notifikasi dan cleanup media. Jangan menaruh secret function pada client.
- **Firebase Cloud Messaging** menerima push untuk instalasi yang tersinkronisasi. Token dan ID instalasi tidak boleh dicatat atau dibagikan.
- **MapLibre/OpenFreeMap** menyediakan rendering peta. Permintaan tiles menghubungi layanan eksternal dan dapat mengungkap area tile yang dilihat.
- **Aplikasi peta eksternal** digunakan untuk petunjuk arah. Bandoora tidak menyediakan routing internal atau menjamin jarak/waktu perjalanan.
- **Android Location** hanya diminta untuk fitur foreground yang dipilih pengguna. Bandoora tidak menjalankan pelacakan lokasi background secara kontinu.

Direktori `supabase/` berisi migrations, verifiers, synthetic tests, scripts, dan dokumentasi. Sebagian migration pernah diterapkan manual melalui SQL Editor; ledger CLI dan kesetaraan lengkap schema/definition/ACL belum direkonsiliasi. Jangan menjalankan `supabase db push`, migration repair, reapplication, atau SQL produksi secara membabi buta. Seed dan test SQL bukan instruksi deploy produksi.

## Keamanan dan privasi

- Aplikasi Android menggunakan konfigurasi client Supabase publishable. Keamanan tidak berasal dari menyembunyikan publishable key; RLS dan otorisasi server harus tetap membatasi data.
- Android session disimpan memakai mekanisme session manager terenkripsi yang terintegrasi Android Keystore. Otorisasi Admin tetap divalidasi server.
- Favorit Guest terpisah dari favorit USER. Data USER dapat disinkronkan setelah sesi terverifikasi. Search history dan status baca notifikasi lokal mengikuti kepemilikan yang diterapkan aplikasi.
- Lokasi bersifat sementara untuk fitur foreground dan tidak digunakan untuk tracking background kontinu.
- Android backup dan transfer rules mengecualikan data privat aplikasi melalui manifest dan aturan XML. Perilaku OEM atau mekanisme backup istimewa tidak dapat dijamin universal. Instal ulang atau pindah perangkat bisa menghilangkan data lokal Guest dan perubahan yang belum tersinkron; favorit USER yang berhasil tersinkron dapat dipulihkan setelah login.
- `.gitignore` mengecualikan `local.properties`, `app/google-services.json`, file environment/credential, signing key/properties, APK, dan AAB. Ignore tidak menghapus sesuatu yang sebelumnya sudah masuk Git; audit staged content dan riwayat tetap diperlukan.
- Jangan log token, password, authorization header, koordinat pengguna, response body sensitif, atau nilai konfigurasi privat.

## Rilis dan distribusi

### Kandidat distribusi R1 yang diterima

| Properti | Nilai terverifikasi |
| --- | --- |
| Nama artefak | `bandoora-1.0-release-r1.apk` |
| Application ID | `com.example.bandoora` |
| Versi | `1.0` (`versionCode` 1) |
| Android SDK | minSdk 33; targetSdk 37 |
| Ukuran | 62,790,995 byte |
| Alignment | `zipalign -c 4` lulus |
| Signature | APK Signature Scheme v3 terverifikasi |
| Certificate SHA-256 | `E8:B3:3F:F8:CB:10:D1:49:ED:6D:59:6B:5C:FA:CF:B0:6A:7F:51:FA:65:D2:A9:27:80:4B:CB:AA:EC:47:E9:3E` |
| APK SHA-256 | `2F1233666A62CA265712EC66F1CF25B8378E5753E2714BD87604EDA9C19E883B` |
| Download | [Unduh R1 dari GitHub Release](https://github.com/nsfkii/Bandoora-release/releases/download/v1.0/bandoora-1.0-release-r1.apk) |

R1 adalah artefak historis yang diterima dan dihosting. Pemeriksaan distribusi memverifikasi hash/ukuran unduhan, signature, identitas paket, dan prompt update pada Xiaomi. Update tidak diselesaikan karena prompt dibatalkan untuk melindungi instalasi dan data yang ada.

Perubahan source terbaru pada `FavoriteCloudSyncPolicy` memiliki hasil policy regression deterministik dan offline debug build yang diterima, tetapi APK source terbaru tersebut belum diinstal atau diuji runtime pada Xiaomi. R1 tidak boleh dianggap memuat perubahan source setelah build-nya. Sertakan source terbaru tersebut dalam APK signed berikutnya dan lakukan smoke testing yang disetujui sebelum mengganti kandidat distribusi.

### Kanal distribusi

- [Landing page resmi](https://nsfkii.github.io/Bandoora-release/)
- [Panduan instalasi](https://nsfkii.github.io/Bandoora-release/install.html)
- [GitHub Release v1.0](https://github.com/nsfkii/Bandoora-release/releases/tag/v1.0)
- [Unduh APK R1 langsung](https://github.com/nsfkii/Bandoora-release/releases/download/v1.0/bandoora-1.0-release-r1.apk)
- [QR menuju landing page](https://nsfkii.github.io/Bandoora-release/assets/bandoora-landing-qr.svg)

Biaya distribusi Phase 5.4 yang diterima adalah **Rp0**. Ketersediaan file unduhan tidak menjamin Android mengizinkan instalasi di setiap perangkat. Kelayakan package/developer dan kompatibilitas luas belum diverifikasi. Ikuti dialog verifikasi Android; jangan menonaktifkan Play Protect atau melewati mekanisme keamanan perangkat. Master pengembangan tetap privat; snapshot akademik dan repository distribusi dipisahkan dari master.

## Keterbatasan dan status verifikasi

### Perilaku yang memiliki bukti diterima

- Source, arsitektur, integrasi, dan konfigurasi di README diperiksa pada repository lokal saat revisi.
- Bukti historis menerima 259/259 unit test pada 42 suite dan 32/32 focused favorite-owner policy regression. Hasil ini tidak diulang untuk README.
- R1 telah melewati static identity, alignment, signature, checksum, dan ukuran checks; unduhan publik independen dicocokkan dengan rekaman artefak.
- Signed R1 memiliki bukti Guest dan sebagian USER runtime. Bukti operator untuk halaman publik, QR scan, dan download dicatat terpisah dari pemeriksaan statis.
- Signed R1 runtime juga mencakup Admin Dashboard, Kelola Wisata, Kelola Unggulan, Admin identity, dan Admin Public Preview. Tidak ada screenshot Admin yang disertakan dalam snapshot ini karena hak publikasi media belum diverifikasi. Bukti runtime dan verifikasi hosted yang diterima untuk R1 berbeda dari perubahan source sesudah build tersebut.

### Belum diverifikasi atau ditunda

- Instalasi update APK sampai selesai serta persistensi data setelah update; instalasi baru di perangkat Android lain; dan eligibility developer/package Android secara luas.
- Bukti signed R1 untuk browsing, Admin, featured, dan pratinjau mendahului refactor `FavoriteCloudSyncPolicy` terbaru. Refactor source tersebut lulus policy regression deterministik dan offline debug build, tetapi belum di-install atau diuji runtime pada Xiaomi; hasil deterministik bukan bukti runtime saat SDK Auth berada pada kondisi transient uncertainty.
- Penerimaan FCM langsung pada R1 tetap ditunda/unverified. Izin notifikasi fresh-install: grant pernah diamati; denial/dismissal belum diverifikasi.
- Reproduksi persis crash pembatalan request HTTPS/TLS aktif dan pembuktian eliminasi menyeluruh belum ada. Risiko upstream KTOR-10126 tetap dicatat sebagai residual, bukan defect Bandoora terkonfirmasi.
- Perilaku backup/transfer lintas OEM atau mekanisme istimewa tidak diuji.
- Rekonsiliasi Supabase migration ledger dan kesetaraan penuh schema, function definitions, serta ACL belum selesai.
- Sejumlah field konten destinasi masih belum lengkap; kelengkapan penuh katalog adalah pekerjaan pengayaan Admin pascarilis, bukan klaim konten lengkap.

## Tim dan konteks akademik

Bandoora dikembangkan dalam konteks akademik **STMIK BANDUNG**, Program Studi **Sistem Informasi**, pada mata kuliah **Pemrograman Mobile** dengan dosen **Tantra S.Kom**. Kelompok proyek: **Kelompok 1 - Wisata - Bandoora**.

| Nama |
| --- |
| Nurul Hidayah |
| Tia Anggraeni |
| Difki Junaedi |

Seluruh anggota berbagi kontribusi pada pengembangan proyek dan aplikasi Bandoora, pengumpulan informasi, media destinasi wisata, dan penyusunan Manual Book. Tidak ada pembagian tanggung jawab individual atau jabatan kepemimpinan yang dinyatakan.

## Dokumentasi dan kontak

- [Cakupan snapshot source publik dan pengecualian](docs/PUBLIC_SOURCE_SCOPE.md)
- [Ringkasan arsitektur backend Supabase](supabase/README.md)
- **Manual Book:** [Buku Petunjuk Penggunaan Bandoora (PDF)](docs/Kelompok 1 - Manual Book Wisata Bandoora.pdf)
- **Email resmi Bandoora**: [bandoora0101@gmail.com](mailto:bandoora0101@gmail.com)
- **Kontak Tim Bandoora**: [difkijunaedi31@gmail.com](mailto:difkijunaedi31@gmail.com), [nurulhidayah071205@gmail.com](mailto:nurulhidayah071205@gmail.com), [anggraenitiaa3@gmail.com](mailto:anggraenitiaa3@gmail.com)

Alamat email tim ditampilkan sesuai persetujuan operator. Jangan lampirkan informasi akun, lokasi, log, atau diagnostik secara otomatis ketika menghubungi alamat tersebut.

## Repository proyek

| Repository | Tujuan dan visibilitas | Akses |
| --- | --- | --- |
| [nsfkii/Bandoora](https://github.com/nsfkii/Bandoora) | Master pengembangan privat dan riwayat kerja lengkap. | Pemilik dan collaborator yang secara eksplisit diotorisasi. |
| [nsfkii/Bandoora-source](https://github.com/nsfkii/Bandoora-source) | Snapshot akademik/portofolio dengan riwayat baru; **publik**. Tidak membawa riwayat private master. | Dapat dilihat publik. |
| [nsfkii/Bandoora-release](https://github.com/nsfkii/Bandoora-release) | Landing page, instalasi, QR, dan artefak rilis yang disetujui; **publik**. Tidak berisi source privat atau signing material. | Dapat dilihat publik. |
