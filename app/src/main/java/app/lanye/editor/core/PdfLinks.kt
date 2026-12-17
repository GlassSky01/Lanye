package app.lanye.editor.core

/** A normalized link rectangle in screen coordinates. */
data class PdfArea(val left: Float, val top: Float, val right: Float, val bottom: Float, val target: String)

/**
 * Some Android 15 images return an empty getGotoLinks() for direct PDF destinations.
 * Supplement the platform for small, conventional xref tables. No streams are inflated,
 * no actions executed, no guessing page order. Unsupported structures return no areas.
 * Called only inside the isolated PDF service.
 */
object PdfLinks {
    const val MAX_BYTES = 8 * 1024 * 1024

    fun read(bytes: ByteArray, pageCount: Int): Map<Int, List<PdfArea>> {
        if (bytes.size !in 10..MAX_BYTES || pageCount !in 1..1500) return emptyMap()
        return runCatching { Index(bytes.toString(Charsets.ISO_8859_1)).links(pageCount) }.getOrDefault(emptyMap())
    }

    private sealed interface Value
    private data class Ref(val id: Int, val generation: Int) : Value
    private class Atom(val value: String) : Value
    private class Literal(val value: String) : Value
    private class Dict(val fields: Map<String, Value>) : Value {
        operator fun get(name: String) = fields[name]
        fun atom(name: String) = (get(name) as? Atom)?.value
    }
    private class Items(val items: List<Value>) : Value
    private class Page(val ref: Ref, val page: Dict, val box: List<Float>?, val rotation: Int)

    private class Index(val data: String) {
        private var pos = 0
        private var budget = 240_000
        private val xref = mutableMapOf<Ref, Int>()
        private val objects = mutableMapOf<Ref, Value>()
        private val visited = mutableSetOf<Ref>()
        private val pages = arrayListOf<Page>()

        fun links(pageCount: Int): Map<Int, List<PdfArea>> {
            pos = data.lastIndexOf("startxref").also { require(it >= 0) } + 9
            pos = word().toInt()
            require(word() == "xref")
            var count = 0
            while (true) {
                val token = word()
                if (token == "trailer") break
                val base = token.toInt()
                val length = word().toInt()
                require(base in 0..1_000_000 && length in 0..40000 && count + length <= 40000)
                count += length
                repeat(length) { i ->
                    val offset = word().toInt()
                    val generation = word().toInt()
                    if (word() == "n") xref[Ref(i + base, generation)] = offset
                }
            }
            val trailer = value(0) as Dict
            require(trailer["/Prev"] == null && trailer["/Encrypt"] == null && trailer["/XRefStm"] == null)
            val root = lookup(trailer["/Root"]) as Dict
            visit(root["/Pages"] as Ref, null, 0, 0)
            require(pages.size == pageCount)
            val order = pages.mapIndexed { n, page -> page.ref to n }.toMap()
            val result = mutableMapOf<Int, List<PdfArea>>()
            var areas = 0
            for ((i, page) in pages.withIndex()) {
                val box = page.box ?: continue
                if (page.rotation % 360 != 0) continue
                val w = box[2] - box[0]
                val h = box[3] - box[1]
                if (w <= 0 || h <= 0) continue
                val annotations = lookup(page.page["/Annots"]) as? Items ?: continue
                val links = mutableListOf<PdfArea>()
                for (entry in annotations.items.take(256)) {
                    if (areas >= 3000) break
                    val annotation = lookup(entry) as? Dict ?: continue
                    if (annotation.atom("/Subtype") != "/Link") continue
                    val dest = target(annotation, order) ?: continue
                    val r = rect(annotation["/Rect"]) ?: continue
                    val left = (minOf(r[0], r[2]) - box[0]) / w
                    val top = (box[3] - maxOf(r[1], r[3])) / h
                    val right = (maxOf(r[0], r[2]) - box[0]) / w
                    val bottom = (box[3] - minOf(r[1], r[3])) / h
                    if (left in 0f..1f && top in 0f..1f && right in left..1f && bottom in top..1f) {
                        links.add(PdfArea(left, top, right, bottom, dest))
                        areas++
                    }
                }
                if (links.isNotEmpty()) result[i] = links
            }
            return result
        }

        private fun target(annotation: Dict, order: Map<Ref, Int>): String? {
            val action = lookup(annotation["/A"]) as? Dict
            val destination = when (action?.atom("/S")) {
                "/URI" -> {
                    val link = (action["/URI"] as? Literal)?.value ?: return null
                    return (Links.classify(link) as? LinkTarget.External)?.url
                }
                "/GoTo" -> action["/D"]
                null -> annotation["/Dest"]
                else -> return null
            }
            val array = lookup(destination) as? Items ?: return null
            val ref = array.items.firstOrNull() as? Ref ?: return null
            return order[ref]?.let { "#page=" + (it + 1) }
        }

        private fun rect(value: Value?): List<Float>? {
            val array = (lookup(value) as? Items)?.items ?: return null
            if (array.size != 4) return null
            return array.map { (it as? Atom)?.value?.toFloatOrNull()?.takeIf(Float::isFinite) ?: return null }
        }

        private fun visit(ref: Ref, inherited: List<Float>?, rotation: Int, depth: Int) {
            require(depth < 32 && visited.size < 4000 && visited.add(ref))
            val node = lookup(ref) as Dict
            val box = rect(node["/CropBox"]) ?: rect(node["/MediaBox"]) ?: inherited
            val angle = node.atom("/Rotate")?.toIntOrNull() ?: rotation
            when (node.atom("/Type")) {
                "/Pages" -> {
                    val children = lookup(node["/Kids"]) as Items
                    children.items.forEach { visit(it as Ref, box, angle, depth + 1) }
                }
                "/Page" -> pages.add(Page(ref, node, box, angle))
                else -> error("Unrecognized page")
            }
        }

        private fun lookup(item: Value?): Value? {
            if (item !is Ref) return item
            objects[item]?.let { return it }
            pos = xref[item] ?: return null
            require(word().toInt() == item.id && word().toInt() == item.generation && word() == "obj")
            return value(0).also { objects[item] = it }
        }

        private fun skip() {
            while (pos < data.length) {
                if (data[pos] == '%') {
                    while (pos < data.length && data[pos] !in "\r\n") pos++
                } else if (data[pos] <= ' ') pos++ else break
            }
        }

        private fun word(): String {
            require(--budget >= 0)
            skip()
            val start = pos
            val c = data[pos++]
            when {
                c == '<' && data.getOrNull(pos) == '<' || c == '>' && data.getOrNull(pos) == '>' -> pos++
                c !in "[]()<>" -> while (pos < data.length && data[pos] > ' ' && data[pos] !in "[]()<>/%") {
                    pos++
                    require(pos - start <= 256)
                }
            }
            return data.substring(start, pos)
        }

        private fun value(depth: Int): Value {
            require(depth < 32)
            val token = word()
            return when (token) {
                "<<" -> {
                    val fields = mutableMapOf<String, Value>()
                    while (true) {
                        val key = word()
                        if (key == ">>") break
                        require(key.startsWith("/") && fields.size < 1024)
                        fields[key] = value(depth + 1)
                    }
                    Dict(fields)
                }
                "[" -> {
                    val list = mutableListOf<Value>()
                    skip()
                    while (data[pos] != ']') {
                        require(list.size < 5000)
                        list.add(value(depth + 1))
                        skip()
                    }
                    pos++
                    Items(list)
                }
                "(" -> {
                    val literal = StringBuilder()
                    var nesting = 1
                    while (nesting > 0) {
                        val c = data[pos++]
                        when (c) {
                            '\\' -> {
                                val escaped = data[pos++]
                                require(escaped == '(' || escaped == ')' || escaped == '\\')
                                literal.append(escaped)
                            }
                            '(' -> { nesting++; literal.append(c) }
                            ')' -> if (--nesting > 0) literal.append(c)
                            else -> literal.append(c)
                        }
                        require(literal.length <= 4096)
                    }
                    Literal(literal.toString())
                }
                "<" -> {
                    val end = data.indexOf('>', pos)
                    require(end >= pos && end - pos <= 8192)
                    pos = end + 1
                    Literal("")
                }
                else -> {
                    val id = token.toIntOrNull()
                    if (id != null) {
                        val save = pos
                        val generation = word().toIntOrNull()
                        if (generation != null && word() == "R") return Ref(id, generation)
                        pos = save
                    }
                    Atom(token)
                }
            }
        }
    }
}
