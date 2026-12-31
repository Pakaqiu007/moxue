# Attribution

Offline Chinese course OCR uses Google ML Kit Text Recognition for Chinese (`com.google.mlkit:text-recognition-chinese:16.0.1`). The app bundles the Chinese recognizer alongside the existing ML Kit text and digital ink libraries.

The Rain Classroom adapter in RainClass.kt is a Kotlin port of parts of [course_helper by AneryCoft and contributors](https://github.com/AneryCoft/course_helper/tree/d9dc834962dd72fac09d2efb944bf8643bf7c84e), GPLv3. Modified 2026-12-30 for interactive login, enrolled lessons and annotated slides only. The combined distribution is provided under GPLv3 (LICENSE-course_helper-GPL-3.0.txt). Original component licenses and notices remain in effect. OkHttp and Okio by Square and contributors are Apache-2.0 licensed.

Based on [Folio by Allient and contributors](https://github.com/allient/folio/commit/2f8b7f48decb264a3e6e28bce8c913fc32a2fdb4), distributed under the Apache License, Version 2.0. See LICENSE. Original credits and references are retained in FOLIO.md. This independent Android fork is not an official Allient distribution.

Modified 2026-12-30. Changes include a separate application ID, localized onboarding, language default and display names, build configuration, editor and lasso integration, local teaching cards, chat, model clients, tests and documentation. Upstream Kotlin packages and artwork, including the original launcher icon, are retained. Source subset includes Android, shared KMP modules, desktop, link, spatial and the packaged viewer.

Classroom dependency notices for KaTeX, html2canvas, DOMPurify, marked, quickjs-emscripten and QuickJS are bundled in apps/mobile/androidApp/src/main/assets/classroom/NOTICE.txt. See also the existing emoji, font, document and viewer licenses shipped with the respective modules. The test model weights and API credentials are not included.
