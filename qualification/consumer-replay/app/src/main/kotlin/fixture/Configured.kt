package fixture
import lab.Trace

fun configured(n:Int): Boolean = Trace.value("configured", n) >= 5
