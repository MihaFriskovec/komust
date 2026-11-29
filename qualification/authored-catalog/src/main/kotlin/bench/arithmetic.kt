package bench

import support.*
fun product(left: () -> Int, right: () -> Int) = left() * right()
