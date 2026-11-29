package fixture
import lab.Trace

fun resource(n:Int): Boolean = Trace.value("resource", n) >= 5
