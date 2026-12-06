# RootAI 2.0 — Kotlin/Compose UI + Rust root-демон

  daemon/   Rust-демон (UDS + JSON-RPC, инструменты, LLM tool calling, бэкапы/откат)
  app/      Android-приложение (Kotlin + Jetpack Compose)
  docs/     PROTOCOL.md — схема JSON-RPC

Сборка (демон собирается автоматически вместе с APK, отдельных скриптов нет):
  1) Установить Rust: https://rustup.rs  (Windows: + Visual Studio Build Tools, пункт "Desktop development with C++").
  2) Android Studio: Settings > Android SDK > SDK Tools > NDK (Side by side).
  3) Открыть папку проекта в Android Studio -> Build > Build APK(s).
     Первая сборка демона занимает несколько минут, дальше — из кэша.
  Пропустить демон: gradlew assembleDebug -PskipDaemon

Новое в 2.1:
  - Провайдер Polza.ai (Base URL подставляется сам: https://api.polza.ai/api/v1, модель вводится вручную).
  - Сеть: нормализация URL, проверка ключа/модели, подробные ошибки с URL (daemon/src/llm.rs, есть тесты: cargo test).
  - «Глаза ИИ»: плавающее окно со скриншотом, голосом/текстом и подтверждением действий (Overlay.kt).
  - Вкладка «Генератор»: Magisk-модуль по описанию, просмотр кода, автоанализ, установка и экспорт .zip.
