package fixture
import lab.Trace

fun dynamic(n:Int): Boolean = Trace.value("dynamic", n) >= 5
