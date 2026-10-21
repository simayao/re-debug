# 原始 Spring Boot 插件参考资料

`spring-boot-plugin-233.15619.7.zip` 保存此前散落于仓库根目录的 JetBrains Spring Boot 插件解包内容。
原 `META-INF/plugin.xml` 标识为 `com.intellij.spring.boot`，版本 `233.15619.7`。

归档包含 1144 个文件，其中 1046 个 `.class`。打包后逐文件比对原始字节，再移除根目录副本；
各原始路径的 SHA-256 保存在 `spring-boot-plugin-files.sha256`。ZIP 保留原相对路径和内容。

这些资料供理解原插件结构使用，不是 ReDebug 的源代码或运行依赖。Gradle 仅构建
`agent` 与 `idea-plugin`，插件包仅使用各模块产物；不解压或引用此归档。
归档保留原插件元数据，权利信息以原资料为准。

需要查看时，请在单独目录解压：

```sh
mkdir -p /tmp/redebug-spring-reference
unzip reference/spring-boot-plugin-233.15619.7.zip -d /tmp/redebug-spring-reference
cd /tmp/redebug-spring-reference
shasum -a 256 -c /path/to/re-debug/reference/spring-boot-plugin-files.sha256
```
