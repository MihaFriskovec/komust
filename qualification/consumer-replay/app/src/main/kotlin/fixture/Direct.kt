package fixture
import lab.Trace

fun direct(n:Int): Boolean = Trace.value("direct", n) >= 5
