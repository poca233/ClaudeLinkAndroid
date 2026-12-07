package io.nekohasekai.sfa.claudelink

import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.util.concurrent.FutureTask
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class LinkRequestControl {
    private val cancelled = AtomicBoolean(false)
    private var close: (() -> Unit)? = null
    fun attach(action: () -> Unit) {
        synchronized(this) {
            if (!cancelled.get()) { close = action; return }
        }
        LinkDeadline.release(action)
        throw InterruptedIOException("Request cancelled")
    }
    fun check() { if (cancelled.get() || Thread.currentThread().isInterrupted) throw InterruptedIOException("Request cancelled") }
    fun finish() { synchronized(this) { close = null } }
    fun cancel() {
        cancelled.set(true)
        val action = synchronized(this) { close.also { close = null } }
        if (action != null) LinkDeadline.release(action)
    }
}

/** Independent deadlines: a stuck DNS/JNI/socket worker can never hold the caller's Job open. */
object LinkDeadline {
    private val counter = AtomicInteger()
    private fun threads(prefix: String) = ThreadFactory { task -> Thread(task, "$prefix-${counter.incrementAndGet()}").apply { isDaemon = true } }
    private val workers = ThreadPoolExecutor(0, 16, 30, TimeUnit.SECONDS, SynchronousQueue(), threads("link-request"), ThreadPoolExecutor.AbortPolicy())
    private val closing = ThreadPoolExecutor(0, 4, 30, TimeUnit.SECONDS, SynchronousQueue(), threads("link-close"), ThreadPoolExecutor.DiscardPolicy())
    private val timers = ScheduledThreadPoolExecutor(1, threads("link-deadline")).apply { removeOnCancelPolicy = true }
    internal fun release(action: () -> Unit) { closing.execute { runCatching(action) } }

    suspend fun <T> run(timeoutMs: Long, block: (LinkRequestControl) -> T): T = suspendCancellableCoroutine { continuation ->
        val finished = AtomicBoolean(false)
        val control = LinkRequestControl()
        val timerReference = AtomicReference<java.util.concurrent.ScheduledFuture<*>?>()
        val worker = FutureTask<Unit> {
            try {
                val answer = block(control)
                if (finished.compareAndSet(false, true)) continuation.resume(answer)
            } catch (error: Throwable) {
                if (finished.compareAndSet(false, true)) continuation.resumeWithException(error)
            } finally { control.finish(); timerReference.get()?.cancel(false) }
        }
        val timer = timers.schedule({
            if (finished.compareAndSet(false, true)) {
                control.cancel(); worker.cancel(true)
                continuation.resumeWithException(SocketTimeoutException("Request deadline exceeded"))
            }
        }, timeoutMs, TimeUnit.MILLISECONDS)
        timerReference.set(timer)
        if (finished.get()) timer.cancel(false)
        continuation.invokeOnCancellation {
            if (finished.compareAndSet(false, true)) { control.cancel(); worker.cancel(true) }
            timer.cancel(false)
        }
        // Resume may race with cancellation; the terminal CAS owns all outcomes.
        if (!finished.get()) try { workers.execute(worker) }
        catch (error: RejectedExecutionException) {
            if (finished.compareAndSet(false, true)) continuation.resumeWithException(InterruptedIOException("Request workers busy"))
        }
        if (finished.get()) timer.cancel(false)
    }
}
