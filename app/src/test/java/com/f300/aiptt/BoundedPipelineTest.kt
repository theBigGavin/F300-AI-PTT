package com.f300.aiptt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class BoundedPipelineTest {
    @Test
    fun consumerStartsBeforeProducerFinishesAndPreservesOrder() {
        val firstConsumed = CountDownLatch(1)
        val consumed = Collections.synchronizedList(mutableListOf<Int>())

        BoundedPipeline.run<Int>(
            produce = { emit, _ ->
                emit(1)
                assertTrue("Consumer did not overlap production", firstConsumed.await(2, TimeUnit.SECONDS))
                emit(2)
                emit(3)
            },
            consume = { item, _ ->
                consumed.add(item)
                if (item == 1) firstConsumed.countDown()
            }
        )

        assertEquals(listOf(1, 2, 3), consumed)
    }

    @Test
    fun fullQueueAppliesBackpressureInsteadOfGrowingMemory() {
        val consumerStarted = CountDownLatch(1)
        val releaseConsumer = CountDownLatch(1)
        val thirdEmitted = CountDownLatch(1)
        val consumed = Collections.synchronizedList(mutableListOf<Int>())
        val failure = AtomicReference<Throwable?>()
        val producer = Thread {
            try {
                BoundedPipeline.run<Int>(
                    capacity = 1,
                    produce = { emit, _ ->
                        emit(1)
                        emit(2)
                        emit(3)
                        thirdEmitted.countDown()
                    },
                    consume = { item, _ ->
                        consumed.add(item)
                        if (item == 1) {
                            consumerStarted.countDown()
                            releaseConsumer.await(2, TimeUnit.SECONDS)
                        }
                    }
                )
            } catch (error: Throwable) {
                failure.set(error)
            }
        }
        producer.start()
        assertTrue(consumerStarted.await(2, TimeUnit.SECONDS))
        assertFalse("Queue accepted unbounded work", thirdEmitted.await(150, TimeUnit.MILLISECONDS))
        releaseConsumer.countDown()
        producer.join(2_000)
        assertFalse(producer.isAlive)
        failure.get()?.let { throw it }
        assertEquals(listOf(1, 2, 3), consumed)
    }

    @Test
    fun consumerFailurePropagatesAndStopsProduction() {
        val error = assertThrows(IllegalStateException::class.java) {
            BoundedPipeline.run<Int>(
                produce = { emit, active ->
                    var value = 0
                    while (active()) emit(value++)
                },
                consume = { _, _ -> throw IllegalStateException("expected") }
            )
        }
        assertEquals("expected", error.message)
    }

    @Test
    fun preloadWaitsForEnoughAudioWithoutReordering() {
        val consumed = Collections.synchronizedList(mutableListOf<Int>())
        BoundedPipeline.run<Int>(
            capacity = 2,
            preloadItems = 2,
            produce = { emit, _ ->
                emit(1)
                Thread.sleep(50)
                assertTrue("Preload consumed the first item too early", consumed.isEmpty())
                emit(2)
            },
            consume = { item, _ -> consumed.add(item) }
        )
        assertEquals(listOf(1, 2), consumed)
    }

    @Test
    fun preloadOnlyGatesInitialPlayback() {
        val thirdConsumed = CountDownLatch(1)
        BoundedPipeline.run<Int>(
            capacity = 3,
            preloadItems = 2,
            produce = { emit, _ ->
                emit(1)
                emit(2)
                emit(3)
                assertTrue("Preload was incorrectly reapplied", thirdConsumed.await(2, TimeUnit.SECONDS))
                emit(4)
            },
            consume = { item, _ -> if (item == 3) thirdConsumed.countDown() }
        )
    }

    @Test
    fun preloadDoesNotDeadlockAReplyShorterThanTheBuffer() {
        val consumed = Collections.synchronizedList(mutableListOf<Int>())
        BoundedPipeline.run<Int>(
            capacity = 2,
            preloadItems = 2,
            produce = { emit, _ -> emit(1) },
            consume = { item, _ -> consumed.add(item) }
        )
        assertEquals(listOf(1), consumed)
    }

    @Test
    fun cancelledPipelineDoesNotBlock() {
        assertThrows(PlaybackCancelled::class.java) {
            BoundedPipeline.run<Int>(
                isActive = { false },
                produce = { _, _ -> },
                consume = { _, _ -> }
            )
        }
    }
}
