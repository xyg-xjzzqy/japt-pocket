package com.japt.pocket.v2.core.kernel

import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class MicroKernelTest {

    private data class Greeting(val text: String)
    private data class Service(val name: String)

    private class FakePlugin(
        val id: String,
        dependencies: Set<String> = emptySet(),
        val log: MutableList<String> = mutableListOf(),
        val onInstall: (PluginContext) -> Unit = {},
        val onStart: () -> Unit = {},
        val onStop: () -> Unit = {},
        val onUninstall: () -> Unit = {},
    ) : KernelPlugin {
        override val descriptor = KernelPluginDescriptor(id, dependencies = dependencies)
        override fun install(context: PluginContext) {
            log += "install:$id"
            onInstall(context)
        }
        override fun start() {
            log += "start:$id"
            onStart()
        }
        override fun stop() {
            log += "stop:$id"
            onStop()
        }
        override fun uninstall() {
            log += "uninstall:$id"
            onUninstall()
        }
    }

    private inline fun <reified T : Throwable> failure(block: () -> Unit): T {
        try {
            block()
        } catch (error: Throwable) {
            if (error is T) return error
            throw AssertionError("期望 ${T::class.java.simpleName}，实际 $error", error)
        }
        throw AssertionError("期望异常 ${T::class.java.simpleName}，但调用成功")
    }

    @Test
    fun `boot installs dependencies first and is idempotent`() {
        val log = mutableListOf<String>()
        val key = CapabilityKey<Service>("dependent.consumes")
        val alpha = FakePlugin("alpha", log = log)
        val base = FakePlugin(
            id = "base",
            log = log,
            onInstall = { context -> context.provide(CapabilityKey<Service>("base.service"), Service("ok")) },
        )
        val consumer = FakePlugin(
            id = "consumer",
            dependencies = setOf("base"),
            log = log,
            onInstall = { context ->
                context.provide(key, Service(context.require(CapabilityKey<Service>("base.service")).name))
            },
        )

        val kernel = MicroKernel(listOf(consumer, alpha, base))
        val first = kernel.boot()
        val second = kernel.boot()

        assertEquals(
            listOf("install:alpha", "install:base", "install:consumer", "start:alpha", "start:base", "start:consumer"),
            log,
        )
        assertEquals("ok", kernel.capability(key).name)
        assertEquals(KernelState.RUNNING, kernel.state)
        assertSame(first, second)
        assertEquals(listOf("alpha", "base", "consumer"), first.plugins.map { it.descriptor.id })
        assertTrue(first.plugins.all { it.state == PluginState.STARTED })
    }

    @Test
    fun `missing dependency is rejected before any plugin installs`() {
        val log = mutableListOf<String>()
        val kernel = MicroKernel(listOf(FakePlugin("consumer", setOf("absent"), log)))

        val error = failure<KernelConfigurationException> { kernel.boot() }

        assertTrue(error.message!!.contains("consumer -> absent"))
        assertTrue(log.isEmpty())
        assertEquals(KernelState.FAILED, kernel.state)
    }

    @Test
    fun `cycle is rejected with its actual path before any plugin installs`() {
        val log = mutableListOf<String>()
        val kernel = MicroKernel(
            listOf(
                FakePlugin("a", setOf("c"), log),
                FakePlugin("b", setOf("a"), log),
                FakePlugin("c", setOf("b"), log),
            ),
        )

        val error = failure<KernelConfigurationException> { kernel.boot() }

        assertTrue(error.message!!.contains("插件循环依赖"))
        assertTrue(error.message!!.contains("a -> b -> c -> a") || error.message!!.contains("a -> c -> b -> a"))
        assertTrue(log.isEmpty())
    }

    @Test
    fun `failed install rolls back earlier plugins capabilities and subscriptions`() {
        val log = mutableListOf<String>()
        val topic = EventTopic<Greeting>("greeting")
        val delivered = AtomicInteger()
        val good = FakePlugin(
            id = "good",
            log = log,
            onInstall = { context ->
                context.provide(CapabilityKey("good.service"), Service("good"))
                context.subscribe(topic) { delivered.incrementAndGet() }
            },
            onUninstall = { log += "release:good" },
        )
        val bad = FakePlugin(
            id = "bad",
            dependencies = setOf("good"),
            log = log,
            onInstall = { context ->
                context.provide(CapabilityKey("bad.service"), Service("bad"))
                context.subscribe(topic) { delivered.incrementAndGet() }
                throw IllegalStateException("broken install")
            },
        )
        val kernel = MicroKernel(listOf(bad, good))

        val error = failure<PluginInstallException> { kernel.boot() }

        assertEquals("bad", error.pluginId)
        assertTrue(error.cause is IllegalStateException)
        assertEquals(KernelState.FAILED, kernel.state)
        assertNull(kernel.find(CapabilityKey<Service>("good.service")))
        assertNull(kernel.find(CapabilityKey<Service>("bad.service")))
        assertTrue(log.containsAll(listOf("uninstall:good", "release:good")))
        assertEquals(EventDeliveryReport(0, emptyList()), kernel.events.publish(topic, Greeting("after rollback")))
        assertEquals(0, delivered.get())
        failure<KernelStateException> { kernel.capability(CapabilityKey<Service>("good.service")) }
    }

    @Test
    fun `failed start stops and uninstalls every installed plugin in reverse order`() {
        val log = mutableListOf<String>()
        val base = FakePlugin("base", log = log)
        val broken = FakePlugin("broken", log = log, onStart = { throw IllegalArgumentException("cannot start") })
        val kernel = MicroKernel(listOf(broken, base))

        val error = failure<PluginInstallException> { kernel.boot() }

        assertEquals("broken", error.pluginId)
        assertEquals(
            listOf(
                "install:base", "install:broken",
                "start:base", "start:broken",
                "stop:base", "uninstall:broken", "uninstall:base",
            ),
            log,
        )
        assertEquals(KernelState.FAILED, kernel.state)
        assertTrue(kernel.snapshot().single { it.descriptor.id == "base" }.state == PluginState.UNINSTALLED)
        assertTrue(kernel.snapshot().single { it.descriptor.id == "broken" }.state == PluginState.FAILED)
    }

    @Test
    fun `duplicate capability is rejected and does not overwrite the original provider`() {
        val key = CapabilityKey<Service>("shared")
        val original = Service("original")
        val first = FakePlugin("first", onInstall = { it.provide(key, original) })
        val duplicate = FakePlugin(
            "duplicate",
            dependencies = setOf("first"),
            onInstall = { it.provide(key, Service("replacement")) },
        )
        val kernel = MicroKernel(listOf(first, duplicate))

        failure<PluginInstallException> { kernel.boot() }

        assertNull(kernel.find(key))
    }

    @Test
    fun `shutdown stops dependents first and revokes their capabilities and subscriptions`() {
        val log = mutableListOf<String>()
        val topic = EventTopic<Greeting>("greeting")
        val delivered = AtomicInteger()
        val baseKey = CapabilityKey<Service>("base")
        val base = FakePlugin("base", log = log, onInstall = { it.provide(baseKey, Service("base")) })
        val dependent = FakePlugin(
            "dependent",
            dependencies = setOf("base"),
            log = log,
            onInstall = { it.subscribe(topic) { delivered.incrementAndGet() } },
        )
        val kernel = MicroKernel(listOf(dependent, base))
        kernel.boot()
        assertEquals(1, kernel.events.publish(topic, Greeting("before")).delivered)

        kernel.shutdown()

        assertEquals(KernelState.STOPPED, kernel.state)
        assertEquals(listOf("stop:dependent", "stop:base", "uninstall:dependent", "uninstall:base"), log.takeLast(4))
        assertNull(kernel.find(baseKey))
        assertEquals(0, kernel.events.publish(topic, Greeting("after")).delivered)
        assertTrue(kernel.snapshot().all { it.state == PluginState.UNINSTALLED })
        assertFalse(kernel.snapshot().any { it.state == PluginState.STARTED })
    }

    @Test
    fun `event bus isolates failing handlers and unsubscribe is idempotent`() {
        val bus = KernelEventBus()
        val topic = EventTopic<Greeting>("greeting")
        val first = bus.subscribe(topic) { }
        val otherTopic = EventTopic<Greeting>("other")
        val received = mutableListOf<String>()
        val failing = bus.subscribe(topic) { throw IllegalStateException("handler failed") }
        bus.subscribe(topic) { received += it.text }
        bus.subscribe(otherTopic) { received += "wrong-topic" }

        val report = bus.publish(topic, Greeting("hello"))

        assertEquals(2, report.delivered)
        assertEquals(1, report.failures.size)
        assertEquals("greeting", report.failures.single().topic)
        assertEquals(listOf("hello"), received)
        first.close()
        first.close()
        failing.close()
        assertEquals(1, bus.publish(topic, Greeting("again")).delivered)
        assertEquals(listOf("hello", "again"), received)
    }
}
