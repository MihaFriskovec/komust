package bench

import support.*
import kotlinx.coroutines.*
suspend fun work(checkpoint: () -> Unit, write: () -> Unit) {
    for (i in 1..2) {
        checkpoint()
        currentCoroutineContext().ensureActive()
        write()
    }
}
