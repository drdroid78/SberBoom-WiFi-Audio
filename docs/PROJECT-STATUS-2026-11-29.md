# SberBoom Wi-Fi Audio — матрица состояния на 29.11.2026

Автор и владелец проекта: **DrDroid78**. Целевое устройство — большая SberBoom, эталон SBDV-00090. Тестовый телефон — iQOO Neo 10. В этой LIVE-проверке точка доступа Windows носила SSID `HUAWEI P30 Pro`; это не результат проверки телефона iQOO Neo 10.

Эта таблица отделяет статические протокольные свидетельства, локальные JVM/loopback-проверки, Android CI, LIVE LAN и аппаратную приёмку звука. Компиляция, WebSocket upgrade, ACK или отправленные UDP-пакеты не означают, что колонка воспроизвела звук.

| Компонент | Что реализовано / доказано | Локальная проверка | Android CI | LIVE / физическая приёмка | Текущий предел |
|---|---|---|---|---|---|
| Существующий проект | Продолжен Android/Kotlin-проект в `android-rc4`; оригиналы и Git history сохранены | Рабочее дерево проверено | RC4 и RC5 успешны | Не требуется | Не выдавать debug APK за готовый release |
| Discovery | mDNS `_staros._tcp.local.` и ручной IP | Код существует; LIVE mDNS/TXT/SRV и TCP scan выполнены с Windows | Сборка/линт | Найдены две SberBoom в LAN; Android discovery на телефоне ещё не проверен | Multicast, повторный поиск и выбор сохранённого endpoint на Android требуют ручной установки |
| TLS | Системная проверка или SHA-256 pin конкретной колонки | Оба LIVE endpoint представили self-signed TLS 1.3 X.509; fingerprint pinning в коде существует | Сборка/линт | TLS 1.3 и сертификаты прочитаны read-only; pin/доверие Android-приложения не проверены | Смена endpoint/pin требует новой проверки доверия |
| PIN handshake | Два этапа PinConnect → session ID → ConfirmPinConnect → PIN token; golden/regression tests | Входит в 42 JVM tests | RC5: 42 tests total, 0 failures | Не запускался: пользовательская PIN-сессия отсутствует | PIN token не заменяет backend JWT; без разрешения владельца pairing не выполняется |
| Cast/WebSocket | TLS TCP/20000, protobuf-wire envelopes, корреляция, metadata/volume/media | Оба LIVE endpoint дали HTTP 101 на WebSocket upgrade; Protocol/regression tests | RC4 и RC5 успешны | GetMetadata без PIN token не принят ни одним устройством | Авторизованные ответы конкретной SberBoom требуют PIN-сессии |
| Backend JWT | Проверка формата/срока; отдельный endpoint-bound JWT | Policy tests | Сборка/линт | Легальный JWT не предоставлен | Источник JWT с правом на аудиосессию для стороннего приложения не установлен; JWT не подделывается |
| Opus/UDP | 48 kHz stereo, 20 ms, LE sequence/timestamp + Opus, FEC выключен | Golden vectors, duration/wrap/short packet; loopback fan-out | RC5 успешен | Приём/декодирование колонкой и слышимый звук не проверены | Отправка не доказывает воспроизведение |
| UDP sender | Отдельный socket/port на endpoint; исправлено затенение `port` в `DatagramSocket.apply`, из-за которого `connect()` получал `-1` | Реальные два loopback receiver, идентичные пакеты и статистика | RC5 успешен | UDP-аудиосессия не запускалась | Сетевой маршрут звука на SberBoom не проверен |
| StarPTP | UDP/4391 Sync/DelayReq/DelayResp, offset/delay; одиночный peer и group peer | Clock/wire tests; реальные two-socket loopback; два независимых peer offset `+200/-200 ms` | RC5 успешен | Read-only LIVE probe: 0 ответов за 3 секунды на каждом peer | Это не доказывает отсутствие StarPTP; `System.nanoTime()` против firmware `CLOCK_MONOTONIC_RAW` требует проверки |
| StartStreaming | `settings=1`, `mono_timestamp=2`, `synced_masters=3`; master/sender = clientId; `now + 410 ms`; индивидуальный offset | Golden vectors, знак offset, единицы, повторяемое поле | RC5 успешен | Не отправлялся | Нет свежего LIVE PTP и PIN-сессии; ACK/звук не подтверждены |
| Audio lifecycle | SessionGate, отмена во время connect/start, stop после неопределённого ACK, keepalive, foreground service; поколение сервиса защищает новый старт от старого stop-waiter | Policy tests; Android service race проверен ревью и компиляцией, не instrumentation | RC5 успешен | Не проверено на колонке/Android runtime | Pause/resume/reconnect и поведение suspend требуют устройства |
| Прямой многодинамиковый режим | 1–8 endpoint, общий Opus/PCM, отдельные WebSocket/PTP/UDP/session, all-or-nothing ACK, общий Stop/Alive | 4 новых tests, включая реальный UDP fan-out и независимый PTP group | RC5 успешен | Два endpoint доступны по LAN; авторизованный fan-out не запускался | Это не штатная стереопара Sber и не L/R |
| Стереопара Sber | Статически найден штатный Salyut flow через backend virtual device/directive/GetState | Только статические свидетельства | Не применимо | Две колонки найдены, но облачная пара не создавалась | Полный авторизованный cloud contract и teardown не установлены |
| Мультирум Sber | Metadata/group fields и `MEDIA_START_MULTIROOM`; UI явно помечает команду непроверенной | Parsing/wire tests | Сборка/линт | Не проверено | Кнопка команды не создаёт облачную группу |
| APK/CI | Version code 5, `1.0.1-rc5`; workflow собирает tests/lint/APK и проверяет подпись | Локальный JUnitCore: 42 tests, 0 failures; Python: 11 tests; lint: 0 errors; APK собран | RC5 success: 42 tests, 11 Python tests, lint 0 errors/54 warnings, APK v2 | APK не установлен: ADB peer отсутствует | Установка вручную; release-подписи и аппаратной приёмки нет |
| Аппаратная приёмка | Чек-лист подготовлен в `docs/INSTALL-AND-CONNECT.md` | Read-only LAN/TLS/WebSocket/StarPTP probe | Не применимо | Колонки доступны; аудио не принималось | Нет ADB, PIN-сессии, легального JWT, StartStreaming ACK и слышимого звука |

## LIVE LAN discovery — 29.11.2026

Проверка была read-only относительно колонок: discovery, TCP connect, TLS certificate, WebSocket upgrade и короткий StarPTP probe. PIN pairing, volume/media/StarCommand, StartStreaming и UDP audio не выполнялись.

| Параметр | SberBoom | SberBoom2 |
|---|---|---|
| IPv4 | `10.113.80.248` | `10.113.80.121` |
| mDNS name | `SberBoom` | `SberBoom2` |
| device ID | `fe5b4fb938d43f15505c1647` | `a60216c12f6d1c69c61ff06e` |
| TXT | `type=sberboom`, `md=40`, `v=1.105.38` | `type=sberboom`, `md=40`, `v=1.105.38` |
| SRV | `fe5b4fb938d43f15505c1647.local:20000` | `a60216c12f6d1c69c61ff06e.local:20000` |
| TCP/20000 | открыт | открыт |
| TLS | TLS 1.3, `TLS_AES_256_GCM_SHA384`, self-signed Ed25519 | TLS 1.3, `TLS_AES_256_GCM_SHA384`, self-signed RSA-2048 |
| CN | `fe5b4fb938d43f15505c1647.cast.sberdevices.ru` | `a60216c12f6d1c69c61ff06e.cast.sberdevices.ru` |
| Certificate SHA-256 | `c38e631465b14128a46d8b08bc53080a7aba7cdbccc3134098a2dc93f62cfece` | `206183ee1eb303326f7c437888ea8d946849a96dd5b6fa2e8a97fe9f184b6dcc` |
| WebSocket `/` без токена | HTTP 101 upgrade | HTTP 101 upgrade |
| GetMetadata без PIN token | не принят | не принят |
| StarPTP UDP/4391 | 0 ответов за 3 секунды | 0 ответов за 3 секунды |

SSDP M-SEARCH не дал ответов. Scan подсети `/24` по TCP/20000 обнаружил открытые порты только у `.121` и `.248`. `adb devices` вернул пустой список. mDNS сообщает `type=sberboom` и `md=40`; точная модель SBDV-00090 этим не подтверждается.

Полный лог: `artifacts/verification/rc5/live-lan-discovery-2026-11-29.txt`; копия включена в `artifacts/handoff-rc5/verification/` и итоговый пакет. Сетевая доступность не является доказательством PIN-авторизации, backend JWT, PTP-синхронизации или воспроизведения звука.

## Подтверждённые результаты RC5 — локально и в Android CI

- Локальный `JUnitCore`: **42 tests, 0 failures, 0 errors**; внутри `ProtocolRegressionTest` выполнено 70 regression assertions.
- `MultiRoomTransportTest`: 4 tests, включая реальные loopback UDP receivers, два независимых StarPTP peer и валидацию UDP-портов; 10 последовательных запусков без failures.
- Python `test_protocol.py`: **11 tests, OK**.
- Локальные Kotlin main/test sources компилируются; lint выполнен с 0 errors, debug APK собран и подписан.
- Локальный Gradle Test Executor на Windows не запускает worker (`GradleWorkerMain`/`ClassNotFoundException`), поэтому JUnitSuite запущен напрямую через `JUnitCore` с тем же runtime classpath. Это не Android runtime и не аппаратный тест.
- GitHub Actions [run 46201969331](https://github.com/drdroid78/SberBoom-WiFi-Audio/actions/runs/46201969331) для commit `192fc89ad6cc6d4f3b1d0362dc8a5a3292679305` завершился `success`: стандартный Gradle test/lint/assemble — `BUILD SUCCESSFUL in 2m 22s`; **42 JUnit tests, 0 failures/errors**, **11 Python tests, OK**, lint **0 errors, 54 warnings**.
- CI APK: `13 778 650` байт, SHA-256 `42a5d0327ce9568b4e56b38b5fdc3f13a3359952965d8b2e4e98d592b66afecf`; package `ru.drdroid78.sberboom.debug`, version `1.0.1-rc5`; подпись v2 проверена. Это по-прежнему debug key, не release key владельца.

Локальные логи: `artifacts/verification/rc5/junit-tests.txt` и `artifacts/verification/rc5/python-tests.txt`; CI APK, JUnit XML, lint, job/run JSON и текстовые логи: `artifacts/handoff-rc5/ci/rc5/run-46201969331/` в рабочей папке передачи. Они не содержат токенов.

## Сохранённые материалы

- Проект: `drdroid78/SberBoom-WiFi-Audio`, ветки `main`, `android-rc4`, `diagnostics/runner-preflight`, `ptp-peer-prototype`.
- Предыдущий подтверждённый debug APK RC4: `artifacts/ci/run-46146223565/SberBoom-WiFi-Audio-rc4-debug/SberBoom-WiFi-Audio-rc4-debug.apk`, SHA-256 `9525e1b15f0b192178a6d06a863997581671013941b72a9bd11158672add6894`.
- RC4 CI: 38 tests, 0 failures; lint 0 errors; APK подписан debug key, v2=true; `BUILD SUCCESSFUL in 2m 46s`.
- Ghidra reports, Salute TV `libstardroid.so`, embedded descriptors, существующие APK/DEX и `base.zip` сохранены без повторной загрузки и без изменения Ghidra 12.2/cache.
- Закрытые/удалённые GitHub-объекты не проверялись.

## Не найдено / недоступно

- `SberBoom_CHECKPOINT_2026-11-28.zip` и SberBoom-specific `CHECKPOINT.md`.
- Подписанный release APK.
- ADB peer; точная маркировка SBDV-00090 у найденных устройств.
- Пользовательская PIN-сессия и подтверждённый легальный backend JWT для сторонней аудиосессии.
- LIVE PTP estimate, StartStreaming ACK, UDP audio receive и слышимый Opus на колонке.
- Полный cloud-контракт штатной стереопары/мультирума и подтверждённый teardown.

## Критерий завершения

Проект можно назвать завершённой Wi-Fi-аудиосборкой только после реального приёма и слышимого воспроизведения на большой SberBoom с разрешённой авторизацией, а также проверки stop/pause/resume, длительной работы, потери Wi-Fi, двух динамиков, штатной стереопары и мультирума. Наличие двух устройств в LAN этого не доказывает. До этого RC5 — проверяемая диагностическая/разработческая сборка, а не доказательство рабочего звука.
