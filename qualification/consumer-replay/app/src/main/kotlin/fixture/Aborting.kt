package fixture
import lab.Trace

fun aborting(n:Int): Boolean = Trace.value("aborting", n) >= 5
