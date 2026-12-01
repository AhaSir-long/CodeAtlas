package io.github.ahasirlong.codeatlas;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.Base64;

public final class CodeAtlasCliChecks {

    private CodeAtlasCliChecks() {
    }

    /**
     * 对打包后的 CLI 执行小型 Maven 项目的验收用例。
     */
    public static void main(String[] args) throws Exception {
        Path jar = Path.of(args[0]).toAbsolutePath();
        List<String> checks = args.length == 1
                ? List.of("same-module", "route-matching", "refresh-read-only") : List.of(args[1]);
        for (String check : checks) {
            Path project = Files.createTempDirectory("codeatlas-cli-");
            try {
                Path packageDirectory = createMavenProject(project);
                switch (check) {
                    case "same-module" -> tracesSameModuleCall(jar, project, packageDirectory);
                    case "route-matching" -> matchesEachEntryForMethod(jar, project, packageDirectory);
                    case "refresh-read-only" -> refreshesWithoutChangingProject(jar, project, packageDirectory);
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
    private static String query(Path jar, Path project, String httpMethod, String route)
            throws IOException, InterruptedException {
        Path java = Path.of(System.getProperty("java.home"), "bin", "java");
        Process process = new ProcessBuilder(java.toString(), "-Dfile.encoding=UTF-8", "-jar",
                jar.toString(), project.toString(), httpMethod, route).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int exitCode = process.waitFor();
        if (exitCode != 0) {
            throw new AssertionError("CLI 退出码 " + exitCode + System.lineSeparator() + output);
        }
        return output;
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
}
