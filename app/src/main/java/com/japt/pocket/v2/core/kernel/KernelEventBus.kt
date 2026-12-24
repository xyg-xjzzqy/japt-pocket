package com.japt.pocket.v2.core.kernel

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/** 类型化事件主题；插件只依赖主题和载荷类型，不接触发布者实现。 */
class EventTopic<T : Any>(val name: String) {
    init {
        require(name.isNotBlank()) { "事件主题不能为空" }
    }

    override fun toString(): String = "EventTopic($name)"
}

fun interface KernelEventHandler<T : Any> {
    fun handle(event: T)
}

fun interface KernelSubscription : AutoCloseable {
    override fun close()
}

data class EventDeliveryFailure(
    val topic: String,
    val handler: String,
    val cause: Throwable,
)

data class EventDeliveryReport(
    val delivered: Int,
    val failures: List<EventDeliveryFailure>,
)

/**
 * 进程内同步事件总线。
 *
 * 单个订阅者抛错不会阻断其它订阅者；错误随投递报告返回，不打印载荷或凭据。
 * 需要跨进程投递时应由平台适配插件实现，而不是把 Android Intent 引入内核。
 */
class KernelEventBus {

    private class SubscriptionImpl<T : Any>(
        private val owner: KernelEventBus,
        private val topicName: String,
        val handler: KernelEventHandler<T>,
    ) : KernelSubscription {
        @Volatile
        var closed: Boolean = false

        override fun close() {
            if (closed) return
            closed = true
            owner.remove(topicName, this)
        }
    }

    private val subscriptions = ConcurrentHashMap<String, CopyOnWriteArrayList<SubscriptionImpl<*>>>()

    fun <T : Any> subscribe(topic: EventTopic<T>, handler: KernelEventHandler<T>): KernelSubscription {
        val subscription = SubscriptionImpl(this, topic.name, handler)
        subscriptions.computeIfAbsent(topic.name) { CopyOnWriteArrayList() }.add(subscription)
        return subscription
    }

    @Suppress("UNCHECKED_CAST")
    fun <T : Any> publish(topic: EventTopic<T>, event: T): EventDeliveryReport {
        val listeners = subscriptions[topic.name] ?: return EventDeliveryReport(0, emptyList())
        var delivered = 0
        val failures = mutableListOf<EventDeliveryFailure>()
        for (subscription in listeners) {
            if (subscription.closed) continue
            try {
                (subscription.handler as KernelEventHandler<T>).handle(event)
                delivered++
            } catch (error: Throwable) {
                if (error is VirtualMachineError) throw error
                failures += EventDeliveryFailure(
                    topic = topic.name,
                    handler = subscription.handler.javaClass.name,
                    cause = error,
                )
            }
        }
        return EventDeliveryReport(delivered, failures)
    }

    private fun remove(topicName: String, subscription: SubscriptionImpl<*>) {
        val listeners = subscriptions[topicName] ?: return
        listeners.remove(subscription)
        if (listeners.isEmpty()) subscriptions.remove(topicName, listeners)
    }
}
