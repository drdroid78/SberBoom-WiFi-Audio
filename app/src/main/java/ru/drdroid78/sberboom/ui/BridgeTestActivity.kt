package ru.drdroid78.sberboom.ui

import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlinx.coroutines.launch
import ru.drdroid78.sberboom.audio.StreamEngine
import ru.drdroid78.sberboom.data.AppPrefs
import ru.drdroid78.sberboom.protocol.Protocol
import ru.drdroid78.sberboom.protocol.SpeakerCertificate
import ru.drdroid78.sberboom.protocol.SberBoomClient
import ru.drdroid78.sberboom.service.StreamingService
import ru.drdroid78.sberboom.util.DiagLog

/** Deliberately small physical-device interoperability test; does not claim audible playback. */
class BridgeTestActivity : AppCompatActivity() {
    private lateinit var prefs: AppPrefs
    private lateinit var host: EditText
    private lateinit var status: TextView
    private lateinit var counts: TextView
    private lateinit var start: Button
    private lateinit var stop: Button
    private var pairing: Job? = null
    private var client: SberBoomClient? = null
    private var errorShown = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = AppPrefs(this)
        val padding = (20 * resources.displayMetrics.density).toInt()
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding, padding, padding)
        }
        fun label(s: String): TextView = TextView(this).apply { text = s; textSize = 16f; layout.addView(this) }
        label("SberBoom — тест Wi-Fi")
        label("Одна колонка · встроенная мелодия · повтор до остановки")
        host = EditText(this).apply {
            hint = "IP колонки"
            inputType = InputType.TYPE_CLASS_PHONE
            setSingleLine(true)
            setText(prefs.lastHost.orEmpty())
            layout.addView(this)
        }
        start = Button(this).apply {
            text = "Сопряжение / начать тест"
            setOnClickListener { begin() }
            layout.addView(this)
        }
        stop = Button(this).apply {
            text = "Стоп"
            setOnClickListener { halt() }
            layout.addView(this)
        }
        status = label("Готов к тесту")
        counts = label("")
        Button(this).apply {
            text = "Журнал"
            setOnClickListener { startActivity(Intent(this@BridgeTestActivity, LogActivity::class.java)) }
            layout.addView(this)
        }
        setContentView(ScrollView(this).apply { addView(layout) })
        lifecycleScope.launch {
            StreamingService.engineState.collect { st ->
                when (st) {
                    is StreamEngine.State.Connecting -> { start.isEnabled = false; status.text = st.detail }
                    is StreamEngine.State.Streaming -> {
                        start.isEnabled = false
                        status.text = "ACK получен. UDP отправляется. Проверьте, слышна ли мелодия."
                    }
                    is StreamEngine.State.Error -> {
                        errorShown = true
                        status.text = st.message
                        start.isEnabled = pairing?.isActive != true
                    }
                    StreamEngine.State.Idle -> {
                        if (pairing?.isActive != true) {
                            if (!errorShown) status.text = "Поток остановлен"
                            start.isEnabled = true
                        }
                    }
                }
            }
        }
        lifecycleScope.launch {
            StreamingService.stats.collect { counts.text = "Пакетов: ${it.packets} · байт: ${it.bytes}" }
        }
    }

    private fun begin() {
        if (pairing?.isActive == true || StreamingService.engineState.value is StreamEngine.State.Streaming ||
            StreamingService.engineState.value is StreamEngine.State.Connecting) return
        val ip = host.text.toString().trim()
        if (!ip.matches(Regex("[0-9]{1,3}(\\.[0-9]{1,3}){3}")) ||
            ip.split('.').any { it.toIntOrNull()?.let { n -> n !in 0..255 } != false }) {
            status.text = "Введите IPv4 адрес собственной колонки"
            return
        }
        start.isEnabled = false
        errorShown = false
        status.text = "Подключение TLS"
        DiagLog.i("Начат тест SberBoom")
        pairing = lifecycleScope.launch {
            var launched = false
            try {
                prefs.lastHost = ip
                prefs.lastPort = Protocol.DEFAULT_PORT
                val fingerprint = prefs.certificatePinFor(ip, Protocol.DEFAULT_PORT) ?: run {
                    status.text = "Получение сертификата колонки"
                    val observed = SpeakerCertificate.fetch(ip, Protocol.DEFAULT_PORT)
                    check(confirmCertificate(ip, observed)) { "Доверие к сертификату не подтверждено" }
                    prefs.setCertificatePin(ip, Protocol.DEFAULT_PORT, observed)
                    observed
                }
                val c = SberBoomClient(ip, Protocol.DEFAULT_PORT, prefs.clientName, prefs.clientId, fingerprint)
                client = c
                c.setToken(prefs.tokenFor(ip, Protocol.DEFAULT_PORT))
                c.connect().getOrThrow()
                var meta = if (c.pinToken != null) c.fetchMetaData() else null
                if (c.pinToken == null || meta == null) {
                    c.setToken(null)
                    status.text = "Когда колонка попросит, нажмите + на её корпусе"
                    val token = c.pairByButton { runOnUiThread { status.text = "Нажмите + на колонке" } }
                    meta = c.fetchMetaData()
                    check(meta != null || c.fetchState() != null) { "Сопряжение не подтверждено контрольным запросом" }
                    prefs.setTokenFor(ip, Protocol.DEFAULT_PORT, token)
                }
                val serial = meta?.serialNumber.orEmpty()
                prefs.speakerId = serial
                c.close()
                client = null
                status.text = "Сопряжение подтверждено. Запуск тестовой мелодии..."
                DiagLog.i("Сопряжение и контрольный запрос подтверждены")
                StreamingService.start(this@BridgeTestActivity, Intent(this@BridgeTestActivity, StreamingService::class.java).apply {
                    action = StreamingService.ACTION_START_TEST
                    putExtra(StreamingService.EXTRA_HOST, ip)
                    putExtra(StreamingService.EXTRA_PORT, Protocol.DEFAULT_PORT)
                    putExtra(StreamingService.EXTRA_SPEAKER_ID, serial)
                    putExtra(StreamingService.EXTRA_VOLUME, 15)
                })
                launched = true
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                errorShown = true
                status.text = e.message ?: "Ошибка теста"
                DiagLog.e("Ошибка теста: ${e.message}")
            } finally {
                client?.close()
                client = null
                if (!launched) start.isEnabled = true
            }
        }
    }

    // First connection only: the observed fingerprint is not an authenticated identity.
    // The following SberBoomClient connection enforces the saved certificate pin.
    private suspend fun confirmCertificate(ip: String, fingerprint: String): Boolean =
        suspendCancellableCoroutine { continuation ->
            val dialog = AlertDialog.Builder(this)
                .setTitle("Доверять колонке?")
                .setMessage("IP: $ip\nОтпечаток SHA-256:\n$fingerprint\n\nПодтвердите только свою колонку в доверенной локальной сети. Если есть ранее проверенный отпечаток, сравните его.")
                .setPositiveButton("Доверять") { _, _ ->
                    if (continuation.isActive) continuation.resume(true)
                }
                .setNegativeButton("Отмена") { _, _ ->
                    if (continuation.isActive) continuation.resume(false)
                }
                .setOnCancelListener {
                    if (continuation.isActive) continuation.resume(false)
                }
                .create()
            continuation.invokeOnCancellation { runOnUiThread { dialog.dismiss() } }
            if (continuation.isActive) dialog.show()
        }

    private fun halt() {
        pairing?.cancel()
        client?.close()
        client = null
        errorShown = false
        if (StreamingService.engineState.value !is StreamEngine.State.Idle) {
            startService(Intent(this, StreamingService::class.java).setAction(StreamingService.ACTION_STOP))
        }
        status.text = "Остановка"
        start.isEnabled = true
    }
}
