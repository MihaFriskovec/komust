package fixture
import lab.Trace

fun gated(open:Boolean, n:Int): Boolean = open && Trace.value("gated", n) >= 5
