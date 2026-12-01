package io.github.ahasirlong.codeatlas;

import javax.tools.ToolProvider;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.Base64;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

public final class CodeAtlasCliChecks {

    private CodeAtlasCliChecks() {
    }

    /**
     * 对打包后的 CLI 执行小型 Maven 项目的验收用例。
     */
    public static void main(String[] args) throws Exception {
        Path jar = Path.of(args[0]).toAbsolutePath();
        List<String> checks = args.length == 1
                ? List.of("same-module", "route-matching", "refresh-read-only", "cross-module", "module-errors",
                        "conflicting-types", "depth-limit", "cycle-stop", "dependency-boundaries")
                : List.of(args[1]);
        for (String check : checks) {
            Path project = Files.createTempDirectory("codeatlas-cli-");
            try {
                Path packageDirectory = createMavenProject(project);
                switch (check) {
                    case "same-module" -> tracesSameModuleCall(jar, project, packageDirectory);
                    case "route-matching" -> matchesEachEntryForMethod(jar, project, packageDirectory);
                    case "refresh-read-only" -> refreshesWithoutChangingProject(jar, project, packageDirectory);
                    case "cross-module" -> tracesAcrossModules(jar, project);
                    case "module-errors" -> rejectsInvalidModules(jar, project);
                    case "conflicting-types" -> rejectsConflictingTypes(jar, project);
                    case "depth-limit" -> stopsAtDepthLimit(jar, project, packageDirectory);
                    case "cycle-stop" -> stopsAtCycle(jar, project, packageDirectory);
                    case "dependency-boundaries" -> reportsDependencyBoundaries(jar, project, packageDirectory);
                    default -> throw new IllegalArgumentException("未知验收用例 " + check);
                }
                System.out.println("PASS " + check);
            } finally {
                try (var paths = Files.walk(project)) {
                    for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                        Files.delete(path);
                    }
                }
            }
        }
    }

    /**
     * 用隔离的本机仓库验收外部终点、缺失依赖断点以及同一入口的其他分支。
     */
    private static void reportsDependencyBoundaries(Path jar, Path project, Path packageDirectory) throws Exception {
        Files.writeString(project.resolve("pom.xml"), """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                    <modelVersion>4.0.0</modelVersion>
                    <groupId>sample</groupId><artifactId>patients</artifactId><version>1.0</version>
                    <properties><library.version>1.0</library.version></properties>
                    <dependencies>
                        <dependency>
                            <groupId>fixture.external</groupId><artifactId>library</artifactId>
                            <version>${library.version}</version><scope>provided</scope>
                        </dependency>
                        <dependency>
                            <groupId>fixture.missing</groupId><artifactId>missing-api</artifactId><version>1.0</version>
                        </dependency>
                    </dependencies>
                </project>
                """);
        writeLocalLibrary(project);
        Path controller = packageDirectory.resolve("DependencyController.java");
        Files.writeString(controller, """
                package sample;
                import fixture.external.Library;
                import fixture.missing.MissingApi;
                import org.springframework.web.bind.annotation.RestController;
                import org.springframework.web.bind.annotation.GetMapping;
                @RestController
                class DependencyController {
                    private final Library library = new Library();
                    private MissingApi unavailable;
                    @GetMapping("/dependencies")
                    String entry(String id) {
                        return library.render(id)
                                + unavailable.read(id)
                                + local();
                    }
                    String local() { return "local"; }
                    @GetMapping("/bad-method")
                    String wrong(String id) { return library.unknown(id); }
                    @GetMapping("/missing-argument")
                    String wrongArgument() { return overloaded(unavailable); }
                    String overloaded(String id) { return id; }
                    String overloaded(Integer id) { return "number"; }
                    @GetMapping("/missing-class-file")
                    Object linked() { return library.readDependent(); }
                    private MissingApi[] unavailableArray;
                    @GetMapping("/missing-array")
                    String arrayArgument() { return overloadedArray(unavailableArray); }
                    String overloadedArray(String[] id) { return "string"; }
                    String overloadedArray(Integer[] id) { return "number"; }
                    private java.util.List<MissingApi> unavailableList;
                    @GetMapping("/missing-list")
                    String listArgument() { return overloadedList(unavailableList); }
                    String overloadedList(java.util.List<String> id) { return "string"; }
                    String overloadedList(java.util.Collection<Integer> id) { return "number"; }
                    @GetMapping("/hidden-literal")
                    String hiddenLiteral() { return "fixture-private-value".substring(1).unknown(); }
                }
                """);
        Path staticController = packageDirectory.resolve("StaticController.java");
        Files.writeString(staticController, """
                package sample;
                import static fixture.missing.TextApi.format;
                import org.springframework.web.bind.annotation.RestController;
                import org.springframework.web.bind.annotation.GetMapping;
                @RestController
                class StaticController {
                    @GetMapping("/missing-static-import")
                    String entry(String id) { return format(id); }
                }
                """);

        Map<String, String> before = snapshot(project);
        String output = query(jar, project, "GET", "/dependencies");
        requireLine(output, "  外部依赖终点", "fixture.external.Library#render(java.lang.String)",
                "调用处 " + controller + ":12  追踪停止 目标位于外部依赖");
        requireLine(output, "  分析断点", "unavailable.read",
                "调用处 " + controller + ":13  追踪停止 缺失依赖类型 fixture.missing.MissingApi");
        requireLine(output, "  已解析关系", "DependencyController#local()", controller + ":16");

        String wrong = query(jar, project, "GET", "/bad-method");
        requireLine(wrong, "  分析断点", "library.unknown",
                "调用处 " + controller + ":18  追踪停止 无法解析调用目标");
        String wrongArgument = query(jar, project, "GET", "/missing-argument");
        requireLine(wrongArgument, "  分析断点", "overloaded",
                "调用处 " + controller + ":20  追踪停止 缺失依赖类型 fixture.missing.MissingApi");
        if (wrongArgument.contains("#overloaded(")) {
            throw new AssertionError("缺失参数类型被错误地用于选择重载" + System.lineSeparator() + wrongArgument);
        }
        String missingClass = query(jar, project, "GET", "/missing-class-file");
        requireLine(missingClass, "  分析断点", "library.readDependent",
                "调用处 " + controller + ":24  追踪停止 缺失依赖类型 fixture.linked.LinkedValue");
        String missingImport = query(jar, project, "GET", "/missing-static-import");
        requireLine(missingImport, "  分析断点", "format",
                "调用处 " + staticController + ":8  追踪停止 缺失依赖类型 fixture.missing.TextApi");
        String array = query(jar, project, "GET", "/missing-array");
        requireLine(array, "  分析断点", "overloadedArray",
                "调用处 " + controller + ":27  追踪停止 缺失依赖类型 fixture.missing.MissingApi");
        String list = query(jar, project, "GET", "/missing-list");
        requireLine(list, "  分析断点", "overloadedList",
                "调用处 " + controller + ":32  追踪停止 缺失依赖类型 fixture.missing.MissingApi");
        if (array.contains("#overloadedArray(") || list.contains("#overloadedList(")) {
            throw new AssertionError("复合类型缺失被错误地用于选择重载" + System.lineSeparator() + array + list);
        }
        String hiddenLiteral = query(jar, project, "GET", "/hidden-literal");
        requireLine(hiddenLiteral, "  分析断点", "unknown", "调用处 " + controller + ":36");
        requireLine(hiddenLiteral, "  外部依赖终点", "java.lang.String#substring(int)", controller + ":36");
        if (hiddenLiteral.contains("fixture-private-value")) {
            throw new AssertionError("分析断点输出了接收表达式中的字面量");
        }
        if (!before.equals(snapshot(project))) {
            throw new AssertionError("依赖分析修改了目标项目或本机仓库内容");
        }
    }

    /**
     * 在临时 Maven 仓库中生成一个可供编译器解析签名的依赖 JAR。
     */
    private static void writeLocalLibrary(Path project) throws IOException {
        Path build = Files.createDirectories(project.resolve("fixture-build"));
        Path source = build.resolve("Library.java");
        Files.writeString(source, """
                package fixture.external;
                public class Library {
                    public String render(String value) { return value; }
                    public fixture.linked.LinkedValue readDependent() { return null; }
                }
                """);
        Path linked = build.resolve("LinkedValue.java");
        Files.writeString(linked, "package fixture.linked; public class LinkedValue {}\n");
        int exitCode = ToolProvider.getSystemJavaCompiler().run(null, null, null, "-proc:none",
                "-d", build.toString(), source.toString(), linked.toString());
        if (exitCode != 0) {
            throw new AssertionError("依赖样例编译失败，退出码 " + exitCode);
        }
        Path artifact = Files.createDirectories(project.resolve("fixture-repository/fixture/external/library/1.0"));
        try (var output = new JarOutputStream(Files.newOutputStream(artifact.resolve("library-1.0.jar")))) {
            String classEntry = "fixture/external/Library.class";
            output.putNextEntry(new JarEntry(classEntry));
            Files.copy(build.resolve(classEntry), output);
            output.closeEntry();
        }
    }

    /**
     * 校验深度按分支计算，并以超出上限的调用处作为停止位置。
     */
    private static void stopsAtDepthLimit(Path jar, Path project, Path packageDirectory) throws Exception {
        Path controller = packageDirectory.resolve("DepthController.java");
        Files.writeString(controller, """
                package sample;
                import org.springframework.web.bind.annotation.RestController;
                import org.springframework.web.bind.annotation.GetMapping;
                @RestController
                class DepthController {
                    @GetMapping("/depth")
                    String entry() {
                        return branch()
                                + leaf();
                    }
                    String branch() {
                        return leaf();
                    }
                    String leaf() { return "leaf"; }
                }
                """);

        String limited = query(jar, project, "GET", "/depth", "--max-depth", "1");
        requireEntryCount(limited, 1);
        requireLine(limited, "  已解析关系", "DepthController#branch()", controller + ":11");
        requireLine(limited, "    追踪停止", "达到最大追踪深度 1", "调用处 " + controller + ":12");
        requireLine(limited, "  已解析关系", "DepthController#leaf()", "调用处 " + controller + ":9");
        if (limited.contains("    已解析关系")) {
            throw new AssertionError("上限后的调用被展开" + System.lineSeparator() + limited);
        }

        String exact = query(jar, project, "GET", "/depth", "--max-depth", "2");
        requireLine(exact, "    已解析关系", "DepthController#leaf()", "调用处 " + controller + ":12");
        if (exact.contains("追踪停止")) {
            throw new AssertionError("自然结束的分支被标成停止" + System.lineSeparator() + exact);
        }

        String entryOnly = query(jar, project, "GET", "/depth", "--max-depth", "0");
        requireEntryCount(entryOnly, 1);
        requireLine(entryOnly, "  追踪停止", "达到最大追踪深度 0", "调用处 " + controller + ":8");
        if (entryOnly.contains("已解析关系")) {
            throw new AssertionError("零深度应只展示入口和停止位置" + System.lineSeparator() + entryOnly);
        }

        for (String value : List.of("-1", "abc", "2147483648")) {
            CommandResult invalid = invoke(jar, project, "GET", "/depth", "--max-depth", value);
            if (invalid.exitCode() == 0 || !invalid.output().contains("--max-depth")
                    || !invalid.output().contains("整数")) {
                throw new AssertionError("无效深度参数应明确失败 " + invalid);
            }
        }
    }

    /**
     * 循环回边应标明原因，循环之外的同级和外层分支仍能显示。
     */
    private static void stopsAtCycle(Path jar, Path project, Path packageDirectory) throws Exception {
        Path controller = packageDirectory.resolve("CycleController.java");
        Files.writeString(controller, """
                package sample;
                import org.springframework.web.bind.annotation.RestController;
                import org.springframework.web.bind.annotation.GetMapping;
                @RestController
                class CycleController {
                    @GetMapping("/cycle")
                    String entry() { return first() + tail(); }
                    String first() {
                        return second() + tail();
                    }
                    String second() {
                        return first();
                    }
                    String tail() { return "tail"; }
                }
                """);

        String output = query(jar, project, "GET", "/cycle");
        requireEntryCount(output, 1);
        requireLine(output, "      已解析关系", "CycleController#first()",
                "调用处 " + controller + ":12  追踪停止 检测到循环");
        requireLine(output, "    已解析关系", "CycleController#tail()", "调用处 " + controller + ":9");
        requireLine(output, "  已解析关系", "CycleController#tail()", "调用处 " + controller + ":7");
        if (output.contains("        已解析关系")) {
            throw new AssertionError("循环回边被继续展开" + System.lineSeparator() + output);
        }

        String limited = query(jar, project, "GET", "/cycle", "--max-depth", "2");
        requireLine(limited, "      追踪停止", "达到最大追踪深度 2", "调用处 " + controller + ":12");
        requireLine(limited, "  已解析关系", "CycleController#tail()", "调用处 " + controller + ":7");
        if (limited.contains("检测到循环")) {
            throw new AssertionError("未展开的调用应显示深度上限" + System.lineSeparator() + limited);
        }
    }

    /**
     * 从聚合项目的入口跨两个业务模块追踪，核对同名重载的签名、层级和位置。
     */
    private static void tracesAcrossModules(Path jar, Path project) throws Exception {
        Files.writeString(project.resolve("pom.xml"), """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                    <modelVersion>4.0.0</modelVersion>
                    <groupId>sample</groupId><artifactId>parent</artifactId><version>1.0</version>
                    <packaging>pom</packaging>
                    <modules><module>web</module><module>business</module></modules>
                </project>
                """);
        Path web = Files.createDirectories(project.resolve("web"));
        Path controller = createMavenModule(web, "web", "service").resolve("PatientController.java");
        Files.writeString(controller, """
                package sample;
                import org.springframework.web.bind.annotation.RestController;
                import org.springframework.web.bind.annotation.GetMapping;
                @RestController
                public class PatientController {
                    private final PatientService service = new PatientService();
                    @GetMapping("/patients/{id}")
                    public String find(String id) { return service.find(id); }
                }
                """);
        Path business = Files.createDirectories(project.resolve("business"));
        Files.writeString(business.resolve("pom.xml"), """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                    <modelVersion>4.0.0</modelVersion>
                    <groupId>sample</groupId><artifactId>business</artifactId><version>1.0</version>
                    <packaging>pom</packaging>
                    <modules><module>service</module><module>store/pom.xml</module></modules>
                </project>
                """);
        Path serviceModule = Files.createDirectories(business.resolve("service"));
        Path service = createMavenModule(serviceModule, "service", "store").resolve("PatientService.java");
        Files.writeString(service, """
                package sample;
                public class PatientService {
                    private final PatientStore store = new PatientStore();
                    public String find(int id) { return "wrong overload"; }
                    public String find(String id) { return store.load(id); }
                }
                """);
        Path storeModule = Files.createDirectories(business.resolve("store"));
        Path store = createMavenModule(storeModule, "store", null).resolve("PatientStore.java");
        Files.writeString(store, """
                package sample;
                public class PatientStore {
                    public String load(Object id) { return "wrong overload"; }
                    public String load(String id) { return id; }
                }
                """);
        Path unrelated = Files.createDirectories(project.resolve("unlisted/src/main/java/sample"));
        Files.writeString(unrelated.resolve("Broken.java"), "invalid Java must not be scanned");
        Map<String, String> before = snapshot(project);

        String output = query(jar, project, "GET", "/patients/{id}");
        requireEntryCount(output, 1);
        requireLine(output, "接口入口", "sample.PatientController#find(java.lang.String)", controller + ":7");
        requireLine(output, "  已解析关系", "sample.PatientService#find(java.lang.String)", service + ":5");
        requireLine(output, "    已解析关系", "sample.PatientStore#load(java.lang.String)", store + ":4");
        requireLine(output, "  已解析关系", "sample.PatientService#find(java.lang.String)", "调用处 " + controller + ":8");
        requireLine(output, "    已解析关系", "sample.PatientStore#load(java.lang.String)", "调用处 " + service + ":5");
        if (output.contains("#find(int)") || output.contains("#load(java.lang.Object)")) {
            throw new AssertionError("输出包含未匹配的重载方法" + System.lineSeparator() + output);
        }
        if (!before.equals(snapshot(project))) {
            throw new AssertionError("跨模块分析修改了目标项目内容");
        }
        String updatedController = Files.readString(controller).replace("service.find(id)", "service.find(1)");
        Files.writeString(controller, updatedController);
        Map<String, String> updated = snapshot(project);
        String numericOutput = query(jar, project, "GET", "/patients/{id}");
        requireLine(numericOutput, "  已解析关系", "sample.PatientService#find(int)", service + ":4");
        if (numericOutput.contains("PatientService#find(java.lang.String)")) {
            throw new AssertionError("整数参数错误地匹配到了字符串重载" + System.lineSeparator() + numericOutput);
        }
        if (!updated.equals(snapshot(project))) {
            throw new AssertionError("跨模块分析修改了目标项目内容");
        }

        Files.writeString(service, Files.readString(service).replace("int id", "Integer id"));
        Files.writeString(controller, updatedController.replace("service.find(1)", "service.find(null)"));
        String ambiguousOutput = query(jar, project, "GET", "/patients/{id}");
        requireEntryCount(ambiguousOutput, 1);
        if (ambiguousOutput.contains("PatientService#find(")) {
            throw new AssertionError("歧义调用被错误地标为已解析关系" + System.lineSeparator() + ambiguousOutput);
        }
    }

    /**
     * 聚合的两个模块包含同一个全限定类型名时，应明确提示无法合并解析。
     */
    private static void rejectsConflictingTypes(Path jar, Path project) throws Exception {
        Files.writeString(project.resolve("pom.xml"), """
                <project><modules><module>one</module><module>two</module></modules></project>
                """);
        for (String name : List.of("one", "two")) {
            Path module = Files.createDirectories(project.resolve(name));
            Path source = createMavenModule(module, name, null).resolve("Duplicate.java");
            Files.writeString(source, "package sample; public class Duplicate {}");
        }
        CommandResult result = invoke(jar, project, "GET", "/patients/{id}");
        if (result.exitCode() == 0 || !result.output().contains("重复类型")) {
            throw new AssertionError("全限定类型名冲突应明确失败 " + result);
        }
    }

    /**
     * 创建带实际模块坐标及可选内部依赖的 Maven 子模块。
     */
    private static Path createMavenModule(Path project, String artifactId, String dependency) throws IOException {
        String dependencyXml = dependency == null ? "" : """
                <dependencies><dependency>
                    <groupId>sample</groupId><artifactId>%s</artifactId><version>1.0</version>
                </dependency></dependencies>
                """.formatted(dependency);
        Files.writeString(project.resolve("pom.xml"), """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                    <modelVersion>4.0.0</modelVersion>
                    <groupId>sample</groupId><artifactId>%s</artifactId><version>1.0</version>
                    %s
                </project>
                """.formatted(artifactId, dependencyXml));
        return Files.createDirectories(project.resolve("src/main/java/sample"));
    }

    /**
     * 已声明模块缺失或 POM 包含外部实体时，CLI 应明确失败并保持目标项目内容只读。
     */
    private static void rejectsInvalidModules(Path jar, Path project) throws Exception {
        Files.writeString(project.resolve("pom.xml"), """
                <project><modules><module>missing-module</module></modules></project>
                """);
        Map<String, String> before = snapshot(project);
        CommandResult missing = invoke(jar, project, "GET", "/patients/{id}");
        if (missing.exitCode() == 0 || !missing.output().contains("missing-module")) {
            throw new AssertionError("已声明模块缺失应明确失败 " + missing);
        }
        if (!before.equals(snapshot(project))) {
            throw new AssertionError("导入失败修改了项目内容");
        }

        Path secret = project.resolve("local-entity.txt");
        Files.writeString(secret, "codeatlas-entity-must-not-be-read");
        Files.writeString(project.resolve("pom.xml"), """
                <!DOCTYPE project [<!ENTITY local SYSTEM "%s">]>
                <project><modules><module>&local;</module></modules></project>
                """.formatted(secret.toUri()));
        CommandResult entity = invoke(jar, project, "GET", "/patients/{id}");
        if (entity.exitCode() == 0 || !entity.output().contains("DOCTYPE")
                || entity.output().contains("codeatlas-entity-must-not-be-read")) {
            throw new AssertionError("POM 外部实体应在读取前被拒绝 " + entity);
        }
    }

    /**
     * 验证修改源码后的下一次查询，并逐文件核对每次扫描的只读约束。
     */
    private static void refreshesWithoutChangingProject(Path jar, Path project, Path packageDirectory)
            throws Exception {
        Path controller = packageDirectory.resolve("RefreshController.java");
        String source = """
                package sample;
                import org.springframework.web.bind.annotation.RestController;
                import org.springframework.web.bind.annotation.GetMapping;
                @RestController
                class RefreshController {
                    @GetMapping("/before")
                    String entry() { return before(); }
                    private String before() { return "old"; }
                }
                """;
        Files.writeString(controller, source);
        Files.write(project.resolve("unrelated.bin"), new byte[]{0, 1, 2, -1});
        Map<String, String> before = snapshot(project);
        String first = query(jar, project, "GET", "/before");
        requireLine(first, "  已解析关系", "sample.RefreshController#before()", controller + ":8");
        if (!before.equals(snapshot(project))) {
            throw new AssertionError("第一次扫描修改了目标项目内容");
        }

        Files.writeString(controller, source.replace("before", "after"));
        Map<String, String> updated = snapshot(project);
        String second = query(jar, project, "GET", "/after");
        requireLine(second, "  已解析关系", "sample.RefreshController#after()", controller + ":8");
        requireEntryCount(query(jar, project, "GET", "/before"), 0);
        if (!updated.equals(snapshot(project))) {
            throw new AssertionError("刷新查询修改了目标项目内容");
        }
    }

    /**
     * 记录目标项目的目录和文件内容，以发现分析产生的新增、删除和修改。
     */
    private static Map<String, String> snapshot(Path project) throws IOException {
        Map<String, String> contents = new TreeMap<>();
        try (var paths = Files.walk(project)) {
            for (Path path : paths.toList()) {
                contents.put(project.relativize(path).toString(), Files.isDirectory(path)
                        ? "directory" : Base64.getEncoder().encodeToString(Files.readAllBytes(path)));
            }
        }
        return contents;
    }

    /**
     * 准备独立的 Maven 样例目录，供 CLI 查询。
     */
    private static Path createMavenProject(Path project) throws IOException {
        Files.writeString(project.resolve("pom.xml"), """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                    <modelVersion>4.0.0</modelVersion>
                    <groupId>sample</groupId>
                    <artifactId>patients</artifactId>
                    <version>1.0</version>
                </project>
                """);
        return Files.createDirectories(project.resolve("src/main/java/sample"));
    }

    /**
     * 从组合后的路由模板定位入口和同模块业务方法，核对两处源码位置。
     */
    private static void tracesSameModuleCall(Path jar, Path project, Path packageDirectory) throws Exception {
        Path controller = packageDirectory.resolve("PatientController.java");
        Files.writeString(controller, """
                package sample;

                import org.springframework.web.bind.annotation.GetMapping;
                import org.springframework.web.bind.annotation.RequestMapping;
                import org.springframework.web.bind.annotation.RestController;

                @RestController
                @RequestMapping("/patients")
                class PatientController {
                    private final PatientService service = new PatientService();

                    @GetMapping("/{id}")
                    String find(String id) {
                        return service.find(id);
                    }
                }
                """);
        Path service = packageDirectory.resolve("PatientService.java");
        Files.writeString(service, """
                package sample;

                class PatientService {
                    String find(String id) {
                        return id;
                    }
                }
                """);

        String output = query(jar, project, "GET", "/patients/{id}");
        requireLine(output, "接口入口", "sample.PatientController#find(", controller + ":12");
        requireLine(output, "  已解析关系", "sample.PatientService#find(", service + ":4");
    }

    /**
     * 同一个模板命中两个处理方法时分别给出调用，并区分声明的 HTTP 方法。
     */
    private static void matchesEachEntryForMethod(Path jar, Path project, Path packageDirectory) throws Exception {
        Path controller = packageDirectory.resolve("PatientController.java");
        Files.writeString(controller, """
                package sample;

                import org.springframework.web.bind.annotation.*;
                import static org.springframework.web.bind.annotation.RequestMethod.POST;

                @RestController
                @RequestMapping(path = {"/patients", "/archived-patients"})
                class PatientController {
                    private static final String ID = "/{" + "id}";

                    @GetMapping(path = ID, params = "channel=web")
                    String find(String id) { return lookup(id); }

                    @GetMapping(value = {"/latest", "/{id}"}, params = "channel=app")
                    String findInApp(String id) { return refresh(id); }

                    @RequestMapping(path = "/{id}", method = {POST, RequestMethod.PUT})
                    String update(String id) { return refresh(id); }

                    private String lookup(String id) { return id; }
                    private String refresh(String id) { return id; }
                }
                """);

        String get = query(jar, project, "GET", "/archived-patients/{id}");
        requireLine(get, "接口入口", "sample.PatientController#find(", controller + ":11");
        requireLine(get, "接口入口", "sample.PatientController#findInApp(", controller + ":14");
        requireLine(get, "  已解析关系", "sample.PatientController#lookup(", controller + ":20");
        requireLine(get, "  已解析关系", "sample.PatientController#refresh(", controller + ":21");
        requireEntryCount(get, 2);

        for (String method : List.of("POST", "PUT")) {
            String update = query(jar, project, method, "/patients/{id}");
            requireLine(update, "接口入口", "sample.PatientController#update(", controller + ":17");
            requireEntryCount(update, 1);
        }
        requireEntryCount(query(jar, project, "GET", "/patients/42"), 0);
    }

    /**
     * 核对 CLI 返回的接口入口数量。
     */
    private static void requireEntryCount(String output, long expected) {
        long actual = output.lines().filter(line -> line.startsWith("接口入口 ")).count();
        if (actual != expected) {
            throw new AssertionError("预期接口入口 " + expected + " 个，实际 " + actual + " 个"
                    + System.lineSeparator() + output);
        }
    }

    /**
     * 通过正常的 JAR 入口执行一次查询并读取结果。
     */
    private static String query(Path jar, Path project, String httpMethod, String route, String... options)
            throws IOException, InterruptedException {
        CommandResult result = invoke(jar, project, httpMethod, route, options);
        if (result.exitCode() != 0) {
            throw new AssertionError("CLI 退出码 " + result.exitCode() + System.lineSeparator() + result.output());
        }
        return result.output();
    }

    /**
     * 从进程边界读取 CLI 输出和退出码，供成功与失败场景共同核对。
     */
    private static CommandResult invoke(Path jar, Path project, String httpMethod, String route, String... options)
            throws IOException, InterruptedException {
        Path java = Path.of(System.getProperty("java.home"), "bin", "java");
        var command = new ArrayList<>(List.of(java.toString(), "-Dfile.encoding=UTF-8",
                "-Dmaven.repo.local=" + project.resolve("fixture-repository"), "-jar",
                jar.toString(), project.toString(), httpMethod, route));
        command.addAll(List.of(options));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int exitCode = process.waitFor();
        return new CommandResult(exitCode, output);
    }

    /**
     * 核对同一输出行中的关系类型、方法和源码位置。
     */
    private static void requireLine(String output, String prefix, String method, String location) {
        if (output.lines().noneMatch(line -> line.startsWith(prefix)
                && line.contains(method) && line.contains(location))) {
            throw new AssertionError("找不到 " + prefix + " " + method + " " + location
                    + System.lineSeparator() + output);
        }
    }

    private record CommandResult(int exitCode, String output) {
    }
}
