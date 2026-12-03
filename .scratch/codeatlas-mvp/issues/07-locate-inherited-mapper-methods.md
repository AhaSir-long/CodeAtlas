Status: resolved
Blocked by: 05

# 07 — 定位 MyBatis-Plus 继承的通用方法

## 交付内容

对于可识别的 MyBatis-Plus 通用调用，开发者可以在 CLI 中看到业务调用涉及的具体 Mapper，以及它从框架继承的方法。

## 验收条件

- [x] 在使用继承的 `BaseMapper` 通用方法的小型样例中，CLI 能从 HTTP 接口入口沿业务调用定位到预期的具体 Mapper 和继承方法。
- [x] 结果提供项目内可核对的调用位置和源码证据，并按外部依赖显示规则结束当前分支。
- [x] 本机缺失必要依赖且目标无法确认时，CLI 沿用 05 的规则报告分析断点及原因。

## Answer

CLI 为已解析到本机 JAR 中的 `BaseMapper` 继承方法附上具体 Mapper 的源码声明和调用处，按外部依赖终点结束分支。框架接口缺失导致无法解析方法时，沿继承声明定位缺失类型并显示分析断点。

CLI 定向验收使用隔离的本机样例 JAR，覆盖 `insert`、`selectById`、默认方法 `deleteById`、框架 JAR 缺失和显式指定已有 JAR 后恢复解析。
