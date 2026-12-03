package io.github.ahasirlong.codeatlas;

import javax.xml.XMLConstants;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class MapperXml {

    private static final Set<String> STATEMENTS = Set.of("select", "insert", "update", "delete");
    private final Map<String, List<Statement>> statements = new HashMap<>();

    /**
     * 索引聚合项目中的 Mapper XML，只读取语句标识和位置，不加载 DTD 或外部实体。
     */
    static MapperXml collect(List<Path> xmlFiles) throws IOException {
        var index = new MapperXml();
        var factory = XMLInputFactory.newFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        factory.setProperty(XMLInputFactory.IS_REPLACING_ENTITY_REFERENCES, false);
        factory.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        for (Path file : xmlFiles) {
            index.read(file, factory);
        }
        return index;
    }

    /**
     * 按 Mapper 全限定名和方法名精确匹配，保留重复语句供调用处报告歧义。
     */
    List<Statement> find(String namespace, String method) {
        return statements.getOrDefault(namespace + "#" + method, List.of());
    }

    /**
     * 仅索引 mapper 的直接语句子元素，跳过 sql 片段、动态 SQL 和其他 XML 配置。
     */
    private void read(Path file, XMLInputFactory factory) throws IOException {
        String source = Files.readString(file).replace("\r\n", "\n").replace('\r', '\n');
        if (source.startsWith("\uFEFF")) {
            source = source.substring(1);
        }
        String[] lines = source.split("\n", -1);
        try {
            var xml = factory.createXMLStreamReader(new StringReader(source));
            try {
                int depth = 0;
                String namespace = null;
                while (xml.hasNext()) {
                    int event = xml.next();
                    if (event == XMLStreamConstants.START_ELEMENT) {
                        depth++;
                        String name = xml.getLocalName();
                        if (depth == 1) {
                            if (!"mapper".equals(name) || !xml.getName().getNamespaceURI().isEmpty()) {
                                return;
                            }
                            namespace = xml.getAttributeValue(null, "namespace");
                        } else if (depth == 2 && namespace != null && STATEMENTS.contains(name)
                                && xml.getName().getNamespaceURI().isEmpty()) {
                            String id = xml.getAttributeValue(null, "id");
                            if (id != null && !id.isEmpty()) {
                                // MyBatis 允许 id 已携带当前 namespace；两种写法属于同一个语句。
                                if (id.startsWith(namespace + ".")) {
                                    id = id.substring(namespace.length() + 1);
                                }
                                int line = statementLine(lines, xml.getLocation().getLineNumber(),
                                        xml.getLocation().getColumnNumber());
                                statements.computeIfAbsent(namespace + "#" + id, ignored -> new ArrayList<>())
                                        .add(new Statement(file + ":" + line, xml.getAttributeValue(null, "databaseId")));
                            }
                        }
                    } else if (event == XMLStreamConstants.END_ELEMENT) {
                        depth--;
                    } else if (event == XMLStreamConstants.ENTITY_REFERENCE) {
                        throw new XMLStreamException("不支持 XML 实体引用", xml.getLocation());
                    }
                }
            } finally {
                xml.close();
            }
        } catch (XMLStreamException exception) {
            // 解析器的原始消息可能包含配置内容，只报告可回查的位置。
            int line = exception.getLocation() == null ? 1 : exception.getLocation().getLineNumber();
            throw new IOException("无法安全解析 XML：" + file + ":" + line, exception);
        }
    }

    /**
     * 解析器位置在起始标签末尾，向前定位左尖括号以支持跨行属性和准确的声明行号。
     */
    private static int statementLine(String[] lines, int endLine, int endColumn) {
        for (int line = endLine - 1; line >= 0; line--) {
            String text = line == endLine - 1 ? lines[line].substring(0, endColumn - 1) : lines[line];
            if (text.lastIndexOf('<') >= 0) {
                return line + 1;
            }
        }
        throw new IllegalStateException("XML 起始标签缺少位置");
    }

    record Statement(String location, String databaseId) {
    }
}
