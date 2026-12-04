package dev.httpclientij.core

import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.google.gson.stream.JsonWriter
import java.io.StringReader
import java.io.StringWriter
import java.util.Locale
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Node
import org.w3c.dom.NodeList
import org.xml.sax.ErrorHandler
import org.xml.sax.InputSource
import org.xml.sax.SAXParseException

sealed interface HttpBodyFormatResult {
    data class Formatted(val startOffset: Int, val endOffset: Int, val body: String) : HttpBodyFormatResult
    data class Failure(val message: String) : HttpBodyFormatResult
}

object HttpRequestBodyFormatter {
    fun formatAt(source: String, offset: Int): HttpBodyFormatResult {
        val request = (HttpRequestParser.parseAt(source, offset) as? RequestParseResult.Success)?.request
            ?: return HttpBodyFormatResult.Failure("Place the caret inside a request body with a supported Content-Type.")
        val bodyStart = request.bodyStartOffset
            ?: return HttpBodyFormatResult.Failure("This request has no body to format.")
        if (request.body.isNullOrEmpty() || offset < bodyStart || offset > request.sourceEnd) {
            return HttpBodyFormatResult.Failure("Place the caret inside a request body with a supported Content-Type.")
        }
        return formatRequest(source, request)
    }

    fun formatAll(
        source: String,
        rangeStart: Int = 0,
        rangeEnd: Int = source.length,
        indentUnit: String = "  "
    ): List<HttpBodyFormatResult.Formatted> = HttpRequestParser.parseAll(source).mapNotNull { result ->
        val request = (result as? RequestParseResult.Success)?.request ?: return@mapNotNull null
        val bodyStart = request.bodyStartOffset ?: return@mapNotNull null
        if (request.body.isNullOrEmpty() || bodyStart < rangeStart || request.sourceEnd > rangeEnd) return@mapNotNull null
        formatRequest(source, request, indentUnit) as? HttpBodyFormatResult.Formatted
    }

    private fun formatRequest(source: String, request: HttpRequest, indentUnit: String = "  "): HttpBodyFormatResult {
        val bodyStart = request.bodyStartOffset
            ?: return HttpBodyFormatResult.Failure("This request has no body to format.")
        if (request.body.isNullOrEmpty()) return HttpBodyFormatResult.Failure("This request has no body to format.")
        val contentType = request.headers.lastOrNull { it.name.equals("Content-Type", ignoreCase = true) }
            ?.value
            ?.substringBefore(';')
            ?.trim()
            ?.lowercase(Locale.ROOT)
        val isJson = contentType == "application/json" || contentType?.endsWith("+json") == true
        val isXml = contentType == "application/xml" || contentType == "text/xml" || contentType?.endsWith("+xml") == true
        if (!isJson && !isXml) {
            return HttpBodyFormatResult.Failure("No request body formatter is available for this Content-Type.")
        }
        val body = source.substring(bodyStart, request.sourceEnd)
        val pretty = try {
            if (isJson) prettyPrintJson(body, indentUnit) else prettyPrintXml(body, indentUnit)
        } catch (_: Exception) {
            val formatName = if (isJson) "JSON" else "XML"
            return HttpBodyFormatResult.Failure("The request body is not valid $formatName; it was left unchanged.")
        }
        val newline = when {
            "\r\n" in body -> "\r\n"
            '\r' in body -> "\r"
            else -> "\n"
        }
        val trailingBreaks = body.takeLastWhile { it == '\r' || it == '\n' }
        val trailingBreakCount = Regex("\\r\\n|\\r|\\n").findAll(trailingBreaks).count()
        val formatted = pretty.replace("\n", newline) + newline.repeat(trailingBreakCount)
        return HttpBodyFormatResult.Formatted(bodyStart, request.sourceEnd, formatted)
    }

    private fun prettyPrintXml(source: String, indentUnit: String): String {
        val builderFactory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            isCoalescing = false
            isIgnoringComments = false
            isExpandEntityReferences = false
            isXIncludeAware = false
            setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
            setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "")
            setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "")
            setFeature("http://xml.org/sax/features/external-general-entities", false)
            setFeature("http://xml.org/sax/features/external-parameter-entities", false)
            setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
        }
        val builder = builderFactory.newDocumentBuilder().apply {
            setErrorHandler(object : ErrorHandler {
                override fun warning(exception: SAXParseException) = throw exception
                override fun error(exception: SAXParseException) = throw exception
                override fun fatalError(exception: SAXParseException) = throw exception
            })
        }
        val document = builder.parse(InputSource(StringReader(source)))
        val serialized = buildString {
            val children = document.childNodes
            for (index in 0 until children.length) {
                val child = children.item(index)
                if (child.nodeType == Node.TEXT_NODE && child.nodeValue.isNullOrBlank()) continue
                if (isNotEmpty()) append('\n')
                append(serializeXmlNode(child, 0, indentUnit, false, false))
            }
        }
        val declaration = Regex("^\\uFEFF?\\s*(<\\?xml\\s+[^?]*\\?>)").find(source)?.groupValues?.get(1)
        return if (declaration == null) serialized else "$declaration\n$serialized"
    }

    private fun serializeXmlNode(
        node: Node,
        depth: Int,
        indentUnit: String,
        inheritedXmlSpacePreserve: Boolean,
        forceInline: Boolean
    ): String = when (node.nodeType) {
        Node.ELEMENT_NODE -> serializeXmlElement(node, depth, indentUnit, inheritedXmlSpacePreserve, forceInline)
        Node.TEXT_NODE -> escapeXmlText(node.nodeValue.orEmpty())
        Node.CDATA_SECTION_NODE -> "<![CDATA[${node.nodeValue.orEmpty()}]]>"
        Node.COMMENT_NODE -> "<!--${node.nodeValue.orEmpty()}-->"
        Node.PROCESSING_INSTRUCTION_NODE -> "<?${node.nodeName}${node.nodeValue?.takeIf(String::isNotBlank)?.let { " $it" }.orEmpty()}?>"
        Node.DOCUMENT_TYPE_NODE -> serializeXmlDoctype(node)
        Node.ENTITY_REFERENCE_NODE -> "&${node.nodeName};"
        else -> serializeXmlChildren(node.childNodes, depth, indentUnit, inheritedXmlSpacePreserve, forceInline)
    }

    private fun serializeXmlElement(
        element: Node,
        depth: Int,
        indentUnit: String,
        inheritedXmlSpacePreserve: Boolean,
        forceInline: Boolean
    ): String {
        val children = element.childNodes
        val localXmlSpace = element.attributes?.getNamedItemNS(XMLConstants.XML_NS_URI, "space")?.nodeValue
        val xmlSpacePreserve = when (localXmlSpace) {
            "preserve" -> true
            "default" -> false
            else -> inheritedXmlSpacePreserve
        }
        val hasElementChildren = (0 until children.length).any { children.item(it).nodeType == Node.ELEMENT_NODE }
        val hasMixedContent = hasElementChildren && (0 until children.length).any { index ->
            val child = children.item(index)
            when (child.nodeType) {
                Node.TEXT_NODE -> !child.nodeValue.isNullOrBlank() || (child.nodeValue.isNotEmpty() && '\r' !in child.nodeValue && '\n' !in child.nodeValue)
                Node.CDATA_SECTION_NODE -> true
                else -> false
            }
        }
        val inline = forceInline || xmlSpacePreserve || hasMixedContent
        val output = StringBuilder().append('<').append(element.nodeName)
        val attributes = element.attributes
        for (index in 0 until (attributes?.length ?: 0)) {
            val attribute = attributes!!.item(index)
            output.append(' ').append(attribute.nodeName).append("=\"")
                .append(escapeXmlAttribute(attribute.nodeValue.orEmpty())).append('"')
        }
        if (children.length == 0) return output.append("/>").toString()
        output.append('>')
        if (!inline && hasElementChildren) {
            val formattedChildren = buildList {
                for (index in 0 until children.length) {
                    val child = children.item(index)
                    if (child.nodeType == Node.TEXT_NODE && child.nodeValue.isNullOrBlank()) continue
                    add(indentUnit.repeat(depth + 1) + serializeXmlNode(child, depth + 1, indentUnit, xmlSpacePreserve, false))
                }
            }
            output.append('\n').append(formattedChildren.joinToString("\n"))
                .append('\n').append(indentUnit.repeat(depth))
        } else {
            output.append(serializeXmlChildren(children, depth + 1, indentUnit, xmlSpacePreserve, inline))
        }
        return output.append("</").append(element.nodeName).append('>').toString()
    }

    private fun serializeXmlChildren(
        children: NodeList,
        depth: Int,
        indentUnit: String,
        xmlSpacePreserve: Boolean,
        forceInline: Boolean
    ): String = buildString {
        for (index in 0 until children.length) {
            append(serializeXmlNode(children.item(index), depth, indentUnit, xmlSpacePreserve, forceInline))
        }
    }

    private fun serializeXmlDoctype(node: Node): String {
        val type = node as org.w3c.dom.DocumentType
        val output = StringBuilder("<!DOCTYPE ").append(type.name)
        when {
            type.publicId != null -> output.append(" PUBLIC \"").append(escapeXmlAttribute(type.publicId)).append("\" \"")
                .append(escapeXmlAttribute(type.systemId.orEmpty())).append('"')
            type.systemId != null -> output.append(" SYSTEM \"").append(escapeXmlAttribute(type.systemId)).append('"')
        }
        type.internalSubset?.takeIf(String::isNotEmpty)?.let { output.append(" [").append(it).append(']') }
        return output.append('>').toString()
    }

    private fun escapeXmlText(value: String): String = value.replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace("]]>", "]]&gt;")
        .replace("\r", "&#13;")

    private fun escapeXmlAttribute(value: String): String = value.replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace("\"", "&quot;")
        .replace("\r", "&#13;")
        .replace("\n", "&#10;")
        .replace("\t", "&#9;")

    internal fun prettyPrintJson(source: String, indentUnit: String, maxOutputChars: Int = Int.MAX_VALUE): String {
        val reader = JsonReader(StringReader(source))
        val output = object : StringWriter() {
            override fun write(c: Int) {
                check(buffer.length < maxOutputChars)
                super.write(c)
            }

            override fun write(str: String) = write(str, 0, str.length)

            override fun write(str: String, off: Int, len: Int) {
                check(len <= maxOutputChars - buffer.length)
                super.write(str, off, len)
            }

            override fun write(cbuf: CharArray, off: Int, len: Int) {
                check(len <= maxOutputChars - buffer.length)
                super.write(cbuf, off, len)
            }
        }
        val writer = JsonWriter(output).apply {
            setIndent(indentUnit)
            setSerializeNulls(true)
            setHtmlSafe(false)
        }
        copyJsonValue(reader, writer)
        if (reader.peek() != JsonToken.END_DOCUMENT) throw IllegalArgumentException()
        writer.close()
        return output.toString()
    }

    private fun copyJsonValue(reader: JsonReader, writer: JsonWriter) {
        when (reader.peek()) {
            JsonToken.BEGIN_ARRAY -> {
                reader.beginArray()
                writer.beginArray()
                while (reader.hasNext()) copyJsonValue(reader, writer)
                reader.endArray()
                writer.endArray()
            }
            JsonToken.BEGIN_OBJECT -> {
                reader.beginObject()
                writer.beginObject()
                while (reader.hasNext()) {
                    writer.name(reader.nextName())
                    copyJsonValue(reader, writer)
                }
                reader.endObject()
                writer.endObject()
            }
            JsonToken.STRING -> writer.value(reader.nextString())
            JsonToken.NUMBER -> writer.jsonValue(reader.nextString())
            JsonToken.BOOLEAN -> writer.value(reader.nextBoolean())
            JsonToken.NULL -> {
                reader.nextNull()
                writer.nullValue()
            }
            else -> throw IllegalArgumentException()
        }
    }
}
