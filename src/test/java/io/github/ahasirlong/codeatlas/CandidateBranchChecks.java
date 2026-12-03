package io.github.ahasirlong.codeatlas;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static io.github.ahasirlong.codeatlas.CodeAtlasCliChecks.createMavenModule;
import static io.github.ahasirlong.codeatlas.CodeAtlasCliChecks.query;
import static io.github.ahasirlong.codeatlas.CodeAtlasCliChecks.requireLine;
import static io.github.ahasirlong.codeatlas.CodeAtlasCliChecks.snapshot;

final class CandidateBranchChecks {

    private CandidateBranchChecks() {
    }

    /**
     * 通过 CLI 核对跨模块候选实现、泛型约束、继承的方法体及下游映射的候选前提。
     */
    static void run(Path jar, Path project) throws Exception {
        Files.writeString(project.resolve("pom.xml"), """
                <project><modules><module>web</module><module>store</module>
                    <module>first</module><module>second</module></modules></project>
                """);
        Path web = createMavenModule(Files.createDirectories(project.resolve("web")), "web", "store");
        Path store = createMavenModule(Files.createDirectories(project.resolve("store")), "store", null);
        Path first = createMavenModule(Files.createDirectories(project.resolve("first")), "first", "store");
        Path second = createMavenModule(Files.createDirectories(project.resolve("second")), "second", "store");
        Path controller = web.resolve("RouteController.java");
        Files.writeString(controller, """
                package sample;
                import org.springframework.web.bind.annotation.GetMapping;
                import org.springframework.web.bind.annotation.RestController;
                @RestController
                public class RouteController {
                    private RouteService<String> service;
                    @GetMapping("/routes/{id}")
                    public String find(String id) { return service.find(id); }
                }
                """);
        Path contract = store.resolve("RouteService.java");
        Files.writeString(contract, """
                package sample;
                public interface RouteService<T> {
                    String find(T id);
                }
                """);
        Path firstType = first.resolve("FirstRoute.java");
        Files.writeString(firstType, """
                package sample;
                public class FirstRoute implements RouteService<String> {
                    private FirstMapper mapper;
                    public String find(String id) { return mapper.load(id); }
                    public String find(int id) { return "wrong overload"; }
                }
                """);
        Path base = second.resolve("BaseRoute.java");
        Files.writeString(base, """
                package sample;
                public abstract class BaseRoute implements RouteService<String> {
                    private SecondMapper mapper;
                    public String find(String id) { return mapper.load(id); }
                }
                """);
        Path secondType = second.resolve("SecondRoute.java");
        Files.writeString(secondType, """
                package sample;
                public class SecondRoute extends BaseRoute {}
                """);
        Files.writeString(first.resolve("WrongRoute.java"), """
                package sample;
                public class WrongRoute implements RouteService<Integer> {
                    public String find(Integer id) { return "wrong generic receiver"; }
                }
                """);
        Files.writeString(first.resolve("UnrelatedRoute.java"), """
                package sample;
                public class UnrelatedRoute {
                    public String find(String id) { return "unrelated"; }
                }
                """);
        Path firstMapper = store.resolve("FirstMapper.java");
        Path secondMapper = store.resolve("SecondMapper.java");
        Files.writeString(firstMapper, """
                package sample;
                public interface FirstMapper {
                    String load(String id);
                }
                """);
        Files.writeString(secondMapper, """
                package sample;
                public interface SecondMapper {
                    String load(String id);
                }
                """);
        Path resources = Files.createDirectories(project.resolve("store/src/main/resources/mapper"));
        Path firstXml = resources.resolve("First.xml");
        Path secondXml = resources.resolve("Second.xml");
        Files.writeString(firstXml, """
                <mapper namespace="sample.FirstMapper">
                    <select id="load">SELECT 'first'</select>
                </mapper>
                """);
        Files.writeString(secondXml, """
                <mapper namespace="sample.SecondMapper">
                    <select id="load">SELECT 'second'</select>
                </mapper>
                """);
        Map<String, String> before = snapshot(project);
        String output = query(jar, project, "GET", "/routes/{id}");
        requireLine(output, "  候选关系", "sample.FirstRoute#find(java.lang.String)", firstType + ":4");
        requireLine(output, "  候选关系", "sample.BaseRoute#find(java.lang.String)", base + ":4");
        requireLine(output, "  候选关系", "实现类型 sample.FirstRoute", firstType + ":2");
        requireLine(output, "  候选关系", "实现类型 sample.SecondRoute", secondType + ":2");
        requireLine(output, "  候选关系", "调用处 " + controller + ":8", "接口声明 " + contract + ":3");
        requireLine(output, "    已解析关系", "sample.FirstMapper#load(java.lang.String)", firstMapper + ":3");
        requireLine(output, "    已解析关系", "sample.SecondMapper#load(java.lang.String)", secondMapper + ":3");
        requireLine(output, "    已解析关系", "sample.FirstMapper#load", "候选前提 sample.FirstRoute");
        requireLine(output, "    已解析关系", "sample.SecondMapper#load", "候选前提 sample.SecondRoute");
        requireLine(output, "      Mapper 映射", "候选前提 sample.FirstRoute", firstXml + ":2");
        requireLine(output, "      Mapper 映射", "候选前提 sample.SecondRoute", secondXml + ":2");
        if (output.contains("WrongRoute#") || output.contains("UnrelatedRoute#") || output.contains("#find(int)")) {
            throw new AssertionError("输出包含没有类型或签名证据的候选 " + output);
        }
        if (output.lines().filter(line -> line.startsWith("  候选关系")).count() != 2) {
            throw new AssertionError("预期两个具体实现候选 " + output);
        }
        if (!before.equals(snapshot(project))) {
            throw new AssertionError("候选分支查询修改了目标项目");
        }

        Files.writeString(firstType, """
                package sample;
                public class FirstRoute implements RouteService<String> {
                    private Helper helper;
                    public String find(String id) { return helper.load(id); }
                }
                """);
        Files.writeString(store.resolve("Helper.java"), """
                package sample;
                public interface Helper {
                    String load(String id);
                }
                """);
        Path helper = first.resolve("OnlyHelper.java");
        Files.writeString(helper, """
                package sample;
                public class OnlyHelper implements Helper {
                    private FirstMapper mapper;
                    private MissingApi missing;
                    public String load(String id) {
                        loop();
                        String value = mapper.load(id);
                        missing.query();
                        return value.trim();
                    }
                    private void loop() { loop(); }
                }
                """);
        Map<String, String> nestedBefore = snapshot(project);
        String nested = query(jar, project, "GET", "/routes/{id}");
        requireLine(nested, "    候选关系", "sample.OnlyHelper#load(java.lang.String)", helper + ":5");
        requirePremises(nested, "    候选关系", "sample.OnlyHelper#load", "sample.FirstRoute", "sample.OnlyHelper");
        requirePremises(nested, "        已解析关系", "检测到循环", "sample.FirstRoute", "sample.OnlyHelper");
        requirePremises(nested, "      已解析关系", "sample.FirstMapper#load", "sample.FirstRoute", "sample.OnlyHelper");
        requirePremises(nested, "        Mapper 映射", firstXml + ":2", "sample.FirstRoute", "sample.OnlyHelper");
        requirePremises(nested, "      分析断点", "missing.query", "sample.FirstRoute", "sample.OnlyHelper");
        requirePremises(nested, "      外部依赖终点", "java.lang.String#trim()", "sample.FirstRoute", "sample.OnlyHelper");
        requirePremises(nested, "      Mapper 映射", secondXml + ":2", "sample.SecondRoute");
        if (nested.lines().filter(line -> line.startsWith("    候选关系") && line.contains("OnlyHelper#load")).count() != 1) {
            throw new AssertionError("单一实现也应保留一个候选分支 " + nested);
        }
        String limited = query(jar, project, "GET", "/routes/{id}", "--max-depth", "2");
        requirePremises(limited, "      追踪停止", "达到最大追踪深度 2", "sample.FirstRoute", "sample.OnlyHelper");
        requirePremises(limited, "      Mapper 映射", secondXml + ":2", "sample.SecondRoute");
        if (limited.contains(firstXml + ":2") || limited.contains("检测到循环")) {
            throw new AssertionError("深度上限未限制候选后续分支 " + limited);
        }
        if (!nestedBefore.equals(snapshot(project))) {
            throw new AssertionError("嵌套候选或深度查询修改了目标项目");
        }

        Path defaultRoute = second.resolve("DefaultRoute.java");
        Files.writeString(defaultRoute, """
                package sample;
                public interface DefaultRoute extends RouteService<String> {
                    default String find(String id) { return id.trim(); }
                }
                """);
        Files.writeString(secondType, """
                package sample;
                public class SecondRoute implements DefaultRoute {}
                """);
        String inheritedDefault = query(jar, project, "GET", "/routes/{id}");
        requireLine(inheritedDefault, "  候选关系", "sample.DefaultRoute#find(java.lang.String)", defaultRoute + ":3");
        requireLine(inheritedDefault, "  候选关系", "实现类型 sample.SecondRoute", secondType + ":2");
        requirePremises(inheritedDefault, "    外部依赖终点", "java.lang.String#trim()", "sample.SecondRoute");

        Files.writeString(controller, Files.readString(controller).replace("RouteService<String>", "DefaultRoute"));
        Files.writeString(firstType, """
                package sample;
                public class FirstRoute implements DefaultRoute {
                    public String find(String id) { return DefaultRoute.super.find(id); }
                }
                """);
        Path thirdType = second.resolve("ThirdRoute.java");
        Files.writeString(thirdType, """
                package sample;
                public class ThirdRoute implements DefaultRoute {
                    public String find(String id) { return id.toUpperCase(java.util.Locale.ROOT); }
                }
                """);
        String directDefault = query(jar, project, "GET", "/routes/{id}");
        requireLine(directDefault, "  候选关系", "sample.FirstRoute#find(java.lang.String)", firstType + ":3");
        requireLine(directDefault, "  候选关系", "sample.DefaultRoute#find(java.lang.String)", "实现类型 sample.SecondRoute");
        requireLine(directDefault, "  候选关系", "sample.ThirdRoute#find(java.lang.String)", thirdType + ":3");
        requireLine(directDefault, "    已解析关系", "sample.DefaultRoute#find(java.lang.String)", "调用处 " + firstType + ":3");
        requirePremises(directDefault, "      外部依赖终点", "java.lang.String#trim()", "sample.FirstRoute");
        if (directDefault.lines().anyMatch(line -> line.startsWith("    候选关系"))) {
            throw new AssertionError("显式接口 super 调用应解析到默认方法本体 " + directDefault);
        }

        Files.writeString(defaultRoute, """
                package sample;
                public interface DefaultRoute extends RouteService<String> {
                    default String find(String id) { return helper(id); }
                    String helper(String id);
                }
                """);
        Files.writeString(firstType, """
                package sample;
                public class FirstRoute implements DefaultRoute {
                    public String find(String id) { return DefaultRoute.super.find(id); }
                    public String helper(String id) { return id; }
                }
                """);
        Files.writeString(secondType, """
                package sample;
                public class SecondRoute implements DefaultRoute {
                    public String helper(String id) { return id.trim(); }
                }
                """);
        Files.writeString(second.resolve("BaseHelperRoute.java"), """
                package sample;
                public abstract class BaseHelperRoute implements DefaultRoute {
                    public String find(String id) { return this.helper(id); }
                    public String helper(String id) { return id.strip(); }
                }
                """);
        Files.writeString(thirdType, """
                package sample;
                public class ThirdRoute extends BaseHelperRoute {
                    public String helper(String id) { return id.toUpperCase(java.util.Locale.ROOT); }
                }
                """);
        String sameReceiver = query(jar, project, "GET", "/routes/{id}");
        requirePremises(sameReceiver, "      已解析关系", "sample.FirstRoute#helper", "sample.FirstRoute");
        requirePremises(sameReceiver, "    已解析关系", "sample.SecondRoute#helper", "sample.SecondRoute");
        requirePremises(sameReceiver, "    已解析关系", "sample.ThirdRoute#helper", "sample.ThirdRoute");
        if (sameReceiver.lines().filter(line -> line.contains("#helper(")).count() != 3) {
            throw new AssertionError("同一接收者不应展开到其他实现 " + sameReceiver);
        }
    }

    /**
     * 核对同一结果行保留全部上游候选前提，避免后续已解析关系丢失其成立条件。
     */
    private static void requirePremises(String output, String prefix, String evidence, String... implementations) {
        boolean found = output.lines().anyMatch(line -> {
            if (!line.startsWith(prefix) || !line.contains(evidence)) {
                return false;
            }
            for (String implementation : implementations) {
                if (!line.contains("候选前提 " + implementation)) {
                    return false;
                }
            }
            return true;
        });
        if (!found) {
            throw new AssertionError("结果行缺少上游候选前提 " + evidence + System.lineSeparator() + output);
        }
    }
}
