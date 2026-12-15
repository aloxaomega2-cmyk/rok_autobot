# RoK Automation (Non-Root, Android 16 / HyperOS)

Отказоустойчивое Android-приложение на Kotlin + Jetpack Compose (AMOLED) для автоматизации рутинных задач в **Rise of Kingdoms (русская локализация)** на устройствах без root-доступа (ориентировано на Redmi Note 14, 2400×1080, Android 16 / API 36).

## Возможности
- **Single-Actor State Machine + `PriorityQueue`** на базе `SystemClock.elapsedRealtime()`.
- **Режимы сессий:** Короткая (Быстрый круг) и Долгая (24/7 Фарм).
- **Мультиаккаунт:** изолированные настройки и таймеры для Аккаунта 1 и Аккаунта 2, автоматическое переключение персонажей.
- **6 игровых модулей:** Строительство, Обучение войск (с защитой от Госпиталя и ускорений), Фарм ресурсов на карте мира, Академия (Экономика / Война), Исследование тумана, Базовая помощь альянсу и сбор в городе.
- **Zero-Idle-FPS:** `MediaProjection` + `ImageReader` работают только в момент активного шага (1–2 FPS) с переключением `VirtualDisplay` на idle-поверхность `1×1` в паузах (совместимо с ограничениями Android 14–16).
- **OpenCV 4.10 + Tesseract4Android (`rus+eng`):** поиск кнопок по шаблонам и офлайн-OCR кириллицы/цифр.
- **Thermal Guard & Popup Watchdog:** автоохлаждение с AMOLED-затемнением экрана, закрытие бандлов, двойное центрирование камеры и автоперезапуск игры при вылете/сетевой ошибке/зависании >45с.

## Автоматическая сборка APK через GitHub Actions
В репозитории настроен workflow [`.github/workflows/build-apk.yml`](.github/workflows/build-apk.yml):
1. Запушьте проект в свой GitHub-репозиторий (ветка `main`).
2. Откройте вкладку **Actions** → **Build Android APK**.
3. После завершения сборки скачайте артефакт **`RoK-Automation-APK`** — внутри будет готовый к установке `RoK-Automation-debug.apk` (модели `rus.traineddata` и `eng.traineddata` автоматически подгружаются при сборке).
4. При создании тега `v1.0.0` (`git tag v1.0.0 && git push origin v1.0.0`) APK автоматически прикрепится к **GitHub Releases**.

## Настройка шаблонов OpenCV
Перед боевым запуском добавьте эталонные PNG-кропы элементов интерфейса (из скриншота 2400×1080) в `app/src/main/assets/templates/` согласно списку в `app/src/main/assets/templates/README.md`.


## YOLO neural vision (Android)

The app includes an ONNX Runtime detector for the supplied **YOLO11s, 1280×1280, 11-class gem model**. Import `best.onnx` on the phone from **Нейросетевое зрение • YOLO → Загрузить ONNX**; the model is intentionally not stored in Git. The verified model contract is input `[1, 3, 1280, 1280]`, output `[1, 15, 33600]`, with class-aware NMS performed on-device. See [docs/YOLO_ANDROID.md](docs/YOLO_ANDROID.md).

This branch is currently in **gem observation mode**: it counts detected gem deposits, march states, the city button, and the gather marker; it also exposes configurable total-march and gem-march limits. It does not yet tap the map, press the gather button, dispatch marches, or swipe to scan new areas. Legacy building, troop-training, academy, fog, and generic-resource routines are not scheduled in this branch. The observed class labels have been checked by the user in screenshots at both zoom levels, including edge areas and multiple gem deposits in one frame.
