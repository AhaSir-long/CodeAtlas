package io.github.ahasirlong.codeatlas;

import org.w3c.dom.Element;
import org.xml.sax.SAXException;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

final class MavenSources {

    private MavenSources() {
    }

    /**
     * 按 POM 顶层 modules 声明收集聚合项目的主源码，支持嵌套聚合与相对 POM 路径。
     */
    static List<Path> collect(Path project) throws IOException {
        var pending = new ArrayDeque<Path>();
        pending.add(project.resolve("pom.xml"));
        Set<Path> visited = new HashSet<>();
        Set<Path> sources = new HashSet<>();
        while (!pending.isEmpty()) {
            Path pom = pending.removeFirst();
            if (!Files.isRegularFile(pom)) {
                throw new IOException("找不到已声明的 Maven 项目 POM：" + pom);
            }
            pom = pom.toRealPath();
            if (!visited.add(pom)) {
                continue;
            }
            for (String module : modules(pom)) {
                Path child = pom.getParent().resolve(module).normalize();
                pending.add(Files.isDirectory(child) ? child.resolve("pom.xml") : child);
            }
            Path sourceDirectory = pom.getParent().resolve("src/main/java");
            if (Files.isDirectory(sourceDirectory)) {
                try (var paths = Files.walk(sourceDirectory)) {
                    for (Path path : paths.filter(path -> path.toString().endsWith(".java")
                            && Files.isRegularFile(path)).toList()) {
                        sources.add(path.toRealPath());
                    }
                }
            }
        }
        return sources.stream().sorted().toList();
    }

    /**
     * 只读解析直接声明的模块路径，禁用外部 XML 资源，避免导入触发文件或网络实体加载。
     */
    private static List<String> modules(Path pom) throws IOException {
        try {
            var factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            Element root = factory.newDocumentBuilder().parse(pom.toFile()).getDocumentElement();
            if (!"project".equals(root.getLocalName())) {
                throw new IOException("POM 根元素必须为 project：" + pom);
            }
            List<String> modules = new ArrayList<>();
            for (var child = root.getFirstChild(); child != null; child = child.getNextSibling()) {
                if (!"modules".equals(child.getLocalName())) {
                    continue;
                }
                for (var module = child.getFirstChild(); module != null; module = module.getNextSibling()) {
                    if ("module".equals(module.getLocalName())) {
                        String path = module.getTextContent().trim();
                        if (path.isEmpty() || path.contains("${")) {
                            throw new IOException("模块路径必须为明确的相对路径：" + pom + " 中的 " + path);
                        }
                        modules.add(path);
                    }
                }
            }
            return modules;
        } catch (ParserConfigurationException | SAXException exception) {
            throw new IOException("无法解析 POM " + pom + "：" + exception.getMessage(), exception);
        }
    }
}
