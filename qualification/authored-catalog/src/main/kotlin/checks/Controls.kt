package checks

data class Parcel(val paid:Boolean, val code:String)
class Faux(val paid:Boolean) { fun copy(paid:Boolean = this.paid) = Faux(paid) }
fun ordinaryCopy(f:Faux) = f.copy(paid=true).paid
fun dataCopy(p:Parcel) = p.copy(paid=true)
fun discard(n:Int,b:Int,log:MutableList<String>):Int {
    val unused = n + b
    log.add("after")
    return n
}
