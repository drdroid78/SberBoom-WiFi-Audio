package ru.drdroid78.sberboom.audio

import ru.drdroid78.sberboom.protocol.Protocol

/**
 * Один независимо авторизованный endpoint динамика.
 *
 * Это транспортная цель прямого многодинамикового режима, а не облачная
 * стереопара Sber. Для каждого endpoint используются его собственные PIN/JWT
 * и certificate pin; секреты не копируются между колонками.
 */
data class SpeakerTarget(
    val host: String,
    val wsPort: Int = Protocol.DEFAULT_PORT,
    val speakerId: String = "",
    val pinToken: String? = null,
    val jwt: String? = null,
    val certificatePin: String? = null
) {
    val endpointKey: String
        get() = "${host.trim().lowercase()}:$wsPort"
}

/** Локальные ограничения и проверки прямого fan-out; не firmware contract. */
object MultiRoomPlan {
    const val MAX_TARGETS = 8

    fun validate(targets: List<SpeakerTarget>) {
        require(targets.isNotEmpty()) { "Нужен хотя бы один динамик" }
        require(targets.size <= MAX_TARGETS) { "Одновременно поддерживается не более $MAX_TARGETS динамиков" }
        targets.forEachIndexed { index, target ->
            require(target.host.isNotBlank()) { "Не задан адрес динамика ${index + 1}" }
            require(target.wsPort in 1..65535) { "Некорректный WebSocket-порт динамика ${index + 1}" }
        }
        val duplicates = targets.groupingBy { it.endpointKey }.eachCount().filterValues { it > 1 }.keys
        require(duplicates.isEmpty()) { "Endpoint динамиков повторяется: ${duplicates.joinToString()}" }
    }

    /** Уникальные чётные UDP-порты в подтверждённом диапазоне протокола. */
    fun allocatePorts(count: Int, random: java.util.Random = java.util.Random()): List<Int> {
        require(count in 1..MAX_TARGETS)
        val ports = LinkedHashSet<Int>()
        while (ports.size < count) ports += Protocol.chooseUdpPort(random)
        return ports.toList()
    }
}
