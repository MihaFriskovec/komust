package measured
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.*
import io.komust.runtime.MutantRegistry
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.measuredCancellation
import kotlin.coroutines.EmptyCoroutineContext
private fun activate() { val id=System.getProperty("site.id",""); if(id.isNotEmpty()) MutantRegistry.activate(id) }
class Witness {
 @Test fun upstreamCancellation() {
  activate()
  val cause=CancellationException("cancelled")
  val job=Job()
  job.cancel(cause)
  val observed=listOf(measuredCancellation(cause,EmptyCoroutineContext),measuredCancellation(cause,Job()),measuredCancellation(cause,job),measuredCancellation(IllegalArgumentException(),job))
  println("OBS cancellation="+observed)
  assertEquals(listOf(false,false,true,false),observed)
 }
}
