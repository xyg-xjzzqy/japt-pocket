package com.japt.pocket.v2.core.kernel

import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap

/** 能力键只标识一个接口契约；同名的不同类型注册会在发布时被拒绝。 */
class CapabilityKey<T : Any>(val name: String) {
    init {
        require(name.isNotBlank()) { "能力键不能为空" }
    }

    override fun equals(other: Any?): Boolean = other is CapabilityKey<*> && other.name == name

    override fun hashCode(): Int = name.hashCode()

    override fun toString(): String = "CapabilityKey($name)"
}

data class KernelPluginDescriptor(
    val id: String,
    val version: String = "1.0.0",
    val dependencies: Set<String> = emptySet(),
)

/** 插件只能经此上下文发布/消费能力、订阅/发布事件，不得持有别的插件实例。 */
interface PluginContext {
    fun <T : Any> provide(key: CapabilityKey<T>, service: T)
    fun <T : Any> require(key: CapabilityKey<T>): T
    fun <T : Any> find(key: CapabilityKey<T>): T?
    fun <T : Any> publish(topic: EventTopic<T>, event: T): EventDeliveryReport
    fun <T : Any> subscribe(topic: EventTopic<T>, handler: KernelEventHandler<T>): KernelSubscription
}

interface KernelPlugin {
    val descriptor: KernelPluginDescriptor
    fun install(context: PluginContext)
    fun start() = Unit
    fun stop() = Unit
    fun uninstall() = Unit
}

enum class PluginState { REGISTERED, INSTALLED, STARTED, STOPPED, FAILED, UNINSTALLED }
enum class KernelState { CREATED, RUNNING, STOPPED, FAILED }

data class PluginSnapshot(
    val descriptor: KernelPluginDescriptor,
    val state: PluginState,
)

data class KernelBootReport(
    val plugins: List<PluginSnapshot>,
    val startupNanos: Long,
)

class KernelConfigurationException(message: String) : IllegalStateException(message)
class KernelStateException(message: String) : IllegalStateException(message)
class CapabilityUnavailableException(val key: String) : IllegalStateException("能力尚未激活: $key")
class DuplicateCapabilityException(val key: String) : IllegalStateException("能力已被注册: $key")
class PluginInstallException(val pluginId: String, cause: Throwable) :
    RuntimeException("插件安装失败: $pluginId", cause)

/**
 * 进程内微内核：只负责插件发现、依赖拓扑、生命周期、回滚、能力注册表和消息总线。
 *
 * 它不依赖 Android、Hilt 或任何业务包。平台插件负责把外部框架适配为能力；
 * 卸载后该插件发布的能力和订阅全部撤销。
 */
class MicroKernel(
    plugins: Iterable<KernelPlugin>,
    val events: KernelEventBus = KernelEventBus(),
) {
    private data class CapabilityBinding(val owner: String, val value: Any)

    private val lock = Any()
    private val pluginsById: Map<String, KernelPlugin>
    private val states = linkedMapOf<String, PluginState>()
    private val capabilities = ConcurrentHashMap<String, CapabilityBinding>()
    private val ownedCapabilities = mutableMapOf<String, MutableSet<String>>()
    private val ownedSubscriptions = mutableMapOf<String, MutableList<KernelSubscription>>()
    private val installed = mutableListOf<String>()
    private val started = mutableListOf<String>()
    private var bootReport: KernelBootReport? = null

    @Volatile
    var state: KernelState = KernelState.CREATED
        private set

    init {
        val registry = linkedMapOf<String, KernelPlugin>()
        for (plugin in plugins) {
            val id = plugin.descriptor.id
            require(id.isNotBlank()) { "插件 id 不能为空" }
            require(plugin.descriptor.dependencies.none { it.isBlank() }) { "插件 $id 有空依赖名" }
            require(registry.put(id, plugin) == null) { "插件重复注册: $id" }
            states[id] = PluginState.REGISTERED
        }
        pluginsById = registry.toMap()
    }

    fun boot(): KernelBootReport = synchronized(lock) {
        if (state == KernelState.RUNNING) return@synchronized checkNotNull(bootReport)
        check(state == KernelState.CREATED) { "内核不可从 $state 启动" }
        val startedAt = System.nanoTime()
        val order = try {
            resolveOrder()
        } catch (error: KernelConfigurationException) {
            state = KernelState.FAILED
            throw error
        }
        var current: String? = null
        try {
            for (id in order) {
                current = id
                pluginsById.getValue(id).install(contextFor(id))
                installed += id
                states[id] = PluginState.INSTALLED
            }
            for (id in order) {
                current = id
                pluginsById.getValue(id).start()
                started += id
                states[id] = PluginState.STARTED
            }
            current = null
            state = KernelState.RUNNING
            KernelBootReport(snapshotLocked(), System.nanoTime() - startedAt).also { bootReport = it }
        } catch (error: Throwable) {
            rollback(order)
            current?.let { states[it] = PluginState.FAILED }
            state = KernelState.FAILED
            if (error is VirtualMachineError) throw error
            throw PluginInstallException(current ?: "unknown", error)
        }
    }

    fun <T : Any> capability(key: CapabilityKey<T>): T {
        if (state != KernelState.RUNNING) throw KernelStateException("内核未运行: $state")
        return find(key) ?: throw CapabilityUnavailableException(key.name)
    }

    @Suppress("UNCHECKED_CAST")
    fun <T : Any> find(key: CapabilityKey<T>): T? {
        val binding = capabilities[key.name] ?: return null
        return try {
            binding.value as T
        } catch (error: ClassCastException) {
            throw IllegalStateException("能力类型不匹配: ${key.name}", error)
        }
    }

    fun snapshot(): List<PluginSnapshot> = synchronized(lock) { snapshotLocked() }

    fun shutdown() = synchronized(lock) {
        if (state != KernelState.RUNNING) return@synchronized
        rollback(resolveOrder())
        state = KernelState.STOPPED
    }

    private fun snapshotLocked(): List<PluginSnapshot> =
        pluginsById.values
            .sortedBy { it.descriptor.id }
            .map { PluginSnapshot(it.descriptor, states.getValue(it.descriptor.id)) }

    private fun contextFor(owner: String): PluginContext = object : PluginContext {
        override fun <T : Any> provide(key: CapabilityKey<T>, service: T) {
            val previous = capabilities.putIfAbsent(key.name, CapabilityBinding(owner, service))
            if (previous != null) throw DuplicateCapabilityException(key.name)
            synchronized(lock) { ownedCapabilities.getOrPut(owner) { linkedSetOf() } += key.name }
        }

        override fun <T : Any> require(key: CapabilityKey<T>): T =
            find(key) ?: throw CapabilityUnavailableException(key.name)

        override fun <T : Any> find(key: CapabilityKey<T>): T? = this@MicroKernel.find(key)

        override fun <T : Any> publish(topic: EventTopic<T>, event: T): EventDeliveryReport =
            events.publish(topic, event)

        override fun <T : Any> subscribe(
            topic: EventTopic<T>,
            handler: KernelEventHandler<T>,
        ): KernelSubscription {
            val subscription = events.subscribe(topic, handler)
            synchronized(lock) { ownedSubscriptions.getOrPut(owner) { mutableListOf() } += subscription }
            return subscription
        }
    }

    private fun resolveOrder(): List<String> {
        val missing = mutableListOf<String>()
        for (plugin in pluginsById.values.sortedBy { it.descriptor.id }) {
            for (dependency in plugin.descriptor.dependencies.sorted()) {
                if (dependency !in pluginsById) missing += "${plugin.descriptor.id} -> $dependency"
            }
        }
        if (missing.isNotEmpty()) {
            throw KernelConfigurationException("缺少插件依赖: ${missing.joinToString()}")
        }

        val visiting = ArrayDeque<String>()
        val visitingSet = mutableSetOf<String>()
        val visited = mutableSetOf<String>()
        val order = mutableListOf<String>()
        fun visit(id: String) {
            if (id in visited) return
            if (!visitingSet.add(id)) {
                val cycle = visiting.dropWhile { it != id } + id
                throw KernelConfigurationException("插件循环依赖: ${cycle.joinToString(" -> ")}")
            }
            visiting.addLast(id)
            pluginsById.getValue(id).descriptor.dependencies.sorted().forEach(::visit)
            visiting.removeLast()
            visitingSet.remove(id)
            visited += id
            order += id
        }
        pluginsById.keys.sorted().forEach(::visit)
        return order
    }

    private fun rollback(order: List<String>) {
        for (id in started.asReversed()) {
            states[id] = PluginState.STOPPED
            runCatching { pluginsById.getValue(id).stop() }
        }
        started.clear()
        for (id in installed.asReversed()) {
            states[id] = PluginState.UNINSTALLED
            runCatching { pluginsById.getValue(id).uninstall() }
        }
        installed.clear()
        for (id in order) revoke(id)
    }

    private fun revoke(owner: String) {
        ownedSubscriptions.remove(owner)?.forEach { runCatching { it.close() } }
        ownedCapabilities.remove(owner)?.forEach { key ->
            val current = capabilities[key]
            if (current?.owner == owner) capabilities.remove(key, current)
        }
    }
}
