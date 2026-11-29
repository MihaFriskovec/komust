package fixture
import lab.Trace

fun survivor(n:Int): Boolean = Trace.value("survivor", n) >= 5
