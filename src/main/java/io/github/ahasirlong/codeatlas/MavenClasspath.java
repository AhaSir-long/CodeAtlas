package io.github.ahasirlong.codeatlas;

import org.w3c.dom.Element;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

final class MavenClasspath {

    private static final Set<String> COMPILE_SCOPES = Set.of("", "compile", "provided");
    private static final Pattern GROUP = Pattern.compile("[A-Za-z0-9_-]+(?:\\.[A-Za-z0-9_-]+)*");
    private static final Pattern SEGMENT = Pattern.compile("[A-Za-z0-9_.+-]+");

    private MavenClasspath() {
    }

    /**
     * 从本机仓库收集 POM 明确声明的直接编译 JAR，聚合项目内的坐标使用当前源码。
     */
    static List<Path> collect(List<Element> projects) {
        Set<Artifact> reactor = new HashSet<>();
        for (Element project : projects) {
            Element properties = MavenSources.child(project, "properties");
            Element parent = MavenSources.child(project, "parent");
            String group = MavenSources.text(project, "groupId");
            String version = MavenSources.text(project, "version");
            reactor.add(new Artifact(resolve(group.isEmpty() ? MavenSources.text(parent, "groupId") : group,
                    properties), resolve(MavenSources.text(project, "artifactId"), properties),
                    resolve(version.isEmpty() ? MavenSources.text(parent, "version") : version, properties), ""));
        }

        Map<String, Set<Artifact>> dependencies = new LinkedHashMap<>();
        for (Element project : projects) {
            Element properties = MavenSources.child(project, "properties");
            for (Element dependency : MavenSources.children(MavenSources.child(project, "dependencies"), "dependency")) {
                String scope = resolve(MavenSources.text(dependency, "scope"), properties);
                String type = resolve(MavenSources.text(dependency, "type"), properties);
                if (!COMPILE_SCOPES.contains(scope) || !type.isEmpty() && !type.equals("jar")) {
                    continue;
                }
                Artifact artifact = new Artifact(resolve(MavenSources.text(dependency, "groupId"), properties),
                        resolve(MavenSources.text(dependency, "artifactId"), properties),
                        resolve(MavenSources.text(dependency, "version"), properties),
                        resolve(MavenSources.text(dependency, "classifier"), properties));
                if (artifact.hasConcreteCoordinates() && !reactor.contains(artifact)) {
                    dependencies.computeIfAbsent(artifact.key(), ignored -> new HashSet<>()).add(artifact);
                }
            }
        }

        String configuredRepository = System.getProperty("maven.repo.local");
        Path repository = configuredRepository == null || configuredRepository.isBlank()
                ? Path.of(System.getProperty("user.home"), ".m2", "repository") : Path.of(configuredRepository);
        List<Path> classpath = new ArrayList<>();
        for (Set<Artifact> versions : dependencies.values()) {
            // 本次分析共享一个编译类路径，跨模块版本冲突时无法选择可信目标。
            if (versions.size() == 1) {
                Path jar = versions.iterator().next().jarIn(repository);
                if (Files.isRegularFile(jar)) {
                    classpath.add(jar);
                }
            }
        }
        return classpath;
    }

    /**
     * 解析当前 POM 中以完整属性表达式引用的值，保留无法解析的表达式供坐标校验。
     */
    private static String resolve(String value, Element properties) {
        Set<String> seen = new HashSet<>();
        while (value.startsWith("${") && value.endsWith("}") && seen.add(value)) {
            String property = MavenSources.text(properties, value.substring(2, value.length() - 1));
            if (property.isEmpty()) {
                break;
            }
            value = property;
        }
        return value;
    }

    /**
     * 校验坐标只构成一个仓库目录段，排除目录回退与不确定的版本范围。
     */
    private static boolean isSegment(String part) {
        return SEGMENT.matcher(part).matches() && !part.equals(".") && !part.equals("..");
    }

    private record Artifact(String group, String name, String version, String classifier) {

        String key() {
            return group + ":" + name + ":" + classifier;
        }

        /**
         * 判断是否可以按明确的 Maven 坐标定位一个本地 JAR。
         */
        boolean hasConcreteCoordinates() {
            return GROUP.matcher(group).matches() && isSegment(name) && isSegment(version)
                    && (classifier.isEmpty() || isSegment(classifier));
        }

        /**
         * 按 Maven 仓库布局生成本地 JAR 路径。
         */
        Path jarIn(Path repository) {
            String suffix = classifier.isEmpty() ? "" : "-" + classifier;
            return repository.resolve(group.replace('.', '/')).resolve(name).resolve(version)
                    .resolve(name + "-" + version + suffix + ".jar");
        }
    }
}
