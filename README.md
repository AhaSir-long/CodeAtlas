# CodeAtlas

在本机通过 HTTP 方法和 Spring MVC 路由模板查询 Java 业务调用。工单 01 提供单个 Maven 模块的命令行查询，结果包含接口入口、已解析关系、声明位置和调用位置。

## 构建与运行

使用 JDK 17 和 Maven。目标项目按标准 Maven 主源码目录读取，源码使用 UTF-8。

```powershell
mvn package
java -jar target/codeatlas-0.1.0-SNAPSHOT.jar 'C:/projects/patients' GET '/patients/{id}'
```

每次命令重新读取当前工作区。分析使用 JDK 编译器的源码模型，在本机只读执行，注解处理器处于关闭状态。

当前支持 Spring MVC 直接声明的映射，以及源码中可确定目标的同模块方法调用。跨模块、候选实现展开、外部依赖解析和 Mapper XML 属于后续工单。项目依赖或生成代码缺失可能限制当前调用结果的覆盖率。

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

这些验收由独立入口执行，Maven 的 `test` 阶段仅负责编译验收代码。验收覆盖路由匹配、同模块调用、源码刷新与目标项目只读检查。
