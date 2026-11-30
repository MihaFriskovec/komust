package measured
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.*
import io.komust.runtime.MutantRegistry
import okio.Path.Companion.toPath
import okio.internal.measuredRelative
private fun activate() { val id=System.getProperty("site.id",""); if(id.isNotEmpty()) MutantRegistry.activate(id) }
class Witness {
 @Test fun relativeUnixDot() {
  activate()
  val path=measuredRelative("Users/jesse/hello.txt".toPath(),".".toPath()).toString()
  println("OBS path="+path)
  assertEquals("Users/jesse/hello.txt",path)
 }
 @Test fun samePath() {
  activate()
  assertEquals(".",measuredRelative("a".toPath(),"a".toPath()).toString())
 }
}
