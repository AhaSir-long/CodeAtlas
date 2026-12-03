# CodeAtlas

在本机通过 HTTP 方法和 Spring MVC 路由模板查询 Java 业务调用。支持单模块和 Maven 聚合项目内的跨模块调用，结果包含接口入口、关系状态、方法签名、声明位置和调用位置。

## 构建与运行

使用 JDK 17 和 Maven。查询聚合项目时传入根 POM 所在目录，工具递归读取顶层 `modules` 声明，支持嵌套模块及相对 POM 文件路径。各模块按标准 Maven 主源码目录读取，源码使用 UTF-8。

```powershell
mvn package
java -jar target/codeatlas-0.1.0-SNAPSHOT.jar 'C:/projects/patients' GET '/patients/{id}'
```

在路由模板后加 `--max-depth N` 可限制展开的调用层数。接口入口计为第 0 层，`--max-depth 2` 展示入口及其后的两层调用。省略参数时不限深度。遇到循环或下一层超出上限时，CLI 在当前分支标出停止原因和调用位置，其余分支继续显示。

每次命令重新读取当前工作区。分析使用 JDK 编译器的源码模型，在本机只读执行，注解处理器处于关闭状态。

当前支持 Spring MVC 直接声明的映射，以及源码中可确定目标的项目内方法调用。重载按编译器解析的签名定位。已识别的本机 JAR 或 JDK 方法显示为外部依赖终点，缺少调用所需类型时显示分析断点和缺失的类型。两种结果均附调用位置，其他分支继续追踪。

当源码中的实现类型与编译器解析出的接口或抽象方法吻合时，CLI 按候选分支展开，并显示方法声明与实现类型的位置。即使只识别到一种实现，也保留候选状态。下游结果显示上游候选前提，便于分辨每个分支；Spring 在运行时选择哪个实现仍需结合容器配置核对。

分析从 `~/.m2/repository` 读取 POM 直接声明的 `compile` 和 `provided` JAR，版本可在当前 POM 中直接声明或引用同一 POM 的属性。使用其他本机仓库时，可在 `-jar` 前加 `'-Dmaven.repo.local=C:/maven-repository'`。聚合项目共用一轮分析的类路径，相同依赖声明多个版本时跳过该依赖。JAR 路径遵循 [Maven 仓库布局](https://maven.apache.org/repository/layout.html)。

可在路由模板后加 `--classpath` 显式补充已有的本机 JAR。路径列表在 Windows 使用 `;`，在 Linux 和 macOS 使用 `:`，整体作为一个参数传入。

```powershell
java -jar target/codeatlas-0.1.0-SNAPSHOT.jar 'C:/projects/patients' GET '/patients/{id}' --classpath 'C:/local/core.jar;C:/local/extension.jar'
```

模块发现读取顶层 `modules`，模块路径中的属性占位符会明确报错。Profile 激活、构建插件添加的源码目录，以及由父 POM、BOM 或传递依赖决定的有效类路径留待后续支持。聚合源码中同一个全限定类型名重复出现时，查询会明确失败。

自定义 Mapper 方法按接口全限定名与 XML `namespace`、方法名与语句 `id` 精确匹配。工具扫描已声明模块的 `src/main/resources` 和 `src/main/java` 中的 UTF-8 XML，只识别 `mapper` 直接子元素中的 `select`、`insert`、`update`、`delete`，输出语句起始行。匹配规则依据 [MyBatis Mapper XML 文档](https://mybatis.org/mybatis-3/sqlmap-xml.html)。XML 可以位于聚合项目的其他模块。结果表示源码映射证据，运行时的资源加载范围需结合 MyBatis 配置核对。重复映射和依赖 `databaseId` 的语句会显示分析断点。

调用可识别的 MyBatis-Plus `BaseMapper` 继承方法时，CLI 同时显示项目中的具体 Mapper 声明、继承的方法签名和调用位置，并在外部依赖终点结束分支。生成方法（例如 Lombok getter）在缺少源码证据时会形成分析断点。

XML 分析不加载 DTD 或外部实体；支持常见 MyBatis DOCTYPE 声明，遇到自定义实体引用或损坏 XML 时明确失败。不会输出 SQL 正文，也不执行 SQL。扫描范围不包含测试资源、构建产物、未声明模块及自定义 Maven 资源目录。

成功分析后，CLI 分别输出扫描和查询耗时。扫描包含模块及本机依赖发现、XML 索引和 Java 源码解析；查询包含接口匹配、调用展开和结果输出。两者均为本次进程内的墙钟耗时，不包含 JVM 启动时间，也未复用跨次查询索引。

## 验收

CLI 验收通过临时 Maven 样例直接运行 JAR。使用以下命令完成构建和全部验收。

```powershell
./scripts/verify.ps1
```

可指定单项验收。

```powershell
./scripts/verify.ps1 -Check route-matching
```

其他系统可在 `mvn package` 后直接运行验收入口。

```text
java -Dfile.encoding=UTF-8 -cp target/test-classes io.github.ahasirlong.codeatlas.CodeAtlasCliChecks target/codeatlas-0.1.0-SNAPSHOT.jar
```

这些验收由独立入口执行，Maven 的 `test` 阶段仅负责编译验收代码。验收覆盖路由匹配、同模块与跨模块调用、重载签名、候选分支、源码刷新、目标项目只读、模块导入失败、重复类型诊断、深度与循环停止、外部依赖终点、缺失依赖断点、自定义 Mapper XML 和 `BaseMapper` 继承方法。
