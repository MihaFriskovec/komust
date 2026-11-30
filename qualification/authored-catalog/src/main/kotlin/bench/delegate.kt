package bench

import support.*
import kotlin.reflect.KProperty
class Reading(val values: Map<String,Int>) {
    operator fun getValue(owner: Any?, prop: KProperty<*>): Int = values[prop.name] ?: 1
}
class Meter(values: Map<String,Int>) { val level: Int by Reading(values) }
