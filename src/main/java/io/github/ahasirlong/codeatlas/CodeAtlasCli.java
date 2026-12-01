package io.github.ahasirlong.codeatlas;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Locale;

public final class CodeAtlasCli {

    private static final String USAGE = "用法 java -jar codeatlas-0.1.0-SNAPSHOT.jar "
            + "<Maven项目目录> <HTTP方法> <路由模板> [--max-depth <最大追踪深度>]";

    private CodeAtlasCli() {
    }

    /**
     * 执行一次本地查询并返回命令退出状态。
     */
    public static void main(String[] args) {
        System.exit(run(args));
    }

    /**
     * 校验查询参数并输出接口入口在 Maven 项目内的业务调用。
     */
    private static int run(String[] args) {
        if (args.length == 1 && args[0].equals("--help")) {
            System.out.println(USAGE);
            return 0;
        }
        if (args.length != 3 && (args.length != 5 || !args[3].equals("--max-depth"))) {
            System.err.println(USAGE);
            return 2;
        }

        try {
            Path project = Path.of(args[0]).toAbsolutePath().normalize();
            String httpMethod = args[1].toUpperCase(Locale.ROOT);
            String route = args[2];
            int maxDepth = args.length == 5 ? parseMaxDepth(args[4]) : Integer.MAX_VALUE;
            if (!SpringMvcRoutes.HTTP_METHODS.contains(httpMethod) || !route.startsWith("/")) {
                throw new IllegalArgumentException("请输入有效的 HTTP 方法和以 / 开头的路由模板。");
            }
            if (!ProjectTrace.print(project, httpMethod, route, maxDepth, System.out)) {
                System.out.printf("未找到接口入口 %s %s%n", httpMethod, route);
            }
            return 0;
        } catch (IOException | IllegalArgumentException exception) {
            System.err.println(exception.getMessage());
            return 1;
        }
    }

    /**
     * 解析非负深度上限，接口入口按 0 层计数。
     */
    private static int parseMaxDepth(String value) {
        String message = "--max-depth 必须是 0 到 " + Integer.MAX_VALUE + " 之间的整数。";
        int depth;
        try {
            depth = Integer.parseInt(value);
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException(message, exception);
        }
        if (depth < 0) {
            throw new IllegalArgumentException(message);
        }
        return depth;
    }
}
