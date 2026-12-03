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
     * 按 POM 顶层 modules 声明收集聚合项目的主源码、XML 资源与本机编译依赖。
     */
    static Project collect(Path project) throws IOException {
        var pending = new ArrayDeque<Path>();
        pending.add(project.resolve("pom.xml"));
        Set<Path> visited = new HashSet<>();
        Set<Path> sources = new HashSet<>();
        Set<Path> xmlFiles = new HashSet<>();
        List<Element> projects = new ArrayList<>();
        while (!pending.isEmpty()) {
            Path pom = pending.removeFirst();
            if (!Files.isRegularFile(pom)) {
                throw new IOException("找不到已声明的 Maven 项目 POM：" + pom);
            }
            pom = pom.toRealPath();
            if (!visited.add(pom)) {
                continue;
            }
            Element model = readPom(pom);
            projects.add(model);
            for (Element module : children(child(model, "modules"), "module")) {
                String path = module.getTextContent().trim();
                if (path.isEmpty() || path.contains("${")) {
                    throw new IOException("模块路径必须为明确的相对路径：" + pom + " 中的 " + path);
                }
                Path child = pom.getParent().resolve(path).normalize();
                pending.add(Files.isDirectory(child) ? child.resolve("pom.xml") : child);
            }
            Path sourceDirectory = pom.getParent().resolve("src/main/java");
            for (Path directory : List.of(sourceDirectory, pom.getParent().resolve("src/main/resources"))) {
                if (Files.isDirectory(directory)) {
                    try (var paths = Files.walk(directory)) {
                        for (Path path : paths.filter(Files::isRegularFile).toList()) {
                            if (directory.equals(sourceDirectory) && path.toString().endsWith(".java")) {
                                sources.add(path.toRealPath());
                            } else if (path.toString().endsWith(".xml")) {
                                xmlFiles.add(path.toRealPath());
                            }
                        }
                    }
                }
            }
        }
        return new Project(sources.stream().sorted().toList(), MavenClasspath.collect(projects),
                xmlFiles.stream().sorted().toList());
    }

    /**
     * 只读解析 POM，禁用外部 XML 资源，避免导入触发文件或网络实体加载。
     */
    private static Element readPom(Path pom) throws IOException {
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
            return root;
        } catch (ParserConfigurationException | SAXException exception) {
            throw new IOException("无法解析 POM " + pom + "：" + exception.getMessage(), exception);
        }
    }

    /**
     * 读取指定名称的直接子元素，避免将 Profile 或插件声明误当作项目配置。
     */
    static List<Element> children(Element parent, String name) {
        List<Element> matches = new ArrayList<>();
        if (parent != null) {
            for (var node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
                if (node instanceof Element element && name.equals(element.getLocalName())) {
                    matches.add(element);
                }
            }
        }
        return matches;
    }

    static Element child(Element parent, String name) {
        return children(parent, name).stream().findFirst().orElse(null);
    }

    static String text(Element parent, String name) {
        Element child = child(parent, name);
        return child == null ? "" : child.getTextContent().trim();
    }

    record Project(List<Path> sources, List<Path> classpath, List<Path> xmlFiles) {
    }
}
