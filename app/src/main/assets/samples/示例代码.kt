// 试试长按选中一段代码，或用放大镜查找关键字。
package demo

fun main() {
    val books = listOf("边城", "朝花夕拾", "海底两万里")
    books.forEachIndexed { index, book ->
        println("${index + 1}. $book")
    }
}
