package com.sprig.document.ooxml.sheet;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import java.io.InputStream;

/** 表格流式解析共用的 StAX 构造与属性读取；禁用 DTD 与外部实体，容器层已先行拒绝 DOCTYPE。 */
final class XmlSupport {

    private XmlSupport() {
    }

    static XMLStreamReader newReader(InputStream in) throws XMLStreamException {
        XMLInputFactory factory = XMLInputFactory.newInstance();
        setQuietly(factory, XMLInputFactory.SUPPORT_DTD, Boolean.FALSE);
        setQuietly(factory, XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, Boolean.FALSE);
        setQuietly(factory, XMLInputFactory.IS_COALESCING, Boolean.TRUE);
        return factory.createXMLStreamReader(in);
    }

    private static void setQuietly(XMLInputFactory factory, String property, Object value) {
        try {
            factory.setProperty(property, value);
        } catch (IllegalArgumentException ignored) {
            // 个别 StAX 实现不支持该属性；ContainerSecurity 已在容器层拒绝 DOCTYPE/外部实体。
        }
    }

    static String attr(XMLStreamReader reader, String localName) {
        for (int i = 0; i < reader.getAttributeCount(); i++) {
            if (localName.equals(reader.getAttributeLocalName(i))) {
                return reader.getAttributeValue(i);
            }
        }
        return null;
    }

    /** 读取 workbook.xml 中 sheet 的 r:id（兼容过渡/严格 OOXML 的 relationships 命名空间）。 */
    static String relId(XMLStreamReader reader) {
        for (int i = 0; i < reader.getAttributeCount(); i++) {
            if (!"id".equals(reader.getAttributeLocalName(i))) {
                continue;
            }
            String prefix = reader.getAttributePrefix(i);
            String namespace = reader.getAttributeNamespace(i);
            if ("r".equals(prefix) || (namespace != null && namespace.contains("relationships"))) {
                return reader.getAttributeValue(i);
            }
        }
        return null;
    }

    static void closeQuietly(XMLStreamReader reader) {
        if (reader == null) {
            return;
        }
        try {
            reader.close();
        } catch (XMLStreamException ignored) {
            // 只读关闭失败不覆盖主流程结果。
        }
    }
}
