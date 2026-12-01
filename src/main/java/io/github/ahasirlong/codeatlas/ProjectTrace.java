package io.github.ahasirlong.codeatlas;

import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.LambdaExpressionTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.Tree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.Trees;

import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardLocation;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

final class ProjectTrace {

    private final Trees trees;
    private final Map<JavaFileObject, List<Long>> errorPositions;
    private final int maxDepth;

    private ProjectTrace(Trees trees, Map<JavaFileObject, List<Long>> errorPositions, int maxDepth) {
        this.trees = trees;
        this.errorPositions = errorPositions;
        this.maxDepth = maxDepth;
    }

    /**
     * 只读分析 Maven 项目及其模块，按深度上限输出匹配的接口入口及调用，未匹配时返回 false。
     */
    static boolean print(Path project, String httpMethod, String route, int maxDepth, PrintStream output)
            throws IOException {
        List<Path> sources = MavenSources.collect(project);
        if (sources.isEmpty()) {
            return false;
        }

        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            throw new IllegalArgumentException("请使用包含 Java 编译器的 JDK 运行 CodeAtlas。");
        }
        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        try (var files = compiler.getStandardFileManager(diagnostics, Locale.getDefault(), StandardCharsets.UTF_8)) {
            // 静态分析只读取显式提供的源码，且不执行目标项目的注解处理器。
            files.setLocationFromPaths(StandardLocation.CLASS_PATH, List.of());
            files.setLocationFromPaths(StandardLocation.SOURCE_PATH, List.of());
            var task = (JavacTask) compiler.getTask(null, files, diagnostics,
                    List.of("-proc:none", "-Xmaxerrs", Integer.toString(Integer.MAX_VALUE)), null,
                    files.getJavaFileObjectsFromPaths(sources));
            List<CompilationUnitTree> units = new ArrayList<>();
            task.parse().forEach(units::add);
            for (var diagnostic : diagnostics.getDiagnostics()) {
                if (diagnostic.getKind() == Diagnostic.Kind.ERROR) {
                    throw new IOException("无法解析源码 " + diagnostic);
                }
            }

            task.analyze();
            Map<JavaFileObject, List<Long>> errorPositions = new HashMap<>();
            for (var diagnostic : diagnostics.getDiagnostics()) {
                if (diagnostic.getCode().equals("compiler.err.duplicate.class")) {
                    throw new IOException("聚合项目存在重复类型，无法合并解析：" + diagnostic);
                }
                if (diagnostic.getKind() == Diagnostic.Kind.ERROR && diagnostic.getSource() != null) {
                    errorPositions.computeIfAbsent(diagnostic.getSource(), ignored -> new ArrayList<>())
                            .add(diagnostic.getPosition());
                }
            }
            var trace = new ProjectTrace(Trees.instance(task), errorPositions, maxDepth);
            return trace.printEntries(units, httpMethod, route, output);
        }
    }

    /**
     * 按源码顺序定位各个命中的处理方法，并分别输出调用层级。
     */
    private boolean printEntries(List<CompilationUnitTree> units, String httpMethod, String route, PrintStream output) {
        List<TreePath> entries = new ArrayList<>();
        var scanner = new TreePathScanner<Void, Void>() {
            /**
             * 收集与查询条件匹配且有源码实现的接口入口。
             */
            @Override
            public Void visitMethod(MethodTree method, Void unused) {
                if (method.getBody() != null && SpringMvcRoutes.matches(getCurrentPath(), trees, httpMethod, route)) {
                    entries.add(getCurrentPath());
                }
                return super.visitMethod(method, unused);
            }
        };
        for (var unit : units) {
            scanner.scan(unit, null);
        }
        for (TreePath entry : entries) {
            output.printf("接口入口 %s  %s%n", methodName(entry), sourceLocation(entry));
            printCalls(entry, output);
        }
        return !entries.isEmpty();
    }

    /**
     * 沿已解析关系递进，在当前分支限制深度并避免重复展开循环中的方法。
     */
    private void printCalls(TreePath entry, PrintStream output) {
        Deque<Frame> frames = new ArrayDeque<>();
        Set<Tree> currentBranch = new HashSet<>();
        currentBranch.add(entry.getLeaf());
        frames.push(new Frame(entry, callsFrom(entry).iterator()));
        while (!frames.isEmpty()) {
            Frame frame = frames.peek();
            if (!frame.calls().hasNext()) {
                currentBranch.remove(frames.pop().method().getLeaf());
                continue;
            }
            Call call = frame.calls().next();
            int depth = frames.size();
            String indent = "  ".repeat(depth);
            if (depth > maxDepth) {
                output.printf("%s追踪停止 达到最大追踪深度 %d  调用处 %s%n", indent, maxDepth, call.location());
                continue;
            }
            TreePath target = call.target();
            boolean cycle = !currentBranch.add(target.getLeaf());
            output.printf("%s已解析关系 %s  %s  调用处 %s%s%n", indent, methodName(target),
                    sourceLocation(target), call.location(), cycle ? "  追踪停止 检测到循环" : "");
            if (!cycle) {
                frames.push(new Frame(target, callsFrom(target).iterator()));
            }
        }
    }

    /**
     * 查找方法体内能定位到本次聚合项目源码实现的直接调用。
     */
    private List<Call> callsFrom(TreePath caller) {
        List<Call> calls = new ArrayList<>();
        new TreePathScanner<Void, Void>() {
            /**
             * 从编译器取得实际匹配的方法声明，跳过证据不足的调用。
             */
            @Override
            public Void visitMethodInvocation(MethodInvocationTree invocation, Void unused) {
                TreePath callSite = getCurrentPath();
                Element symbol = trees.getElement(new TreePath(callSite, invocation.getMethodSelect()));
                if (symbol != null && symbol.getKind() == ElementKind.METHOD && !hasError(callSite)) {
                    TreePath target = trees.getPath(symbol);
                    if (target != null && target.getLeaf() instanceof MethodTree method && method.getBody() != null) {
                        calls.add(new Call(target, sourceLocation(callSite)));
                    }
                }
                return super.visitMethodInvocation(invocation, unused);
            }

            /**
             * 局部类的方法体具有独立的调用来源。
             */
            @Override
            public Void visitClass(ClassTree type, Void unused) {
                return null;
            }

            /**
             * Lambda 的方法体在回调执行时才产生调用。
             */
            @Override
            public Void visitLambdaExpression(LambdaExpressionTree lambda, Void unused) {
                return null;
            }
        }.scan(new TreePath(caller, ((MethodTree) caller.getLeaf()).getBody()), null);
        return calls;
    }

    /**
     * 检查调用表达式是否有编译器错误，避免把编译器恢复用的目标当作已解析关系。
     */
    private boolean hasError(TreePath site) {
        CompilationUnitTree unit = site.getCompilationUnit();
        long start = trees.getSourcePositions().getStartPosition(unit, site.getLeaf());
        long end = trees.getSourcePositions().getEndPosition(unit, site.getLeaf());
        return errorPositions.getOrDefault(unit.getSourceFile(), List.of()).stream()
                .anyMatch(position -> position >= start && position < end);
    }

    /**
     * 展示所属类型和方法签名，便于对应声明。
     */
    private String methodName(TreePath path) {
        Element method = trees.getElement(path);
        return method.getEnclosingElement() + "#" + method;
    }

    /**
     * 将语法树位置转换成可回查的文件路径和从 1 开始的行号。
     */
    private String sourceLocation(TreePath path) {
        CompilationUnitTree unit = path.getCompilationUnit();
        long position = trees.getSourcePositions().getStartPosition(unit, path.getLeaf());
        return Path.of(unit.getSourceFile().toUri()) + ":" + unit.getLineMap().getLineNumber(position);
    }

    private record Call(TreePath target, String location) {
    }

    private record Frame(TreePath method, Iterator<Call> calls) {
    }
}
