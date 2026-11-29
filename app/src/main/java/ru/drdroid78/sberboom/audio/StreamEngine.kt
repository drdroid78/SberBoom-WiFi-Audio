package ru.drdroid78.sberboom.audio

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicReference
import ru.drdroid78.sberboom.data.AppPrefs
import ru.drdroid78.sberboom.protocol.Protocol
import ru.drdroid78.sberboom.protocol.JwtInfo
import ru.drdroid78.sberboom.protocol.SberBoomClient
import ru.drdroid78.sberboom.protocol.StarPtpPacket
import ru.drdroid78.sberboom.protocol.StarPtpPeer
import ru.drdroid78.sberboom.util.DiagLog
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicBoolean
import ru.drdroid78.sberboom.protocol.StarPtpClock
import ru.drdroid78.sberboom.protocol.StarPtpPeerGroup

/**
 * Движок потока: SberCast StarCommand(160) StartStreaming + Opus/UDP.
 *
 * Ограничение прошивки: StarCommand принимается только с token_type=0
 * (BACKEND_JWT) и валидным JWT. PIN-токен для этого канала не подходит.
 * Без JWT или коррелированного ответа аудиопоток не отправляется.
 */
class StreamEngine(private val context: Context) {

    sealed class State {
        data object Idle : State()
        data class Connecting(val detail: String) : State()
        data class Streaming(
            val host: String,
            val udpPort: Int,
            val source: String,
            val jwtUsed: Boolean,
            val targetCount: Int = 1,
            val hosts: List<String> = listOf(host),
            val udpPorts: List<Int> = listOf(udpPort)
        ) : State()
        data class Error(val message: String) : State()
    }

    data class Stats(
        val packets: Long = 0,
        val bytes: Long = 0,
        val uptimeMs: Long = 0,
        val lastPacketAgeMs: Long = 0
    )

    data class Config(
        val host: String,
        val wsPort: Int,
        val speakerId: String,
        val pinToken: String?,
        val jwt: String?,
        val volume: Int,
        val source: PcmSource,
        val clientName: String,
        val clientId: String,
        val certificatePin: String? = null,
        val additionalTargets: List<SpeakerTarget> = emptyList(),
        val pinAudioTest: Boolean = false
    ) {
        fun resolvedTargets(): List<SpeakerTarget> = buildList {
            add(
                SpeakerTarget(
                    host = host,
                    wsPort = wsPort,
                    speakerId = speakerId,
                    pinToken = pinToken,
                    jwt = jwt,
                    certificatePin = certificatePin
                )
            )
            addAll(additionalTargets)
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()
    private val _stats = MutableStateFlow(Stats())
    val stats: StateFlow<Stats> = _stats.asStateFlow()

    private val running = AtomicBoolean(false)
    private val gate = SessionGate()
    private val lifecycle = Mutex()
    private val starting = AtomicReference<Pair<SessionGate.Ticket, Job>?>(null)
    private var runtimeTargets: List<RuntimeTarget> = emptyList()
    private var sender: UdpAudioFanout? = null
    private var encoder: OpusEncoder? = null
    @Volatile private var ptpSession: PtpSession? = null
    private var masterId: String = ""
    private var senderId: String = ""
    private var sourceThread: Thread? = null
    @Volatile private var activeSource: PcmSource? = null
    private var keepAliveJob: Job? = null
    private var monitorJob: Job? = null
    private var statsJob: Job? = null
    private var startedAt = 0L

    var lastSettingsJson: String = ""
        private set

    private data class RuntimeTarget(
        val target: SpeakerTarget,
        val client: SberBoomClient,
        val ptpAddress: InetSocketAddress,
        val sessionId: String,
        var startAttempted: Boolean = false
    )

    private interface PtpSession : java.io.Closeable {
        fun start()
        fun estimate(target: RuntimeTarget): StarPtpClock.Estimate?
    }

    private class SinglePtpSession(
        private val peer: StarPtpPeer,
        private val target: RuntimeTarget
    ) : PtpSession {
        override fun start() = peer.start()
        override fun estimate(target: RuntimeTarget): StarPtpClock.Estimate? =
            if (target === this.target) peer.estimate() else null

        override fun close() = peer.close()
    }

    private class GroupPtpSession(
        private val peer: StarPtpPeerGroup
    ) : PtpSession {
        override fun start() = peer.start()
        override fun estimate(target: RuntimeTarget): StarPtpClock.Estimate? =
            peer.estimate(target.ptpAddress)

        override fun close() = peer.close()
    }

    suspend fun start(config: Config): Result<Unit> = withContext(Dispatchers.IO) {
        lifecycle.withLock {
            val ticket = gate.begin() ?: return@withLock Result.failure(IllegalStateException("Предыдущая сессия ещё не завершена"))
            val owner = ticket to currentCoroutineContext()[Job]!!
            starting.set(owner)
            try {
                suspend fun checkStarting() {
                    currentCoroutineContext().ensureActive()
                    if (!gate.isStarting(ticket)) throw kotlinx.coroutines.CancellationException("Остановка сессии")
                }
                checkStarting()
                val targets = config.resolvedTargets()
                MultiRoomPlan.validate(targets)
                require(config.clientId.isNotBlank()) {
                    "Не задан ID устройства-источника"
                }
                targets.forEach { target ->
                    if (config.pinAudioTest) {
                        require(!target.pinToken.isNullOrBlank() && !target.certificatePin.isNullOrBlank()) {
                            "Требуется штатное сопряжение и проверенный TLS-сертификат"
                        }
                    } else {
                        JwtInfo.validationError(target.jwt)?.let { throw IllegalStateException("${target.host}: $it") }
                    }
                }
                val sourceDeviceId = config.clientId.trim()
                masterId = sourceDeviceId
                senderId = sourceDeviceId
                _state.value = State.Connecting("Подключение к ${targets.size} динамик(ам)")

                val ptpPort = if (config.pinAudioTest) 10001 else StarPtpPacket.PORT
                val runtimes = targets.map { target ->
                    RuntimeTarget(
                        target = target,
                        client = SberBoomClient(
                            target.host,
                            target.wsPort,
                            config.clientName,
                            sourceDeviceId,
                            target.certificatePin,
                            config.pinAudioTest
                        ),
                        ptpAddress = InetSocketAddress(
                            InetAddress.getByName(target.host),
                            ptpPort
                        ),
                        sessionId = Protocol.newSessionId()
                    ).also { it.client.setTokens(target.pinToken, target.jwt) }
                }
                runtimeTargets = runtimes
                coroutineScope {
                    runtimes.map { runtime -> async { runtime.client.connect().getOrThrow() } }.awaitAll()
                }
                checkStarting()

                val primary = runtimes.first()
                val primarySpeakerId = primary.target.speakerId.trim()
                if (primarySpeakerId.isBlank()) {
                    val serial = primary.client.fetchMetaData()?.serialNumber.orEmpty()
                    if (serial.isNotEmpty()) AppPrefs(context).speakerId = serial
                }
                if (config.volume in 0..100) {
                    coroutineScope {
                        runtimes.map { runtime ->
                            async { runCatching { runtime.client.setVolume(config.volume) } }
                        }.awaitAll()
                    }
                }
                checkStarting()

                val ptpSocket = DatagramSocket(null).apply {
                    reuseAddress = true
                    bind(InetSocketAddress(ptpPort))
                }
                val ptp = try {
                    if (runtimes.size == 1) {
                        val peer = StarPtpPeer(
                            ptpSocket,
                            runtimes.single().ptpAddress,
                            intervalUs = 20_000,
                            onError = { DiagLog.e("StarPTP: ${it.message}") },
                            allowAlternateSourcePort = config.pinAudioTest,
                            onDiagnostic = { if (config.pinAudioTest) DiagLog.i(it) },
                            allowRttEstimate = config.pinAudioTest
                        )
                        SinglePtpSession(peer, runtimes.single())
                    } else {
                        val peer = StarPtpPeerGroup(
                            ptpSocket,
                            runtimes.map { it.ptpAddress },
                            intervalUs = 20_000,
                            onError = { DiagLog.e("StarPTP: $it") }
                        )
                        GroupPtpSession(peer)
                    }
                } catch (t: Throwable) {
                    ptpSocket.close()
                    throw t
                }
                ptpSession = ptp
                ptp.start()
                _state.value = State.Connecting("StarPTP UDP/$ptpPort: синхронизация")
                val ptpWait = if (config.pinAudioTest) 12_000L else 2_500L
                withTimeoutOrNull(ptpWait) {
                    while (runtimes.any { ptp.estimate(it) == null }) delay(25)
                }
                checkStarting()
                require(runtimes.all { ptp.estimate(it) != null }) {
                    "StarPTP UDP/$ptpPort: нет полной оценки часов за ${ptpWait / 1000.0} с; StartStreaming не отправлен"
                }

                // Prepare local resources before requesting remote state. A failed encoder/file must not start any speaker.
                val ports = MultiRoomPlan.allocatePorts(runtimes.size)
                val senders = ArrayList<UdpAudioSender>(runtimes.size)
                try {
                    runtimes.forEachIndexed { index, runtime ->
                        senders += UdpAudioSender(runtime.target.host, ports[index]) { err ->
                            DiagLog.e("${runtime.target.host}: $err")
                            if (gate.isActive(ticket)) requestStop(ticket, "${runtime.target.host}: $err")
                        }
                    }
                } catch (t: Throwable) {
                    senders.forEach { runCatching { it.close() } }
                    throw t
                }
                val out = UdpAudioFanout(senders)
                sender = out
                val settings = runtimes.mapIndexed { index, runtime ->
                    Protocol.audioSettingsJson(
                        senders[index].localAddress(),
                        senders[index].destinationPort,
                        runtime.sessionId
                    )
                }
                lastSettingsJson = settings.first()
                val enc = OpusEncoder()
                encoder = enc
                enc.start { opus -> if (running.get() && gate.isActive(ticket)) out.sendOpus(opus) }
                activeSource = config.source
                config.source.open()
                checkStarting()

                val fresh = runtimes.map { runtime ->
                    ptp.estimate(runtime)
                        ?: error("StarPTP estimate истёк для ${runtime.target.host}; StartStreaming не отправлен")
                }
                val monoTimestampMs = Protocol.StartStreamingTiming.monoTimestampMs(
                    System.nanoTime() / 1_000_000L
                )
                val commands = runtimes.mapIndexed { index, runtime ->
                    val estimate = fresh[index]
                    val offsetMs = Protocol.StartStreamingTiming.offsetMs(estimate.localMinusRemoteUs)
                    DiagLog.i(
                        "StarPTP ${runtime.target.host}: offset=$offsetMs ms, " +
                            "path=${estimate.pathDelayUs / 1_000L} ms, samples=${estimate.samples}, mode=${if (estimate.approximate) "RTT (приблизительно)" else "Sync"}; звук не подтверждён"
                    )
                    Protocol.starCommandAudioStart(
                        masterId,
                        runtime.sessionId,
                        senderId,
                        settings[index],
                        monoTimestampMs,
                        listOf(Protocol.syncedMaster(masterId, offsetMs))
                    )
                }
                if (!gate.markStartSent(ticket)) throw kotlinx.coroutines.CancellationException("Остановка перед StartStreaming")
                runtimes.forEach { it.startAttempted = true }
                _state.value = State.Connecting("StartStreaming: ожидается ответ колонки")
                val replies = coroutineScope {
                    runtimes.mapIndexed { index, runtime ->
                        async { runtime.client.sendStarCommand(commands[index], 4_000) }
                    }.awaitAll()
                }
                checkStarting()
                replies.forEachIndexed { index, reply ->
                    require(reply?.accepted == true) {
                        "StartStreaming ${runtimes[index].target.host}: " +
                            (if (reply == null) "нет корректного ACK" else "отказ, код ${reply.code}") +
                            "; UDP не запущен"
                    }
                }
                if (!gate.activate(ticket)) throw kotlinx.coroutines.CancellationException("Сессия отменена")
                running.set(true)
                startedAt = android.os.SystemClock.elapsedRealtime()
                _state.value = State.Streaming(
                    config.host,
                    out.destinationPort,
                    config.source.description,
                    !config.pinAudioTest,
                    runtimes.size,
                    runtimes.map { it.target.host },
                    ports
                )
                DiagLog.i("Получены транспортные ACK всех динамиков; звук и синхронизация не подтверждены")
                sourceThread = Thread({ sourceLoop(config.source, ticket, enc) }, "sberboom-audio-source").apply { start() }
                keepAliveJob = scope.launch {
                    val missed = MutableList(runtimes.size) { 0 }
                    while (isActive && gate.isActive(ticket)) {
                        delay(5_000)
                        if (!gate.isActive(ticket)) break
                        val repliesAlive = coroutineScope {
                            runtimes.map { runtime ->
                                async {
                                    try {
                                        runtime.client.sendStarCommand(
                                            Protocol.starCommandAudioAlive(masterId, runtime.sessionId, senderId),
                                            1_500
                                        )
                                    } catch (e: kotlinx.coroutines.CancellationException) {
                                        throw e
                                    } catch (_: Exception) {
                                        null
                                    }
                                }
                            }.awaitAll()
                        }
                        repliesAlive.forEachIndexed { index, reply ->
                            missed[index] = if (reply?.accepted == true) 0 else missed[index] + 1
                            if (missed[index] >= 3) {
                                requestStop(ticket, "Нет подтверждения Alive: ${runtimes[index].target.host}")
                                return@launch
                            }
                        }
                    }
                }
                monitorJob = scope.launch {
                    var missedPtp = 0
                    while (isActive && gate.isActive(ticket)) {
                        delay(1_000)
                        if (!gate.isActive(ticket)) break
                        val disconnected = runtimes.firstOrNull {
                            !it.client.isConnected || (!config.pinAudioTest && JwtInfo.validationError(it.target.jwt) != null)
                        }
                        if (disconnected != null) {
                            requestStop(ticket, "Соединение потеряно или JWT истёк: ${disconnected.target.host}")
                            break
                        }
                        missedPtp = if (runtimes.all { ptp.estimate(it) != null }) 0 else missedPtp + 1
                        if (missedPtp >= 3) {
                            requestStop(ticket, "StarPTP не синхронизирован на всех динамиках")
                            break
                        }
                    }
                }
                statsJob = scope.launch {
                    while (isActive && gate.isActive(ticket)) {
                        delay(500)
                        _stats.value = Stats(
                            out.totalPacketsSent(),
                            out.totalBytesSent(),
                            android.os.SystemClock.elapsedRealtime() - startedAt,
                            out.lastPacketAgeMs()
                        )
                    }
                }
                Result.success(Unit)
            } catch (e: kotlinx.coroutines.CancellationException) {
                withContext(NonCancellable) { terminate(ticket, null) }
                throw e
            } catch (e: Exception) {
                DiagLog.e("Ошибка аудиосессии: ${e.message}")
                withContext(NonCancellable) { terminate(ticket, e.message ?: "Ошибка аудиосессии") }
                Result.failure(e)
            } finally {
                starting.compareAndSet(owner, null)
            }
        }
    }

    private fun sourceLoop(source: PcmSource, ticket: SessionGate.Ticket, enc: OpusEncoder) {
        val chunk = ByteArray(Protocol.OPUS_FRAME_SAMPLES * 4)
        DiagLog.i("Источник открыт: ${source.description}")
        val startedAtMs = android.os.SystemClock.elapsedRealtime()
        var frames = 0L
        try {
            while (running.get() && gate.isActive(ticket)) {
                val n = source.read(chunk)
                if (n <= 0) {
                    DiagLog.i("Источник завершён")
                    break
                }
                enc.encode(chunk, n)
                frames += n / 4
                // Держим реальное время: файл/тон декодируются быстрее, чем звучат.
                val expectedMs = frames * 1000L / 48_000L
                val actualMs = android.os.SystemClock.elapsedRealtime() - startedAtMs
                val sleepMs = expectedMs - actualMs
                if (sleepMs > 0) {
                    try {
                        Thread.sleep(sleepMs.coerceAtMost(50))
                    } catch (_: InterruptedException) {
                        break
                    }
                }
            }
        } catch (t: Throwable) {
            if (gate.isActive(ticket)) requestStop(ticket, "Ошибка источника: ${t.message}")
        } finally {
            // Энкодером владеет этот поток: terminate() больше не освобождает его параллельно.
            runCatching { enc.stop() }
            if (gate.isActive(ticket)) requestStop(ticket, null)
        }
    }

    fun stop() {
        val ticket = gate.requestStop() ?: return
        requestStop(ticket, null)
    }

    private fun requestStop(ticket: SessionGate.Ticket, error: String?) {
        if (!gate.requestStop(ticket)) return
        running.set(false)
        starting.get()?.takeIf { it.first == ticket }?.second?.cancel()
        scope.launch { lifecycle.withLock { terminate(ticket, error) } }
    }

    /** Called only while lifecycle is locked, including cancellation/partial startup. */
    private suspend fun terminate(ticket: SessionGate.Ticket, error: String?) {
        if (!gate.isCurrent(ticket)) return
        running.set(false)
        gate.requestStop(ticket)
        keepAliveJob?.cancel(); monitorJob?.cancel(); statsJob?.cancel()
        keepAliveJob = null; monitorJob = null; statsJob = null
        // Stop network output before closing the remote sessions.
        runCatching { sender?.close() }
        runCatching { ptpSession?.close() }
        ptpSession = null
        val thread = sourceThread
        thread?.interrupt()
        runCatching { activeSource?.close() }
        activeSource = null
        if (thread != null) {
            runCatching { thread.join(3_000) }
            if (thread.isAlive) DiagLog.w("Поток источника не завершился за 3 с; энкодер освободит сам поток")
        } else {
            // До запуска sourceThread энкодером владеет startup-путь.
            runCatching { encoder?.stop() }
        }
        sourceThread = null
        encoder = null; sender = null
        val targetsToStop = runtimeTargets.filter { it.startAttempted }
        if (gate.shouldSendStop(ticket) && masterId.isNotEmpty()) {
            val acks = withTimeoutOrNull(1_500) {
                coroutineScope {
                    targetsToStop.map { runtime ->
                        async {
                            try {
                                runtime.client.sendStarCommand(
                                    Protocol.starCommandAudioStop(
                                        masterId,
                                        runtime.sessionId,
                                        senderId
                                    ),
                                    1_000
                                )
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                null
                            }
                        }
                    }.awaitAll()
                }
            }
            acks?.forEachIndexed { index, ack ->
                if (ack?.accepted != true) {
                    DiagLog.w("StopStreaming не подтверждён: ${targetsToStop[index].target.host}")
                }
            }
        }
        runtimeTargets.forEach { runCatching { it.client.close() } }
        runtimeTargets = emptyList()
        masterId = ""; senderId = ""
        gate.finish(ticket)
        _stats.value = Stats()
        _state.value = if (error == null) State.Idle else State.Error(error)
    }

    fun shutdown() {
        val ticket = gate.close()
        running.set(false)
        starting.get()?.second?.cancel()
        scope.launch {
            try { lifecycle.withLock { if (ticket != null) terminate(ticket, null) } }
            finally { scope.cancel() }
        }
    }
}
