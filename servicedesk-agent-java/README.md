# servicedesk-agent-java

《2026 AI Agent 实战教程 · Java 版》的主线学习项目 —— 企业 IT 工单智能体。

教程：`../tutorial-java/00-index.md` ｜ 选型与范围：`../tutorial-java/00-plan.md`

## 现状

| 计划 | 状态 |
|---|---|
| M1 阶段一（1.1–1.8） | 1.1 已完成（工程骨架 + 配置绑定 + 启动自检） |
| M2–M5 | 未开始（试点验收后再定） |

## 环境

- JDK **21**（本机默认可能是 17，务必先切）
- Maven 3.8+（无 wrapper，用本机 `mvn`）

```powershell
$env:JAVA_HOME='C:\Users\meteor\.jdks\ms-21.0.8'
$env:JAVA_TOOL_OPTIONS='-Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8'   # 否则中文日志乱码
[Console]::OutputEncoding=[System.Text.Encoding]::UTF8
```

## 跑起来

```powershell
mvn -q test          # 2 个用例：绑定成功 / 配错拦停
mvn -q spring-boot:run
mvn -q -DskipTests package
java -jar target/servicedesk-agent-java-0.1.0.jar
```

## 结构

```
src/main/java/com/example/servicedesk/
├── ServicedeskApplication.java   # 入口 + 启动自检
└── config/AppProperties.java     # 唯一配置入口（record + 校验）
src/main/resources/application.yml
src/test/java/...                 # 每节至少 1 个失败用例
```

零 API key、零外部服务：后续章节的外部调用一律由 `devtools/MockLlmServer` 与确定性替身接住。
