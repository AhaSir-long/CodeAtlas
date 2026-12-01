package io.github.ahasirlong.codeatlas;

import com.sun.source.tree.AnnotationTree;
import com.sun.source.tree.AssignmentTree;
import com.sun.source.tree.BinaryTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.LiteralTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.ModifiersTree;
import com.sun.source.tree.NewArrayTree;
import com.sun.source.tree.ParenthesizedTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.TreePath;
import com.sun.source.util.Trees;

import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.TypeKind;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class SpringMvcRoutes {

    static final Set<String> HTTP_METHODS = Set.of("GET", "HEAD", "POST", "PUT", "PATCH", "DELETE", "OPTIONS", "TRACE");
    private static final String ANNOTATION_PACKAGE = "org.springframework.web.bind.annotation.";
    private static final Map<String, String> SHORTCUTS = Map.of("GetMapping", "GET", "PostMapping", "POST",
            "PutMapping", "PUT", "PatchMapping", "PATCH", "DeleteMapping", "DELETE");

    private SpringMvcRoutes() {
    }

    /**
     * 将类级和方法级静态映射组合后，按 HTTP 方法与声明模板匹配。
     */
    static boolean matches(TreePath methodPath, Trees trees, String httpMethod, String route) {
        CompilationUnitTree unit = methodPath.getCompilationUnit();
        MethodTree method = (MethodTree) methodPath.getLeaf();
        ClassTree type = (ClassTree) methodPath.getParentPath().getLeaf();
        boolean controller = type.getModifiers().getAnnotations().stream().anyMatch(annotation -> {
            String name = qualifiedName(annotation.getAnnotationType(), unit, trees);
            return name.equals(ANNOTATION_PACKAGE + "RestController")
                    || name.equals("org.springframework.stereotype.Controller");
        });
        if (!controller) {
            return false;
        }
        Mapping mapping = mapping(method.getModifiers(), unit, trees, type);
        if (mapping == null) {
            return false;
        }
        Mapping prefix = mapping(type.getModifiers(), unit, trees, type);
        if (prefix == null) {
            prefix = new Mapping(List.of(""), Set.of());
        }
        Set<String> methods = new HashSet<>(prefix.methods());
        methods.addAll(mapping.methods());
        if (!methods.isEmpty() && !methods.contains(httpMethod)) {
            return false;
        }
        for (String prefixPath : prefix.paths()) {
            for (String methodPathValue : mapping.paths()) {
                if (combinePaths(prefixPath, methodPathValue).equals(route)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * 从 Spring MVC 声明中读取 HTTP 方法和静态路径。
     */
    private static Mapping mapping(ModifiersTree modifiers, CompilationUnitTree unit, Trees trees, ClassTree owner) {
        for (AnnotationTree annotation : modifiers.getAnnotations()) {
            String qualifiedName = qualifiedName(annotation.getAnnotationType(), unit, trees);
            if (!qualifiedName.startsWith(ANNOTATION_PACKAGE)) {
                continue;
            }
            String name = qualifiedName.substring(ANNOTATION_PACKAGE.length());
            if (!name.equals("RequestMapping") && !SHORTCUTS.containsKey(name)) {
                continue;
            }
            List<String> paths = List.of("");
            Set<String> methods = new HashSet<>();
            if (SHORTCUTS.containsKey(name)) {
                methods.add(SHORTCUTS.get(name));
            }
            for (ExpressionTree argument : annotation.getArguments()) {
                String key = "value";
                ExpressionTree value = argument;
                if (argument instanceof AssignmentTree assignment) {
                    key = assignment.getVariable().toString();
                    value = assignment.getExpression();
                }
                if (key.equals("value") || key.equals("path")) {
                    paths = new ArrayList<>();
                    for (ExpressionTree path : values(value)) {
                        Object constant = constantValue(path, unit, trees, owner);
                        if (!(constant instanceof String text)) {
                            return new Mapping(List.of(), Set.of());
                        }
                        paths.add(text);
                    }
                    if (paths.isEmpty()) {
                        paths.add("");
                    }
                } else if (key.equals("method")) {
                    for (ExpressionTree declaredMethod : values(value)) {
                        String methodName = declaredMethod instanceof MemberSelectTree select
                                ? select.getIdentifier().toString() : declaredMethod.toString();
                        if (!HTTP_METHODS.contains(methodName)) {
                            return new Mapping(List.of(), Set.of());
                        }
                        methods.add(methodName);
                    }
                }
            }
            return new Mapping(paths, methods);
        }
        return null;
    }

    /**
     * 通过限定名或导入识别 Spring MVC 注解，支持本机缺少注解类的源码。
     */
    private static String qualifiedName(Tree annotationType, CompilationUnitTree unit, Trees trees) {
        var symbol = trees.getElement(TreePath.getPath(unit, annotationType));
        if (symbol instanceof TypeElement type && type.asType().getKind() != TypeKind.ERROR) {
            return type.getQualifiedName().toString();
        }
        String name = annotationType.toString();
        if (name.contains(".")) {
            return name;
        }
        for (var imported : unit.getImports()) {
            String importedName = imported.getQualifiedIdentifier().toString();
            if (importedName.endsWith("." + name)) {
                return importedName;
            }
        }
        for (Tree declaration : unit.getTypeDecls()) {
            if (declaration instanceof ClassTree type && type.getSimpleName().contentEquals(name)) {
                return unit.getPackageName() + "." + name;
            }
        }
        for (var imported : unit.getImports()) {
            String importedName = imported.getQualifiedIdentifier().toString();
            boolean mvcName = SHORTCUTS.containsKey(name) || name.equals("RequestMapping")
                    || name.equals("RestController");
            if (!imported.isStatic() && (mvcName && importedName.equals(ANNOTATION_PACKAGE + "*")
                    || name.equals("Controller") && importedName.equals("org.springframework.stereotype.*"))) {
                return importedName.substring(0, importedName.length() - 1) + name;
            }
        }
        return "";
    }

    /**
     * 统一读取注解的单值和数组值。
     */
    private static List<? extends ExpressionTree> values(ExpressionTree expression) {
        if (expression instanceof NewArrayTree array) {
            return array.getInitializers();
        }
        return List.of(expression);
    }

    /**
     * 读取路径的编译期常量，注解依赖缺失时可从所属类的字段声明取得常量值。
     */
    private static Object constantValue(ExpressionTree expression, CompilationUnitTree unit, Trees trees,
                                        ClassTree owner) {
        if (expression instanceof LiteralTree literal) {
            return literal.getValue();
        }
        if (expression instanceof ParenthesizedTree parenthesized) {
            return constantValue(parenthesized.getExpression(), unit, trees, owner);
        }
        if (expression instanceof BinaryTree binary && binary.getKind() == Tree.Kind.PLUS) {
            Object left = constantValue(binary.getLeftOperand(), unit, trees, owner);
            Object right = constantValue(binary.getRightOperand(), unit, trees, owner);
            if (left != null && right != null && (left instanceof String || right instanceof String)) {
                return left.toString() + right;
            }
            return null;
        }
        var symbol = trees.getElement(TreePath.getPath(unit, expression));
        if (symbol instanceof VariableElement variable) {
            return variable.getConstantValue();
        }
        for (Tree member : owner.getMembers()) {
            if (member instanceof VariableTree field && field.getName().contentEquals(expression.toString())) {
                var fieldSymbol = trees.getElement(TreePath.getPath(unit, field));
                if (fieldSymbol instanceof VariableElement variable) {
                    return variable.getConstantValue();
                }
            }
        }
        return null;
    }

    /**
     * 拼接类级和方法级路径，保留声明的路径参数。
     */
    private static String combinePaths(String prefix, String path) {
        if (prefix.isEmpty() && path.isEmpty()) {
            return "/";
        }
        String normalizedPrefix = prefix.isEmpty() || prefix.startsWith("/") ? prefix : "/" + prefix;
        if (path.isEmpty()) {
            return normalizedPrefix;
        }
        String normalizedPath = path.startsWith("/") ? path : "/" + path;
        if (normalizedPrefix.endsWith("/")) {
            normalizedPrefix = normalizedPrefix.substring(0, normalizedPrefix.length() - 1);
        }
        return normalizedPrefix + normalizedPath;
    }

    private record Mapping(List<String> paths, Set<String> methods) {
    }
}
