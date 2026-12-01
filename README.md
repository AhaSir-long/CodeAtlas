# CodeAtlas

在本机通过 HTTP 方法和 Spring MVC 路由模板查询 Java 业务调用。支持单模块和 Maven 聚合项目内的跨模块调用，结果包含接口入口、已解析关系、完整方法签名、声明位置和调用位置。

## 构建与运行

使用 JDK 17 和 Maven。查询聚合项目时传入根 POM 所在目录，工具递归读取顶层 `modules` 声明，支持嵌套模块及相对 POM 文件路径。各模块按标准 Maven 主源码目录读取，源码使用 UTF-8。

```powershell
mvn package
java -jar target/codeatlas-0.1.0-SNAPSHOT.jar 'C:/projects/patients' GET '/patients/{id}'
```

在路由模板后加 `--max-depth N` 可限制展开的调用层数。接口入口计为第 0 层，`--max-depth 2` 展示入口及其后的两层调用。省略参数时不限深度。遇到循环或下一层超出上限时，CLI 在当前分支标出停止原因和调用位置，其余分支继续显示。

每次命令重新读取当前工作区。分析使用 JDK 编译器的源码模型，在本机只读执行，注解处理器处于关闭状态。

当前支持 Spring MVC 直接声明的映射，以及源码中可确定目标的项目内方法调用。重载按编译器解析的签名定位。候选实现展开、外部依赖解析和 Mapper XML 属于后续工单。项目依赖或生成代码缺失可能限制当前调用结果的覆盖率。

模块发现基于 POM 的静态直接声明。当前扫描范围为顶层 `modules`，模块路径中的属性占位符会明确报错。Profile 中的模块激活、构建插件添加的源码目录和 Maven 有效依赖图留待后续支持。聚合源码中同一个全限定类型名重复出现时，查询会明确失败。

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

这些验收由独立入口执行，Maven 的 `test` 阶段仅负责编译验收代码。验收覆盖路由匹配、同模块与跨模块调用、重载签名、源码刷新、目标项目只读、模块导入失败、重复类型诊断以及深度和循环停止。
