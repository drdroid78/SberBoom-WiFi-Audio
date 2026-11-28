# SberBoom Wi-Fi Audio — матрица состояния на 29.11.2026

Автор и владелец проекта: **DrDroid78**. Целевое устройство — большая SberBoom, эталон SBDV-00090. Тестовый телефон — iQOO Neo 10.

Эта таблица отделяет статические протокольные свидетельства, локальные JVM/loopback-проверки, Android CI и аппаратную приёмку. Компиляция, ACK или отправленные UDP-пакеты не означают, что колонка воспроизвела звук.

| Компонент | Что реализовано / доказано | Локальная проверка | Android CI | Физическая приёмка | Текущий предел |
|---|---|---|---|---|---|
| Существующий проект | Продолжен Android/Kotlin-проект в `android-rc4`; оригиналы и Git history сохранены | Рабочее дерево проверено | RC4 успешен; RC5 запускается после коммита | Не требуется | Не выдавать debug APK за готовый release |
| Discovery | mDNS и ручной IP | Код существует | Сборка/линт | Не проверено | Multicast, повторный поиск и выбор сохранённого endpoint требуют телефона |
| TLS | Системная проверка или SHA-256 pin конкретной колонки | Код pinning существует | Сборка/линт | Сертификат колонки не принимался | Смена endpoint/pin требует новой проверки доверия |
| PIN handshake | Два этапа PinConnect → session ID → ConfirmPinConnect → PIN token; golden/regression tests | Входит в 41 JVM tests | RC4: 9 policy tests; RC5 pending | Не проверено | PIN token не заменяет backend JWT |
| Cast/WebSocket | TLS TCP/20000, protobuf-wire envelopes, корреляция, metadata/volume/media | Protocol/regression tests | RC4 успешен | Не проверено | Ответы конкретной SberBoom требуют устройства |
| Backend JWT | Проверка формата/срока; отдельный endpoint-bound JWT | Policy tests | Сборка/линт | Нет | Легальный источник JWT с правом на аудио для стороннего приложения не установлен |
| Opus/UDP | 48 kHz stereo, 20 ms, LE sequence/timestamp + Opus, FEC выключен | Golden vectors, duration/wrap/short packet; loopback fan-out | RC5 pending | Нет | Отправка не доказывает декодирование колонкой |
| UDP sender | Отдельный socket/port на endpoint; исправлено затенение `port` в `DatagramSocket.apply`, из-за которого `connect()` получал `-1` | Реальные два loopback receiver, идентичные пакеты и статистика | RC5 pending | Нет | Сетевой маршрут и звук не проверены |
| StarPTP | UDP/4391 Sync/DelayReq/DelayResp, offset/delay; одиночный peer и group peer | Clock/wire tests; реальные two-socket loopback; два независимых peer offset `+200/-200 ms` | RC5 pending | Нет | `System.nanoTime()` против firmware `CLOCK_MONOTONIC_RAW` требует проверки |
| StartStreaming | `settings=1`, `mono_timestamp=2`, `synced_masters=3`; master/sender = clientId; `now + 410 ms`; индивидуальный offset | Golden vectors, знак offset, единицы, повторяемое поле | RC5 pending | Нет | Start не отправляется без свежего PTP; ACK/звук не подтверждены |
| Audio lifecycle | SessionGate, отмена во время connect/start, stop после неопределённого ACK, keepalive, foreground service; поколение сервиса защищает новый старт от старого stop-waiter | Policy tests; Android service race проверен ревью и компиляцией, не instrumentation | RC5 pending | Нет | Pause/resume/reconnect и поведение suspend требуют устройства |
| Прямой многодинамиковый режим | 1–8 endpoint, общий Opus/PCM, отдельные WebSocket/PTP/UDP/session, all-or-nothing ACK, общий Stop/Alive | 4 новых tests, включая реальный UDP fan-out и независимый PTP group | RC5 pending | Нет | Это не штатная стереопара Sber и не L/R |
| Стереопара Sber | Статически найден штатный Salyut flow через backend virtual device/directive/GetState | Только статические свидетельства | Не применимо | Нет двух принятых устройств | Полный авторизованный cloud contract и teardown не установлены |
| Мультирум Sber | Metadata/group fields и `MEDIA_START_MULTIROOM`; UI явно помечает команду непроверенной | Parsing/wire tests | Сборка/линт | Нет | Кнопка команды не создаёт облачную группу |
| APK/CI | Version code 5, `1.0.1-rc5`; workflow собирает tests/lint/APK и проверяет подпись | Локальный JUnitCore: 42 tests, 0 failures; Python: 11 tests; lint: 0 errors; APK собран | RC5 pending | APK не установлен | Release-подписи и аппаратной приёмки нет |
| Аппаратная приёмка | Чек-лист подготовлен в `docs/INSTALL-AND-CONNECT.md` | Не применимо | Не применимо | Не выполнена | Физическая SberBoom и ADB peer недоступны |

## Подтверждённые локальные результаты RC5 до CI

- `JUnitCore`: **42 tests, 0 failures, 0 errors**; внутри `ProtocolRegressionTest` выполнено 70 regression assertions.
- `MultiRoomTransportTest`: 4 tests, включая реальные loopback UDP receivers, два независимых StarPTP peer и валидацию UDP-портов; 10 последовательных запусков без failures.
- Python `test_protocol.py`: **11 tests, OK**.
- Локальные Kotlin main/test sources компилируются; lint/APK пересобираются после исправления UDP sender.
- Локальный Gradle Test Executor на Windows не запускает worker (`GradleWorkerMain`/`ClassNotFoundException`), поэтому JUnitSuite запущен напрямую через `JUnitCore` с тем же runtime classpath. Это не Android runtime и не аппаратный тест. GitHub Actions остаётся отдельной проверкой стандартного Gradle-тестового пути.

Локальные логи: `artifacts/verification/rc5/junit-tests.txt` и `artifacts/verification/rc5/python-tests.txt` в рабочей папке передачи; они не содержат токенов.

## Сохранённые материалы

- Проект: `drdroid78/SberBoom-WiFi-Audio`, ветки `main`, `android-rc4`, `diagnostics/runner-preflight`, `ptp-peer-prototype`.
- Предыдущий подтверждённый debug APK RC4: `artifacts/ci/run-46146223565/SberBoom-WiFi-Audio-rc4-debug/SberBoom-WiFi-Audio-rc4-debug.apk`, SHA-256 `9525e1b15f0b192178a6d06a863997581671013941b72a9bd11158672add6894`.
- RC4 CI: 38 tests, 0 failures; lint 0 errors; APK подписан debug key, v2=true; `BUILD SUCCESSFUL in 2m 46s`.
- Ghidra reports, Salute TV `libstardroid.so`, embedded descriptors, существующие APK/DEX и `base.zip` сохранены без повторной загрузки и без изменения Ghidra 12.2/cache.
- Закрытые/удалённые GitHub-объекты не проверялись.

## Не найдено / недоступно

- `SberBoom_CHECKPOINT_2026-11-28.zip` и SberBoom-specific `CHECKPOINT.md`.
- Подписанный release APK.
- Физический SberBoom SBDV-00090, второе принятое устройство и ADB peer в этой среде.
- Подтверждённый легальный backend JWT для стороннего аудиосессии.
- Полный cloud-контракт штатной стереопары/мультирума и подтверждённый teardown.

## Критерий завершения

Проект можно назвать завершённой Wi-Fi-аудиосборкой только после реального приёма и слышимого воспроизведения на большой SberBoom с разрешённой авторизацией, а также проверки stop/pause/resume, длительной работы, потери Wi-Fi, двух динамиков, штатной стереопары и мультирума. До этого RC5 — проверяемая диагностическая/разработческая сборка, а не доказательство рабочего звука.
