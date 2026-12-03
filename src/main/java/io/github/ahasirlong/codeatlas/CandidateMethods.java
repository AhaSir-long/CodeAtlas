package io.github.ahasirlong.codeatlas;

import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.Trees;

import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

final class CandidateMethods {

    private final Trees trees;
    private final Elements elements;
    private final Types types;
    private final List<Implementation> implementations;

    private CandidateMethods(Trees trees, Elements elements, Types types, List<Implementation> implementations) {
        this.trees = trees;
        this.elements = elements;
        this.types = types;
        this.implementations = implementations;
    }

    /**
     * 收集源码中具备明确名称的具体实现类，保留类声明作为候选关系的证据。
     */
    static CandidateMethods collect(Trees trees, Elements elements, Types types, List<CompilationUnitTree> units) {
        List<Implementation> implementations = new ArrayList<>();
        var scanner = new TreePathScanner<Void, Void>() {
            /**
             * 仅记录可作为具体实现证据的命名类，接口和抽象类自身不作为运行候选。
             */
            @Override
            public Void visitClass(ClassTree tree, Void unused) {
                if (trees.getElement(getCurrentPath()) instanceof TypeElement type && type.getKind().isClass()
                        && !type.getModifiers().contains(Modifier.ABSTRACT) && !type.getQualifiedName().isEmpty()) {
                    implementations.add(new Implementation(type, getCurrentPath()));
                }
                return super.visitClass(tree, unused);
            }
        };
        for (var unit : units) {
            scanner.scan(unit, null);
        }
        implementations.sort(Comparator.comparing(implementation -> implementation.type().getQualifiedName().toString()));
        return new CandidateMethods(trees, elements, types, implementations);
    }

    /**
     * 以接收类型和编译器的覆盖关系确定候选，保留泛型约束，不推断实际注入的实现。
     */
    List<Candidate> find(ExecutableElement declaration, TypeMirror receiver) {
        if (receiver == null || receiver.getKind() == TypeKind.ERROR) {
            return List.of();
        }
        List<Candidate> matches = new ArrayList<>();
        for (Implementation implementation : implementations) {
            TypeElement type = implementation.type();
            if (!types.isSubtype(type.asType(), receiver)) {
                continue;
            }
            TreePath method = implementationOf(declaration, type);
            if (method != null) {
                matches.add(new Candidate(method, implementation.path()));
            }
        }
        return matches;
    }

    /**
     * 在一个具体接收类型中定位接口或抽象方法对应的源码实现，也允许继承的方法体。
     */
    TreePath implementationOf(ExecutableElement declaration, TypeElement receiver) {
        TreePath match = null;
        for (var member : elements.getAllMembers(receiver)) {
            if (member.getKind() != ElementKind.METHOD || !member.getSimpleName().equals(declaration.getSimpleName())) {
                continue;
            }
            var method = (ExecutableElement) member;
            if (method.equals(declaration) || elements.overrides(method, declaration, receiver)) {
                TreePath path = trees.getPath(method);
                if (path != null && path.getLeaf() instanceof MethodTree body && body.getBody() != null) {
                    if (match != null) {
                        return null;
                    }
                    match = path;
                }
            }
        }
        return match;
    }

    record Candidate(TreePath method, TreePath implementation) {
    }

    private record Implementation(TypeElement type, TreePath path) {
    }
}
