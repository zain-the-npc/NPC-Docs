package com.example.docscanner

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.InputStream
import java.util.zip.ZipFile

/** Tiny XML node. Element + attribute names have namespace prefixes stripped (except r:xxx). */
class XN(val name: String, val attrs: Map<String, String>) {
    val kids = ArrayList<XN>()
    var text = StringBuilder()
    fun c(n: String): XN? = kids.firstOrNull { it.name == n }
    fun cs(n: String): List<XN> = kids.filter { it.name == n }
    fun a(n: String): String? = attrs[n]
    fun d(n: String): Double? = attrs[n]?.toDoubleOrNull()
    fun path(vararg p: String): XN? {
        var x: XN? = this
        for (s in p) x = x?.c(s)
        return x
    }
    fun desc(n: String): XN? {
        for (k in kids) {
            if (k.name == n) return k
            k.desc(n)?.let { return it }
        }
        return null
    }
}

private fun local(s: String): String {
    val i = s.indexOf(':')
    return if (i < 0) s else s.substring(i + 1)
}

fun parseXml(ins: InputStream): XN? {
    val p = Xml.newPullParser()
    p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
    p.setInput(ins, null)
    val stack = ArrayList<XN>()
    var root: XN? = null
    var ev = p.eventType
    while (ev != XmlPullParser.END_DOCUMENT) {
        when (ev) {
            XmlPullParser.START_TAG -> {
                val at = HashMap<String, String>()
                for (i in 0 until p.attributeCount) {
                    val raw = p.getAttributeName(i)
                    val key = if (raw.startsWith("r:")) raw else local(raw)
                    at[key] = p.getAttributeValue(i)
                }
                val n = XN(local(p.name), at)
                if (stack.isEmpty()) root = n else stack.last().kids.add(n)
                stack.add(n)
            }
            XmlPullParser.END_TAG -> if (stack.isNotEmpty()) stack.removeAt(stack.size - 1)
            XmlPullParser.TEXT -> if (stack.isNotEmpty()) stack.last().text.append(p.text)
        }
        ev = p.next()
    }
    return root
}

class Rel(val id: String, val type: String, val target: String, val external: Boolean)

/** An OOXML zip package (pptx / docx). */
class Pkg(file: File) : java.io.Closeable {
    private val zip = ZipFile(file)
    private val xmlCache = HashMap<String, XN?>()

    fun has(path: String) = zip.getEntry(path) != null

    @Synchronized
    fun xml(path: String): XN? = xmlCache.getOrPut(path) {
        val e = zip.getEntry(path) ?: return@getOrPut null
        try { zip.getInputStream(e).use { parseXml(it) } } catch (ex: Exception) { null }
    }

    fun bytes(path: String): ByteArray? {
        val e = zip.getEntry(path) ?: return null
        return try { zip.getInputStream(e).use { it.readBytes() } } catch (ex: Exception) { null }
    }

    private val relCache = HashMap<String, Map<String, Rel>>()

    @Synchronized
    fun rels(part: String): Map<String, Rel> = relCache.getOrPut(part) {
        val dir = part.substringBeforeLast('/', "")
        val name = part.substringAfterLast('/')
        val rp = (if (dir.isEmpty()) "" else "$dir/") + "_rels/$name.rels"
        val root = xml(rp) ?: return@getOrPut emptyMap()
        val out = HashMap<String, Rel>()
        for (r in root.cs("Relationship")) {
            val id = r.a("Id") ?: continue
            val ext = r.a("TargetMode") == "External"
            val t = r.a("Target") ?: continue
            out[id] = Rel(id, r.a("Type") ?: "", if (ext) t else resolve(dir, t), ext)
        }
        out
    }

    private fun resolve(dir: String, t: String): String {
        if (t.startsWith("/")) return t.substring(1)
        val parts = ArrayList<String>()
        if (dir.isNotEmpty()) parts.addAll(dir.split('/'))
        for (s in t.split('/')) when (s) {
            "", "." -> {}
            ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.size - 1)
            else -> parts.add(s)
        }
        return parts.joinToString("/")
    }

    override fun close() { try { zip.close() } catch (e: Exception) {} }
}
