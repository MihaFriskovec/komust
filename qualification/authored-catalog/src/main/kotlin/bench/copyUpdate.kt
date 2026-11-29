package bench

import support.*
fun update(order: Order): Order = order.copy(paid = true)
