package id.kemon.pairing

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/**
 * The single teardown funnel for every [PairingController] cancel path
 * (issue #23 follow-up, manual-testing crash): expiry timer, waiting-phase
 * Cancel/Back, `start()` replacement, and `onCleared()`.
 *
 * Why: [PairingController.cancel] sends `cancel` and closes the TLS
 * channel — a network write (`close_notify`). Called from the expiry
 * timer (main thread) it threw `NetworkOnMainThreadException` from
 * `TlsControlChannel.close()` and crashed the app every time the
 * countdown reached zero. Every cancel now runs here, off the calling
 * thread, on [Dispatchers.IO]; [TlsControlChannel.close] additionally
 * never throws, so no caller can crash on teardown.
 *
 * Double-cancel is safe without coordination: the controller sends the
 * wire `cancel` only while its session is live and its channel close is
 * a no-op the second time. State updates and navigation stay with the
 * caller and happen after the call, exactly once, in order.
 */
object PairingTeardown {

    /** Fire-and-forget cancel from any thread (main included). */
    fun cancel(scope: CoroutineScope, controller: PairingController?) {
        if (controller == null) return
        scope.launch(Dispatchers.IO) { runCatching { controller.cancel() } }
    }

    /** Countdown expiry teardown (Q15): identical wire effect to cancel. */
    fun expire(scope: CoroutineScope, controller: PairingController?) =
        cancel(scope, controller)

    /**
     * `onCleared()` teardown: the VM is going away, so there is no scope
     * left to launch into — block briefly on a worker instead of touching
     * the network on the calling (main) thread.
     */
    fun cleared(controller: PairingController?) {
        if (controller == null) return
        runBlocking(Dispatchers.IO) { runCatching { controller.cancel() } }
    }

    /**
     * Blocking test seam with the same off-thread guarantee as the
     * production paths: runs the cancel on IO and waits for it, so tests
     * can assert the channel was touched off the calling thread.
     */
    fun cancelAndWait(controller: PairingController) {
        runBlocking(Dispatchers.IO) { runCatching { controller.cancel() } }
    }

    /** Test seam: blocking expiry with the same guarantee. */
    fun expireAndWait(controller: PairingController) = cancelAndWait(controller)
}
