Status: resolved

# 06 — 定位自定义 Mapper XML 并完成真实项目验收

## 交付内容

开发者可以通过 CLI 从 HTTP 接口入口沿跨模块业务调用追到自定义 Mapper 方法，并在有明确 Mapper 映射时定位到 XML 中对应的语句。

## 验收条件

- [x] 在小型 Maven 聚合样例中，从 HTTP 接口入口跨模块追到指定自定义 Mapper 方法，并给出其源码位置。
- [x] 对有明确 Mapper 映射的调用，CLI 指向预期 XML 语句的文件和行号。
- [x] 用实施前选定的真实 Maven 聚合项目和业务入口执行同一 CLI。该入口包含跨模块调用和自定义 Mapper XML，按事先列出的调用关系及源码位置逐项核对。
- [x] 记录上述真实项目验收中扫描和查询各自的耗时。

## Answer

临时样例验收覆盖 Mapper 声明和 XML 起始行、四种语句、namespace 和 id 精确匹配、重复映射、条件语句以及 XML 读取边界。

在同一真实 Maven 聚合项目上检验了两条 HTTP 入口。初选入口追到跨模块 Service 候选实现，随后停在依赖 Lombok 生成 getter 的调用处，未到达 Mapper 和 XML。补充入口在运行前手工核对路径和行号，CLI 随后命中 Controller、Service 候选实现、另一模块的自定义 Mapper 和 XML 语句。Mapper 关系和 XML 证据均保留上游候选前提。验收通过显式类路径参数读取本机已有的 MyBatis 和 MyBatis-Plus JAR。

2026-12-03 使用 JDK 17.0.20 复测。初选入口扫描 16.758 秒、查询 0.623 秒。补充入口扫描 19.345 秒、查询 0.548 秒，预先列出的 4 项调用和位置全部吻合。两次查询前后核对的 1366 个 Java/XML 文件、3 个 JAR 及目标项目 Git 状态一致。

真实项目验收明细保存在本机，公开仓库记录核对结果和耗时。
