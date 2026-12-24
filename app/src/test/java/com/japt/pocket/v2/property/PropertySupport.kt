package com.japt.pocket.v2.property

import io.kotest.property.Arb
import io.kotest.common.ExperimentalKotest
import io.kotest.property.PropTestConfig
import io.kotest.property.PropertyContext
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import kotlin.random.Random

/**
 * Shared conventions for regression properties.
 *
 * Each property corresponds to an invariant that survived a real bug fix. Inputs are generated
 * from the whole interesting domain, not only the example value recorded in the bug report.
 * Kotest prints the seed and the shrunk counterexample on failure, so every failure is replayable.
 */
internal const val PROPERTY_ATTEMPTS = 300
internal const val PROPERTY_SEED_ENV = "JAPT_PROPERTY_SEED"

/**
 * 每次运行都从随机种子开始；排查偶发反例时可设置 `JAPT_PROPERTY_SEED=<失败输出的 seed>` 精确重放。
 * minSuccess 显式等于迭代数：任何被丢弃的迭代都必须使测试失败，不能静默减少有效覆盖。
 */
@OptIn(ExperimentalKotest::class)
private fun propertyConfig(attempts: Int): PropTestConfig {
    val raw = System.getenv(PROPERTY_SEED_ENV)?.trim().orEmpty()
    val requestedSeed = raw.toLongOrNull()
    require(raw.isEmpty() || requestedSeed != null) {
        "$PROPERTY_SEED_ENV must be a signed 64-bit integer, got: $raw"
    }
    return PropTestConfig(
        seed = requestedSeed ?: Random.nextLong(),
        minSuccess = attempts,
        maxFailure = 1,
        iterations = attempts,
    )
}

/**
 * Kotest 5.9.1 对回调抛出的 AssertionError 可能按 assumption 计数，最后只报告
 * `passed 299 times (minSuccess rate was 300)`，并丢掉真正的反例。这里记录第一个失败，
 * 在 checkAll 返回或抛出后统一还原为带 seed、输入和原始 cause 的测试失败，避免循环不变量被静默吞掉。
 */
private class InvariantFailureRecorder {
    private var failure: Throwable? = null
    private var input: String? = null

    fun record(value: Any?, throwable: Throwable) {
        if (failure == null) {
            failure = throwable
            input = value?.toString()?.take(500)
        }
    }

    fun rethrow(seed: Long) {
        val cause = failure ?: return
        throw AssertionError("Property invariant failed (seed=$seed, input=$input): ${cause.message}", cause)
    }
}

@OptIn(ExperimentalKotest::class)
internal fun <A> forAll(
    arbs: Arb<A>,
    attempts: Int = PROPERTY_ATTEMPTS,
    invariant: suspend PropertyContext.(A) -> Unit,
): Unit = runBlocking {
    val config = propertyConfig(attempts)
    val seed = config.seed ?: error("Property seed must be explicit")
    val failures = InvariantFailureRecorder()
    try {
        checkAll(config, arbs) { value ->
            try {
                invariant(value)
            } catch (failure: Throwable) {
                failures.record(value, failure)
                throw failure
            }
        }
    } catch (failure: Throwable) {
        failures.rethrow(seed)
        throw failure
    }
    failures.rethrow(seed)
}

@OptIn(ExperimentalKotest::class)
internal fun <A, B> forAll(
    first: Arb<A>,
    second: Arb<B>,
    attempts: Int = PROPERTY_ATTEMPTS,
    invariant: suspend PropertyContext.(A, B) -> Unit,
): Unit = runBlocking {
    val config = propertyConfig(attempts)
    val seed = config.seed ?: error("Property seed must be explicit")
    val failures = InvariantFailureRecorder()
    try {
        checkAll(config, first, second) { a, b ->
            try {
                invariant(a, b)
            } catch (failure: Throwable) {
                failures.record("$a, $b", failure)
                throw failure
            }
        }
    } catch (failure: Throwable) {
        failures.rethrow(seed)
        throw failure
    }
    failures.rethrow(seed)
}

@OptIn(ExperimentalKotest::class)
internal fun <A, B, C> forAll(
    first: Arb<A>,
    second: Arb<B>,
    third: Arb<C>,
    attempts: Int = PROPERTY_ATTEMPTS,
    invariant: suspend PropertyContext.(A, B, C) -> Unit,
): Unit = runBlocking {
    val config = propertyConfig(attempts)
    val seed = config.seed ?: error("Property seed must be explicit")
    val failures = InvariantFailureRecorder()
    try {
        checkAll(config, first, second, third) { a, b, c ->
            try {
                invariant(a, b, c)
            } catch (failure: Throwable) {
                failures.record("$a, $b, $c", failure)
                throw failure
            }
        }
    } catch (failure: Throwable) {
        failures.rethrow(seed)
        throw failure
    }
    failures.rethrow(seed)
}

@OptIn(ExperimentalKotest::class)
internal fun <A, B, C, D> forAll(
    first: Arb<A>,
    second: Arb<B>,
    third: Arb<C>,
    fourth: Arb<D>,
    attempts: Int = PROPERTY_ATTEMPTS,
    invariant: suspend PropertyContext.(A, B, C, D) -> Unit,
): Unit = runBlocking {
    val config = propertyConfig(attempts)
    val seed = config.seed ?: error("Property seed must be explicit")
    val failures = InvariantFailureRecorder()
    try {
        checkAll(config, first, second, third, fourth) { a, b, c, d ->
            try {
                invariant(a, b, c, d)
            } catch (failure: Throwable) {
                failures.record("$a, $b, $c, $d", failure)
                throw failure
            }
        }
    } catch (failure: Throwable) {
        failures.rethrow(seed)
        throw failure
    }
    failures.rethrow(seed)
}

/**
 * 回归性质不接受“生成后丢弃”：失败用例应缩窄生成器，而不是降低成功次数。
 * 保留这个名称供定向测试使用，但违反条件会直接失败并给出原因，不抛 Kotest 的 assumption。
 */
internal fun requirePrecondition(condition: Boolean) {
    if (!condition) throw AssertionError("Property precondition was not met; narrow the generator instead of discarding")
}
