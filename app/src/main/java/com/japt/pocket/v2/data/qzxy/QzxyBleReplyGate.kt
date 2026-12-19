package com.japt.pocket.v2.data.qzxy

/**
 * 蓝牙协议帧没有请求序号：按“操作代次 + 写完成屏障”隔离应答。
 * 开始新操作会丢弃此前缓存；写帧完成前到达的帧一律视为旧会话/旧请求的迟到应答。
 */
internal class QzxyBleReplyGate {
    private data class Frame(val generation: Long, val cmd: Int, val payload: ByteArray)

    private val lock = Any()
    private val pending = ArrayDeque<Frame>()
    private var activeGeneration = 0L
    private var lastGeneration = 0L
    private var accepting = false

    fun beginOperation(): Long = synchronized(lock) {
        accepting = false
        pending.clear()
        lastGeneration += 1
        activeGeneration = lastGeneration
        activeGeneration
    }

    /** 仅在整条请求写完后开放接收；旧操作或已断开/重置的代次不可再开放。 */
    fun markWriteComplete(generation: Long): Boolean = synchronized(lock) {
        if (generation == activeGeneration && generation == lastGeneration) {
            accepting = true
            true
        } else {
            false
        }
    }

    fun offer(cmd: Int, payload: ByteArray): Boolean = synchronized(lock) {
        if (!accepting || activeGeneration == 0L) return@synchronized false
        pending.addLast(Frame(activeGeneration, cmd, payload.copyOf()))
        true
    }

    fun poll(generation: Long, replyCmd: Int): ByteArray? = synchronized(lock) {
        if (generation != activeGeneration) return@synchronized null
        val iterator = pending.iterator()
        while (iterator.hasNext()) {
            val frame = iterator.next()
            if (frame.generation == generation && frame.cmd == replyCmd) {
                iterator.remove()
                return@synchronized frame.payload
            }
        }
        null
    }

    fun isActive(generation: Long): Boolean = synchronized(lock) {
        generation == activeGeneration && generation == lastGeneration
    }

    fun endOperation(generation: Long) = synchronized(lock) {
        if (generation == activeGeneration) {
            accepting = false
            pending.clear()
        }
    }

    /** 断连/重连边界：在途等待立即失效，未消费的迟到应答全部作废。 */
    fun reset() = synchronized(lock) {
        accepting = false
        pending.clear()
        lastGeneration += 1
        activeGeneration = 0L
    }
}
