package io.github.ahasirlong.codeatlas;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Locale;

public final class CodeAtlasCli {

    private static final String USAGE = "用法 java -jar codeatlas-0.1.0-SNAPSHOT.jar <Maven项目目录> <HTTP方法> <路由模板>";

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
        if (args.length != 3) {
            System.err.println(USAGE);
            return 2;
        }

        try {
            Path project = Path.of(args[0]).toAbsolutePath().normalize();
            String httpMethod = args[1].toUpperCase(Locale.ROOT);
            String route = args[2];
            if (!SpringMvcRoutes.HTTP_METHODS.contains(httpMethod) || !route.startsWith("/")) {
                throw new IllegalArgumentException("请输入有效的 HTTP 方法和以 / 开头的路由模板。");
            }
            if (!ProjectTrace.print(project, httpMethod, route, System.out)) {
                System.out.printf("未找到接口入口 %s %s%n", httpMethod, route);
            }
            return 0;
        } catch (IOException | IllegalArgumentException exception) {
            System.err.println(exception.getMessage());
            return 1;
        }
    }
}
