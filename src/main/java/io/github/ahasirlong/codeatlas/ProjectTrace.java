package io.github.ahasirlong.codeatlas;

import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.LambdaExpressionTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.ParameterizedTypeTree;
import com.sun.source.tree.Tree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.Trees;

import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.ArrayType;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.ExecutableType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.type.WildcardType;
import javax.lang.model.util.Types;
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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

final class ProjectTrace {

    private final Trees trees;
    private final Types types;
    private final Map<JavaFileObject, List<Long>> errorPositions;
    private final int maxDepth;
    private final MapperXml mapperXml;
    private final CandidateMethods candidates;

    private ProjectTrace(Trees trees, Types types, Map<JavaFileObject, List<Long>> errorPositions,
                         int maxDepth, MapperXml mapperXml, CandidateMethods candidates) {
        this.trees = trees;
        this.types = types;
        this.errorPositions = errorPositions;
        this.maxDepth = maxDepth;
        this.mapperXml = mapperXml;
        this.candidates = candidates;
    }

    /**
     * 只读分析 Maven 项目及其模块，按深度上限输出匹配的接口入口及调用，未匹配时返回 false。
     */
    static boolean print(Path project, String httpMethod, String route, int maxDepth,
                         List<Path> additionalClasspath, PrintStream output) throws IOException {
        long started = System.nanoTime();
        MavenSources.Project projectSources = MavenSources.collect(project);
        if (projectSources.sources().isEmpty()) {
            output.printf(Locale.ROOT, "耗时 扫描 %.3f ms  查询 0.000 ms%n", (System.nanoTime() - started) / 1_000_000.0);
            return false;
        }
        MapperXml mapperXml = MapperXml.collect(projectSources.xmlFiles());

        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            throw new IllegalArgumentException("请使用包含 Java 编译器的 JDK 运行 CodeAtlas。");
        }
        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        try (var files = compiler.getStandardFileManager(diagnostics, Locale.getDefault(), StandardCharsets.UTF_8)) {
            // 编译器只用源码和本机 JAR 解析符号，不执行目标项目的注解处理器。
            Set<Path> classpath = new LinkedHashSet<>(projectSources.classpath());
            classpath.addAll(additionalClasspath);
            files.setLocationFromPaths(StandardLocation.CLASS_PATH, classpath);
            files.setLocationFromPaths(StandardLocation.SOURCE_PATH, List.of());
            var task = (JavacTask) compiler.getTask(null, files, diagnostics,
                    List.of("-proc:none", "-Xmaxerrs", Integer.toString(Integer.MAX_VALUE)), null,
                    files.getJavaFileObjectsFromPaths(projectSources.sources()));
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
            Trees trees = Trees.instance(task);
            CandidateMethods candidates = CandidateMethods.collect(trees, task.getElements(), task.getTypes(), units);
            var trace = new ProjectTrace(trees, task.getTypes(), errorPositions, maxDepth, mapperXml, candidates);
            long scanned = System.nanoTime();
            boolean found = trace.printEntries(units, httpMethod, route, output);
            output.printf(Locale.ROOT, "耗时 扫描 %.3f ms  查询 %.3f ms%n",
                    (scanned - started) / 1_000_000.0, (System.nanoTime() - scanned) / 1_000_000.0);
            return found;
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
            output.printf("接口入口 %s  %s%n", methodName(trees.getElement(entry)), sourceLocation(entry));
            printCalls(entry, output);
        }
        return !entries.isEmpty();
    }

    /**
     * 沿关系递进并保留候选前提，在当前分支限制深度并避免重复展开循环中的方法。
     */
    private void printCalls(TreePath entry, PrintStream output) {
        Deque<Frame> frames = new ArrayDeque<>();
        Set<Tree> currentBranch = new HashSet<>();
        currentBranch.add(entry.getLeaf());
        frames.push(new Frame(entry, callsFrom(entry, null).iterator(), ""));
        while (!frames.isEmpty()) {
            Frame frame = frames.peek();
            if (!frame.calls().hasNext()) {
                currentBranch.remove(frames.pop().method().getLeaf());
                continue;
            }
            Call call = frame.calls().next();
            int depth = frames.size();
            String indent = "  ".repeat(depth);
            String premise = frame.premise() + (call.candidate() ? "  候选前提 " + call.receiver() : "");
            if (depth > maxDepth) {
                output.printf("%s追踪停止 达到最大追踪深度 %d  调用处 %s%s%n", indent, maxDepth, call.location(), frame.premise());
                continue;
            }
            TreePath target = call.target();
            if (target == null) {
                output.printf("%s%s  调用处 %s  追踪停止 %s%s%n", indent, call.label(), call.location(), call.stopReason(), premise);
                continue;
            }
            boolean cycle = !currentBranch.add(target.getLeaf());
            output.printf("%s%s  %s  调用处 %s%s%s%n", indent, call.label(),
                    sourceLocation(target), call.location(), cycle ? "  追踪停止 检测到循环" : "", premise);
            if (((MethodTree) target.getLeaf()).getBody() == null) {
                printMapper(target, indent + "  ", premise, output);
                currentBranch.remove(target.getLeaf());
            } else if (!cycle) {
                frames.push(new Frame(target, callsFrom(target, call.receiver()).iterator(), premise));
            }
        }
    }

    /**
     * 对无方法体的接口声明定位 XML；证据缺失或重复时明确停止，不推断运行时的 Mapper 配置。
     */
    private void printMapper(TreePath target, String indent, String premise, PrintStream output) {
        Element method = trees.getElement(target);
        List<MapperXml.Statement> matches = method.getEnclosingElement().getKind() == ElementKind.INTERFACE
                ? mapperXml.find(method.getEnclosingElement().toString(), method.getSimpleName().toString()) : List.of();
        if (matches.size() == 1 && matches.get(0).databaseId() == null) {
            output.printf("%sMapper 映射 %s  %s%s%n", indent, methodName(method), matches.get(0).location(), premise);
        } else {
            String reason = matches.isEmpty() ? "目标方法无源码实现，未找到明确 Mapper XML 映射"
                    : "Mapper XML 映射不唯一或需要 databaseId";
            output.printf("%s分析断点 %s  %s  追踪停止 %s%s%n", indent, methodName(method), sourceLocation(target), reason, premise);
            for (var statement : matches) {
                output.printf("%s  XML 声明 %s%s%n", indent, statement.location(), premise);
            }
        }
    }

    /**
     * 查找方法体中的直接调用。已知当前接收者的候选类型时，把它用于同一对象的后续调用。
     */
    private List<Call> callsFrom(TreePath caller, TypeElement receiver) {
        List<Call> calls = new ArrayList<>();
        new TreePathScanner<Void, Void>() {
            /**
             * 从编译器取得实际匹配的方法声明或停止追踪的证据。
             */
            @Override
            public Void visitMethodInvocation(MethodInvocationTree invocation, Void unused) {
                TreePath callSite = getCurrentPath();
                TreePath selection = new TreePath(callSite, invocation.getMethodSelect());
                Element symbol = trees.getElement(selection);
                if (symbol != null && symbol.getKind() == ElementKind.CONSTRUCTOR) {
                    return super.visitMethodInvocation(invocation, unused);
                }
                boolean resolved = symbol != null && symbol.getKind() == ElementKind.METHOD && !hasError(callSite);
                String missing = missingDependency(selection, invocation, resolved);
                if (resolved && missing == null) {
                    addResolvedCalls(calls, selection, (ExecutableElement) symbol, receiver);
                } else {
                    calls.add(new Call(null, sourceLocation(callSite), "分析断点 " + unresolvedCallName(invocation),
                            missing == null ? "无法解析调用目标" : "缺失依赖类型 " + missing, null, false));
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
     * 记录已知的源码声明、外部终点或受源码支持的分派候选。
     */
    private void addResolvedCalls(List<Call> calls, TreePath selection, ExecutableElement symbol, TypeElement receiver) {
        String location = sourceLocation(selection.getParentPath());
        TreePath target = trees.getPath(symbol);
        if (target == null) {
            calls.add(new Call(null, location, externalMethodName(symbol, selection), "目标位于外部依赖", null, false));
            return;
        }
        if (!(target.getLeaf() instanceof MethodTree method)) {
            return;
        }
        TypeElement boundReceiver = boundReceiver(selection, symbol, receiver);
        var modifiers = symbol.getModifiers();
        boolean canDispatch = boundReceiver == null
                ? modifiers.contains(Modifier.ABSTRACT) || modifiers.contains(Modifier.DEFAULT)
                : !modifiers.contains(Modifier.PRIVATE) && !modifiers.contains(Modifier.FINAL);
        if (canDispatch && !isSuperCall(selection.getLeaf()) && (method.getBody() != null
                || mapperXml.find(symbol.getEnclosingElement().toString(), symbol.getSimpleName().toString()).isEmpty())) {
            if (boundReceiver != null) {
                TreePath implementation = candidates.implementationOf(symbol, boundReceiver);
                if (implementation != null) {
                    target = implementation;
                }
            } else {
                var implementations = candidates.find(symbol, receiverType(selection));
                for (var candidate : implementations) {
                    TypeElement type = (TypeElement) trees.getElement(candidate.implementation());
                    String declaration = symbol.getEnclosingElement().getKind() == ElementKind.INTERFACE
                            ? "接口声明 " : "抽象声明 ";
                    String label = "候选关系 " + methodName(trees.getElement(candidate.method()))
                            + "  实现类型 " + type + "  " + sourceLocation(candidate.implementation())
                            + "  " + declaration + sourceLocation(target);
                    calls.add(new Call(candidate.method(), location, label, null, type, true));
                }
                if (!implementations.isEmpty()) {
                    return;
                }
            }
        }
        calls.add(new Call(target, location, "已解析关系 " + methodName(trees.getElement(target)), null, boundReceiver, false));
    }

    /**
     * 仅当调用仍指向当前对象时沿用已知的具体接收类型。
     */
    private TypeElement boundReceiver(TreePath selection, ExecutableElement method, TypeElement receiver) {
        if (receiver == null || method.getModifiers().contains(Modifier.STATIC)
                || !types.isSubtype(types.erasure(receiver.asType()), types.erasure(method.getEnclosingElement().asType()))) {
            return null;
        }
        if (!(selection.getLeaf() instanceof MemberSelectTree member)) {
            return receiver;
        }
        if (member.getExpression() instanceof IdentifierTree identifier) {
            return identifier.getName().contentEquals("this") || identifier.getName().contentEquals("super")
                    ? receiver : null;
        }
        if (member.getExpression() instanceof MemberSelectTree qualified && qualified.getIdentifier().contentEquals("super")) {
            var qualifier = new TreePath(new TreePath(selection, qualified), qualified.getExpression());
            if (trees.getElement(qualifier) instanceof TypeElement type && type.getKind().isInterface()) {
                return receiver;
            }
        }
        return null;
    }

    /**
     * 显式 super 调用固定了实现，包括用 Interface.super 指定默认方法的写法。
     */
    private static boolean isSuperCall(Tree selection) {
        if (selection instanceof MemberSelectTree member) {
            Tree receiver = member.getExpression();
            return receiver instanceof IdentifierTree identifier && identifier.getName().contentEquals("super")
                    || receiver instanceof MemberSelectTree qualified && qualified.getIdentifier().contentEquals("super");
        }
        return false;
    }

    /**
     * 为继承的 BaseMapper 方法保留调用接收类型及其项目源码证据。
     */
    private String externalMethodName(Element method, TreePath selection) {
        String label = "外部依赖终点 " + methodName(method);
        if (!method.getModifiers().contains(Modifier.STATIC)
                && method.getEnclosingElement().toString().equals("com.baomidou.mybatisplus.core.mapper.BaseMapper")
                && receiverType(selection) instanceof DeclaredType receiver) {
            TreePath declaration = trees.getPath(receiver.asElement());
            if (declaration != null) {
                label += "  具体 Mapper " + receiver.asElement() + "  " + sourceLocation(declaration);
            }
        }
        return label;
    }

    /**
     * 读取显式接收表达式的类型，无显式接收者时使用当前源码中的所属类型。
     */
    private TypeMirror receiverType(TreePath selection) {
        if (selection.getLeaf() instanceof MemberSelectTree member) {
            return trees.getTypeMirror(new TreePath(selection, member.getExpression()));
        }
        for (TreePath path = selection; path != null; path = path.getParentPath()) {
            if (path.getLeaf() instanceof ClassTree) {
                return trees.getTypeMirror(path);
            }
        }
        return null;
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
     * 显示调用的标识符，避免将复杂接收表达式中的字面量写入断点输出。
     */
    private static String unresolvedCallName(MethodInvocationTree invocation) {
        var selection = invocation.getMethodSelect();
        if (selection instanceof MemberSelectTree member && !(member.getExpression() instanceof IdentifierTree)) {
            return member.getIdentifier().toString();
        }
        return selection.toString();
    }

    /**
     * 识别调用无法获取的类文件或类型。实参类型缺失时，编译器的容错选择不能作为重载证据。
     */
    private String missingDependency(TreePath selection, MethodInvocationTree invocation, boolean resolved) {
        if (!resolved) {
            String missing = missingSupertype(receiverType(selection));
            if (missing != null) {
                return missing;
            }
        }
        if (selection.getLeaf() instanceof MemberSelectTree select) {
            String missing = missingType(new TreePath(selection, select.getExpression()));
            if (missing != null) {
                return missing;
            }
        } else if (!resolved) {
            CompilationUnitTree unit = selection.getCompilationUnit();
            for (var imported : unit.getImports()) {
                if (imported.isStatic() && imported.getQualifiedIdentifier() instanceof MemberSelectTree member
                        && member.getIdentifier().contentEquals(selection.getLeaf().toString())) {
                    String missing = missingType(TreePath.getPath(unit, member.getExpression()));
                    if (missing != null) {
                        return missing;
                    }
                }
            }
        }
        for (var argument : invocation.getArguments()) {
            String missing = missingType(new TreePath(selection.getParentPath(), argument));
            if (missing != null) {
                return missing;
            }
        }
        if (trees.getTypeMirror(selection) instanceof ExecutableType signature) {
            String missing = missingTypeName(signature.getReturnType());
            if (missing != null) {
                return missing;
            }
            for (TypeMirror parameter : signature.getParameterTypes()) {
                missing = missingTypeName(parameter);
                if (missing != null) {
                    return missing;
                }
            }
        }
        return null;
    }

    /**
     * 调用目标无法解析时检查接收类型的继承链，区分缺失框架接口与普通未知方法。
     */
    private String missingSupertype(TypeMirror receiver) {
        if (!(receiver instanceof DeclaredType) || receiver.getKind() == TypeKind.ERROR) {
            return null;
        }
        Deque<TypeMirror> pending = new ArrayDeque<>();
        Set<String> visited = new HashSet<>();
        pending.add(receiver);
        while (!pending.isEmpty()) {
            TypeMirror current = pending.removeFirst();
            if (!(current instanceof DeclaredType declared) || !visited.add(current.toString())) {
                continue;
            }
            TreePath declaration = trees.getPath(declared.asElement());
            List<TypeMirror> parents = new ArrayList<>(types.directSupertypes(current));
            if (declaration != null && declaration.getLeaf() instanceof ClassTree type) {
                // javac 容错模型可能丢弃缺失的父接口，仍须保留源码继承声明的错误证据。
                List<Tree> clauses = new ArrayList<>(type.getImplementsClause());
                if (type.getExtendsClause() != null) {
                    clauses.add(type.getExtendsClause());
                }
                for (Tree clause : clauses) {
                    TreePath parentPath = new TreePath(declaration, clause);
                    if (clause instanceof ParameterizedTypeTree parameterized) {
                        parentPath = new TreePath(parentPath, parameterized.getType());
                    }
                    TypeMirror parent = trees.getTypeMirror(parentPath);
                    if (parent != null && parent.getKind() == TypeKind.ERROR) {
                        parents.add(parent);
                    }
                }
            }
            for (TypeMirror parent : parents) {
                if (parent.getKind() == TypeKind.ERROR) {
                    String name = ((DeclaredType) parent).asElement().toString();
                    if (declaration != null) {
                        for (var imported : declaration.getCompilationUnit().getImports()) {
                            String qualified = imported.getQualifiedIdentifier().toString();
                            if (!imported.isStatic() && qualified.endsWith("." + name)) {
                                return qualified;
                            }
                        }
                    }
                    return name;
                }
                pending.addLast(parent);
            }
        }
        return null;
    }

    /**
     * 找出表达式所需但无法加载的类型，使用显式导入还原简单类名。
     */
    private String missingType(TreePath expression) {
        String name = missingTypeName(trees.getTypeMirror(expression));
        if (name == null) {
            return null;
        }
        for (var imported : expression.getCompilationUnit().getImports()) {
            String qualified = imported.getQualifiedIdentifier().toString();
            if (!imported.isStatic() && qualified.endsWith("." + name)) {
                return qualified;
            }
        }
        return name.contains(".") || trees.getElement(expression) instanceof VariableElement ? name : null;
    }

    /**
     * 查找直接或嵌套在数组和泛型中的缺失类型，排除编译器的占位类型。
     */
    private static String missingTypeName(TypeMirror type) {
        if (type == null) {
            return null;
        }
        if (type.getKind() == TypeKind.ERROR) {
            String name = type.toString();
            return name.startsWith("<") ? null : name;
        }
        if (type instanceof ArrayType array) {
            return missingTypeName(array.getComponentType());
        }
        if (type instanceof WildcardType wildcard) {
            TypeMirror bound = wildcard.getExtendsBound();
            return missingTypeName(bound == null ? wildcard.getSuperBound() : bound);
        }
        if (type instanceof DeclaredType declared) {
            for (TypeMirror argument : declared.getTypeArguments()) {
                String missing = missingTypeName(argument);
                if (missing != null) {
                    return missing;
                }
            }
        }
        return null;
    }

    /**
     * 展示所属类型和方法签名，便于对应声明。
     */
    private static String methodName(Element method) {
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

    private record Call(TreePath target, String location, String label, String stopReason, TypeElement receiver,
                        boolean candidate) {
    }

    private record Frame(TreePath method, Iterator<Call> calls, String premise) {
    }
}
