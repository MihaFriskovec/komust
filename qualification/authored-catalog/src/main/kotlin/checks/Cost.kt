package checks
class PlusOnly { operator fun plus(b:PlusOnly)=1 }
fun operatorCheck(a:PlusOnly,b:PlusOnly)=a + b
