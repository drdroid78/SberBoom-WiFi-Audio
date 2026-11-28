# RC5 — прямой многодинамиковый транспорт и проверки

Дата: 29.11.2026. Автор и владелец проекта: **DrDroid78**.

RC5 продолжает существующий Android/Kotlin-проект в ветке `android-rc4`; новый проект не создавался. Версия приложения — `1.0.1-rc5`, versionCode 5.

## Изменения

- Добавлен `SpeakerTarget` с endpoint-bound PIN token, backend JWT и certificate pin.
- `StreamEngine` поддерживает 1–8 независимых endpoint: отдельный WebSocket, StarPTP clock, UDP socket/port и session ID на каждый динамик.
- Добавлен `StarPtpPeerGroup`: один локальный UDP/4391 socket, демультиплексирование по source address, независимые sequence/clock state.
- Добавлен `UdpAudioFanout`: один общий Opus encoder/PCM source отправляет идентичные пакеты всем получателям.
- StartStreaming отправляется параллельно с общим `monoTimestampMs` и индивидуальным PTP offset; UDP не запускается без успешного ACK всех участников.
- Stop, Alive, ошибки транспорта, JWT/PTP и завершение источника действуют на общую сессию; SessionGate защищает lifecycle.
- В UI добавлен постоянный список дополнительных динамиков (host/port/speaker ID без секретов), проверка duplicates/лимита/JWT и отображение всех UDP endpoints.
- Секреты дополнительных endpoint не передаются через Intent; `StreamingService` читает их из endpoint-bound защищённых настроек.
- Строки интерфейса добавлены на русском и английском. Native multiroom-кнопка явно помечена как непроверенная.
- Исправлена production-ошибка `UdpAudioSender`: внутри `DatagramSocket.apply` имя `port` затенялось свойством сокета и `connect()` получал `-1`. Теперь используется явный `this@UdpAudioSender.port`; частично созданный socket закрывается при ошибке конфигурации, некорректный порт отклоняется до открытия.
- Исправлена гонка `StreamingService`: старый stop-waiter больше не может снять foreground/остановить принятую новую сессию. Поколение меняется только при принятом новом старте, stop выполняется через `stopSelf(lastStartId)`, а новый старт отклоняется, пока engine находится в `Connecting`/`Streaming`.

Прямой режим не является штатной облачной стереопарой Sber и не разделяет поток на L/R. Отдельные `mrSessionId` обеспечивают изоляцию прямых сессий, но native cloud-group contract не подтверждён.

## Локальные проверки

| Проверка | Результат | Граница |
|---|---|---|
| JUnitCore, все 5 test classes | **42 tests, 0 failures, 0 errors** | Чистый JVM, не Android runtime |
| ProtocolRegressionTest | **70 assertions passed** | Wire/regression, не колонка |
| MultiRoomTransportTest | **4 tests passed** | Реальные loopback UDP sockets, два независимых StarPTP peer |
| Python `test_protocol.py` | **11 tests, OK** | Протокольные векторы/loopback |
| Kotlin main/test compilation | Successful | Windows local build |
| Android lint | **0 errors, 53 warnings** | Не аппаратная проверка |
| Android assembleDebug | **Successful in 1m 25s** | Debug APK |
| APK signature | `Verifies`; v1=false, v2=true | Debug key, не release key владельца |

Локальный Gradle Test Executor на Windows не смог загрузить `GradleWorkerMain`; поэтому тесты запущены напрямую через `JUnitCore` с экспортированным `debugUnitTestRuntimeClasspath` и свежескомпилированными class directories. Это отдельный локальный обход проблемы worker, а не стандартный Android/Gradle test report. GitHub Actions проверяет обычный путь `:app:testDebugUnitTest`.

Локальный APK:

- файл: `artifacts/local-rc5/SberBoom-WiFi-Audio-rc5-debug.apk`;
- размер: `13 909 606` байт;
- SHA-256: `160d4b6cdc7b28c0693fc2ce3140097ca5241575a5312e652e3ab7cdd12a7d1e`;
- package: `ru.drdroid78.sberboom.debug`;
- versionCode/versionName: `5` / `1.0.1-rc5`;
- minSdk/targetSdk/compileSdk: `29` / `34` / `34`;
- launcher: `ru.drdroid78.sberboom.ui.MainActivity`.

Это локальная Windows-сборка после исправления UDP sender, не финальный артефакт GitHub Actions.

Логи локальных проверок: `artifacts/verification/rc5/` в рабочей папке передачи. `MultiRoomTransportTest` дополнительно запускался 10 раз подряд: **10/10 успешных запусков, 0 failures**.

## GitHub Actions RC5

После коммита и push workflow `.github/workflows/android.yml` выполняет:

```bash
python3 -m unittest discover -s testclient -p test_protocol.py -v
./gradlew --no-daemon :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
apksigner verify --verbose dist/SberBoom-WiFi-Audio-rc5-debug.apk
aapt2 dump badging dist/SberBoom-WiFi-Audio-rc5-debug.apk
sha256sum *.apk > SHA256SUMS.txt
```

Фактический результат: GitHub Actions [run 46201969331](https://github.com/drdroid78/SberBoom-WiFi-Audio/actions/runs/46201969331), attempt 1, событие `push`, ветка `android-rc4`, code commit `192fc89ad6cc6d4f3b1d0362dc8a5a3292679305`, conclusion `success`.

| Проверка в чистом Linux CI | Фактический результат |
|---|---|
| Python `test_protocol.py` | **11 tests, OK** |
| `:app:testDebugUnitTest` | **42 tests, 0 failures, 0 errors, 0 skipped** |
| `:app:lintDebug` | **0 errors, 54 warnings** |
| `:app:assembleDebug` | **BUILD SUCCESSFUL in 2m 22s** |
| APK signature | `Verifies`; v1=false, v2=true |
| APK SHA-256 | `42a5d0327ce9568b4e56b38b5fdc3f13a3359952965d8b2e4e98d592b66afecf` |

CI APK:

- файл: `SberBoom-WiFi-Audio-rc5-debug.apk`;
- размер: `13 778 650` байт;
- package: `ru.drdroid78.sberboom.debug`;
- versionCode/versionName: `5` / `1.0.1-rc5`;
- minSdk/targetSdk/compileSdk: `29` / `34` / `34`;
- launcher: `ru.drdroid78.sberboom.ui.MainActivity`;
- debug signing certificate SHA-256: `c2cdd96787f21b7e6e0c8174343bebf1632591c761978bb45b608c851ef75f4e`.

Скачанные артефакты `SberBoom-WiFi-Audio-rc5-debug` и `android-test-and-lint-reports`, run/job JSON и текстовые логи сохранены в `artifacts/handoff-rc5/ci/rc5/run-46201969331/`. SHA-256 APK повторно вычислен локально и совпал с CI `SHA256SUMS.txt`; JDK 17 `apksigner` подтвердил подпись, строки `aapt2 dump badging` совпали с CI. Это подтверждает стандартную CI-сборку, но не аппаратное воспроизведение звука.

## Аппаратная приёмка

Не выполнена: в текущей среде нет физической большой SberBoom SBDV-00090, второго принятого устройства и ADB peer-устройства. Не подтверждены:

- реальный backend JWT с правами на аудиосессию;
- PIN/TLS/metadata/volume на SberBoom;
- StarPTP estimate и StartStreaming ACK от колонки;
- UDP-приём и слышимый Opus-звук;
- stop/pause/resume, 30 минут, screen-off, Wi-Fi loss/recovery;
- прямой поток на два физических динамика;
- штатная облачная стереопара и мультирум.

Чек-лист: `docs/INSTALL-AND-CONNECT.md`. Общая матрица: `docs/PROJECT-STATUS-2026-11-29.md`. Прямой режим: `docs/DIRECT-MULTI-SPEAKER-RC5.md`.
