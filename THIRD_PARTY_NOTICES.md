<!-- SPDX-License-Identifier: AGPL-3.0-or-later -->
# Third-party notices and license scope

Copyright (C) 2026 feiudfyg.

Original source code, documentation, and measurement/preset data in this
repository are licensed under the GNU Affero General Public License, version 3
or (at your option) any later version. This includes the author-measured lab
curves and derived datasets (`docs/poly24_*.txt`, `docs/eq_*_v2.txt`,
`docs/fit_*`, `docs/cheb_*`, `android/app/src/main/assets/cheb_*.txt`). The
full license text is in `LICENSE`; individual source and documentation files
carry SPDX headers.

## Material not covered by the AGPL

- `android/app/src/main/jniLibs/arm64-v8a/libnative-peq.so` is a proprietary
  Panasonic/Airoha vendor library. It is **not** licensed under the AGPL and
  all rights remain with its owner. Redistribution or use in a combined work
  requires permission from the rights holder. Replace it with your own lawful
  copy, or implement a compatible coefficient generator, before distributing
  an AGPL-only build.
- The Panasonic CA certificate copies (`android/app/src/main/assets/sdmcacert.pem`
  and `tools/certs/sdmcacert.pem`) are third-party certificates reproduced only
  for TLS verification and are not claimed as original works.
- The Gradle wrapper files (`android/gradlew`, `android/gradlew.bat`,
  `android/gradle/wrapper/*`) are part of Gradle and remain under their own
  license (Apache-2.0; see the file headers).
- Third-party dependencies and SDKs (AndroidX, Compose, Kotlin, Gradle, Python
  packages, etc.) remain under their respective licenses.
- Vendor firmware images are not tracked or distributed by this repository.
  Downloading or using them is subject to the vendor's terms.
- Product names and trademarks (Technics, Panasonic, Airoha, OnePlus, Android,
  LHDC, etc.) belong to their respective owners. This project is independent
  and is not affiliated with or endorsed by them.

## No warranty

The software and documentation are provided "as is", without warranty of any
kind, to the extent permitted by the AGPL. Firmware flashing and device
modification can damage hardware or void warranties; use at your own risk.
