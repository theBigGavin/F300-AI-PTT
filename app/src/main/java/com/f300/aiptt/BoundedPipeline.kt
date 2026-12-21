package com.f300.aiptt

import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** One producer / one consumer with backpressure and deterministic cancellation. */
internal object BoundedPipeline {
    private val END = Any()

    fun <T> run(
        capacity: Int = 2,
        preloadItems: Int = 0,
        /** Optional duration/state gate evaluated before the first consumer item is released. */
        startWhen: (producerFinished: Boolean) -> Boolean = { true },
        isActive: () -> Boolean = { true },
        consumerStarter: (Runnable) -> Thread = { Thread(it, "bounded-pipeline-consumer") },
        produce: (emit: (T) -> Unit, active: () -> Boolean) -> Unit,
        consume: (item: T, active: () -> Boolean) -> Unit,
    ) {
        require(capacity >= 1) { "队列容量至少为 1" }
        require(preloadItems in 0..capacity) { "预缓冲数量必须位于 0 到队列容量之间" }
        val queue = ArrayBlockingQueue<Any>(capacity)
        val stopped = AtomicBoolean(false)
        val producerFinished = AtomicBoolean(false)
        val consumerError = AtomicReference<Throwable?>(null)

        fun pipelineActive(): Boolean = isActive() && !stopped.get() && consumerError.get() == null

        val consumer = consumerStarter(Runnable {
            try {
                var preloaded = preloadItems == 0
                while (true) {
                    if (!pipelineActive()) throw PlaybackCancelled()
                    if (!startWhen(producerFinished.get())) {
                        Thread.sleep(10)
                        continue
                    }
                    if (!preloaded) {
                        if (producerFinished.get() || queue.size >= preloadItems) {
                            preloaded = true
                        } else {
                            Thread.sleep(10)
                            continue
                        }
                    }
                    val item = queue.poll(50, TimeUnit.MILLISECONDS) ?: continue
                    if (item === END) break
                    @Suppress("UNCHECKED_CAST")
                    consume(item as T, ::pipelineActive)
                }
            } catch (error: Throwable) {
                consumerError.compareAndSet(null, error)
                stopped.set(true)
            }
        })
        consumer.start()

        var producerError: Throwable? = null
        try {
            produce({ item ->
                while (pipelineActive()) {
                    if (queue.offer(item, 50, TimeUnit.MILLISECONDS)) return@produce
                }
                throw PlaybackCancelled()
            }, ::pipelineActive)
            producerFinished.set(true)

            var completed = false
            while (!completed) {
                if (!pipelineActive()) {
                    stopped.set(true)
                    queue.clear()
                }
                completed = queue.offer(END, 50, TimeUnit.MILLISECONDS)
            }
        } catch (error: Throwable) {
            producerError = error
            stopped.set(true)
            queue.clear()
            queue.offer(END)
        }

        try {
            consumer.join()
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            stopped.set(true)
            throw error
        }

        val consumerFailure = consumerError.get()
        if (consumerFailure != null && consumerFailure !is PlaybackCancelled) throw consumerFailure
        producerError?.let { throw it }
        if (consumerFailure != null) throw consumerFailure
        if (!isActive()) throw PlaybackCancelled()
    }
}
