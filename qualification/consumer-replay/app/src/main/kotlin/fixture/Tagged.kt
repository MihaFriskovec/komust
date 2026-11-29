package fixture
import lab.Trace

fun tagged(n:Int): Boolean = Trace.value("tagged", n) >= 5
