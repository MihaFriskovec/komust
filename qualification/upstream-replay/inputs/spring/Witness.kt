package measured
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.*
import io.komust.runtime.MutantRegistry
import java.lang.reflect.Proxy
import org.springframework.test.web.reactive.server.WebTestClient
import org.springframework.test.web.reactive.server.measuredList
import org.springframework.core.ParameterizedTypeReference
private fun activate() { val id=System.getProperty("site.id",""); if(id.isNotEmpty()) MutantRegistry.activate(id) }
class Witness {
 @Test fun nullableNestedList() {
  activate()
  val res=WebTestClient.ResponseSpec::class.java
  val spec=WebTestClient.ListBodySpec::class.java
  var called=""
  val proxy=Proxy.newProxyInstance(res.classLoader,arrayOf(res)) { _,m,a ->
   val arg=a.single()
   called=m.name+" "+(if (arg is ParameterizedTypeReference<*>) arg.type.typeName else (arg as Class<*>).name)
   Proxy.newProxyInstance(spec.classLoader,arrayOf(spec)){_,_,_->null}
  } as WebTestClient.ResponseSpec
  measuredList(proxy)
  println("OBS overload="+called)
  assertTrue(called.contains("java.lang.String"),called)
 }
}
