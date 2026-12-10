# 项目协作指南

## 项目用途与结构

XmlClassGuard 是应用于 Android app 模块的 Gradle 插件。它在打包前改写 XML 引用的类名、模块包名及相关源码，并为类名混淆写出映射。使用方式和限制见 [README.md](README.md)。

- `plugin/` 的插件入口是 `com.xml.guard.XmlClassGuardPlugin`。它创建 DSL 扩展，并通过 AGP Variant API 注册任务。
- `plugin/src/main/java/com/xml/guard/tasks/` 实现类混淆、包名修改、目录移动、同名类型扫描和约束布局 ID 扫描。`VariantSourceTask` 负责按变体收集模块与源集。
- `plugin/src/main/java/com/xml/guard/utils/` 负责 Android 与 KMP 源集查询、项目依赖遍历、源码解析和字符串替换。映射的解析、生成和写出在 `model/`。
- `plugin/src/main/java-templates/` 保存版本源码模板。`copyJavaTemplates` 会展开模板并生成编译所需文件，维护时应编辑模板。
- `app/` 是 Kotlin DSL 示例应用，`base/` 和 `kts_test/` 是示例依赖。示例 app 通常解析已发布的插件，验证工作区实现时使用本地构建出的 JAR 和临时测试工程。
- `plugin/src/test/` 保存 JUnit 4 测试和回归工程。各回归工程的 README 说明 SDK、运行命令与覆盖范围。

## 修改约定

- 使用中文说明变更，Kotlin 遵循官方代码风格，保持周边文件现有格式。
- 新增 Kotlin 或 Java 类时，在类级 KDoc 或 Javadoc 中使用英文标题 `Author`、`Date`、`Time`。由 AI 生成的类，`Author` 填写使用 AI 的人，`AI Tool` 和 `AI Model` 分别填写工具名称和实际模型标识。`Date` 用 `YYYY-MM-DD`，`Time` 用 `HH:mm:ss` 并注明时区。编辑已有类时保留其原署名与创建时间。
- 在插件 Kotlin 和 Java 实现中，为新增或改动的方法补充中文 KDoc 或 Javadoc，解释职责、关键参数、返回值和文件改写等副作用。内部方法、扩展方法、局部函数及重载同样适用。
- 在条件判断和分支附近说明判断的依据及各分支的处理范围。提前返回、缓存、正则边界、增量映射和 AGP／KMP 兼容处理等细节应说明其目的和适用条件，避免复述代码字面含义。
- 开始前查看 `git status` 和 `git diff`，保留用户已有修改，不执行清理或回滚。
- 优先使用 Gradle 公开 API，避免新增对 Gradle 内部实现类的依赖。
- 修改替换或解析逻辑时，关注 Kotlin、Java、Manifest、layout、navigation、xml 与映射文件之间的一致性。
- 修改插件配置时，同时考虑 Groovy 与 Kotlin DSL 示例；不要无关升级依赖或改写发布配置。
- 不提交 `local.properties`、本机路径、凭据、构建产物或生成的类文件。

## 构建与验证

- 使用仓库 Gradle Wrapper 运行 `./gradlew :plugin:compileKotlin` 验证插件编译。`./gradlew :plugin:check :plugin:jar` 会运行插件检查并生成供回归工程加载的本地 JAR。
- 需要单元测试时运行 `./gradlew :plugin:test`；现有解析测试含绝对路径，ASM 测试会写出类文件，执行前检查测试行为。
- 涉及示例集成时运行 `./gradlew :app:assembleDebug :base:assembleDebug :kts_test:assembleDebug`，需具备相应 Android SDK 和 JDK。
- 修改任务注册、多渠道源集合并或文件改写时，用本地 JAR 运行多渠道回归。设置 `ANDROID_HOME` 后执行 `GUARD_VERIFY_ASSEMBLE=true ruby plugin/src/test/fixtures/manifest-source/run-flavor-regression.rb`。它会在临时工程里检查 Debug、Release 和单渠道结果，并构建相应的 APK。
- 修改同名类型扫描时，构建本地 JAR 后运行 `ruby plugin/src/test/fixtures/manifest-source/run-duplicate-file-regression.rb`，检查各变体的扫描范围、声明识别和只读行为。
- 涉及自定义 Manifest 路径或 KMP 源集时，分别参考 [Manifest 回归](plugin/src/test/fixtures/manifest-source/README.md) 和 [KMP 回归](plugin/src/test/fixtures/kmp-source/README.md)。
- 版本以 `build.gradle.kts`、`gradle.properties` 与 Wrapper 配置为准。分别核对 JVM 字节码目标和运行 Gradle 的 JDK 配置。
- 当前使用 AGP 9.5.0 新 DSL 与 Variant API，插件编译目标为 Java 17。AGP 构建插件和插件编译依赖共用版本目录中的 `agp`。
- 无法完成验证时，准确报告执行命令、失败原因及未验证范围。

## 会修改源码的任务

`xmlClassGuard`、`moveDir`、`packageChange` 会直接修改项目文件。需要验证实际改写时，在临时副本或专用测试工程中执行，并检查源码和映射文件的结果。

- 三类任务都按完整变体名注册，并按构建类型提供聚合入口。例如 `xmlClassGuardHuaweiDebug` 处理一个变体，`xmlClassGuardDebug` 处理所有已启用的 Debug 渠道。没有 flavor 时，两个名称指向同一个任务入口。
- 聚合任务按启用的变体收集源集与项目依赖，然后按模块合并。同一次执行中，共享源集只处理一次。Android 依赖模块根据自身声明的同名 flavor 维度和构建类型组合源集。
- `xmlClassGuard` 将类名改写结果写入同一份 mapping。`moveDir` 会移动已选源集的源码目录和 AIDL 目录。`packageChange` 会更新模块级 `namespace`，各变体共享该配置，显式配置的 `applicationId` 保留。

`findDuplicateFile` 是只读任务。按构建类型注册的聚合入口依赖各已启用的完整变体任务，由各变体分别收集源集和报告同名类型，避免互斥渠道里的类型被放到同一组。

## 发布

插件发布定义位于 `plugin/build.gradle.kts`，版本来自 `gradle.properties` 的 `plugin_version`，保留该属性作为插件自身版本的来源。仅在用户要求发布时执行发布任务，发布前检查示例工程的插件依赖配置。
