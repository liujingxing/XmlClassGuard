package com.xml.guard

import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import com.android.build.api.variant.ApplicationVariant
import com.xml.guard.entensions.GuardExtension
import com.xml.guard.model.aabResGuard
import com.xml.guard.model.andResGuard
import com.xml.guard.tasks.FindConstraintReferencedIdsTask
import com.xml.guard.tasks.FindDuplicateFileTask
import com.xml.guard.tasks.MoveDirTask
import com.xml.guard.tasks.PackageChangeTask
import com.xml.guard.tasks.VariantSourceTask
import com.xml.guard.tasks.XmlClassGuardTask
import com.xml.guard.utils.AgpVersion
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.tasks.TaskProvider
import kotlin.reflect.KClass

/**
 * Android 应用模块的插件入口。通过 AGP Variant API 注册源码扫描和改写任务，
 * 并按需将约束布局 ID 扫描接入第三方资源混淆任务。
 *
 * User: ljx
 * Date: 2022/2/25
 * Time: 19:03
 */
class XmlClassGuardPlugin : Plugin<Project> {

    /**
     * 在 [project] 上创建 `xmlClassGuard` DSL，并为 AGP 保留的应用变体注册任务。
     * 回调只接收配置后仍启用的变体，因此在 `beforeVariants` 中禁用的渠道组合不会参与处理。
     */
    override fun apply(project: Project) {
        checkApplicationPlugin(project)
        println("XmlClassGuard version is $version, agpVersion=${AgpVersion.agpVersion}")
        val guardExt = project.extensions.create("xmlClassGuard", GuardExtension::class.java)

        val androidComponents = project.extensions.getByType(ApplicationAndroidComponentsExtension::class.java)
        androidComponents.onVariants(androidComponents.selector().all()) { variant ->
            project.createTasks(guardExt, variant)
        }
    }

    /**
     * 将 [variant] 的构建类型和各维度的渠道名加入完整变体任务和构建类型任务。
     * 保留维度信息，执行时依赖模块可以按自己的维度顺序还原参与构建的组合源集。
     */
    private fun Project.createTasks(guardExt: GuardExtension, variant: ApplicationVariant) {
        val variantName = variant.name.replaceFirstChar { it.uppercaseChar() }
        val buildType = variant.buildType
        // 无 flavor 时，完整变体和构建类型同名。用集合合并后缀，避免为同一任务追加两次。
        // 有 flavor 时，同一构建类型的各变体最终由一个任务合并处理共享源集。
        for (suffix in setOfNotNull(variantName, buildType?.replaceFirstChar { it.uppercaseChar() })) {
            createSourceTask("xmlClassGuard$suffix", XmlClassGuardTask::class, variant, guardExt)
            createSourceTask("packageChange$suffix", PackageChangeTask::class, variant, guardExt)
            createSourceTask("moveDir$suffix", MoveDirTask::class, variant, guardExt)
        }
        createDuplicateFileTasks(variant, variantName)
        // 开启 AndResGuard 白名单选项时才建立依赖，普通构建无需安装该插件。
        if (guardExt.findAndConstraintReferencedIds) {
            createAndFindConstraintReferencedIdsTask(variantName)
        }
        // AAB 资源任务独立启用，可与 APK 资源任务分别配置。
        if (guardExt.findAabConstraintReferencedIds) {
            createAabFindConstraintReferencedIdsTask(variantName)
        }
    }

    /**
     * 注册 [variant] 的独立扫描任务，并让构建类型入口依赖它。
     * 每个扫描任务单独建立类型索引，互斥变体的声明不会进入同一份报告。
     */
    private fun Project.createDuplicateFileTasks(variant: ApplicationVariant, variantSuffix: String) {
        val variantName = variant.name
        val scan = createSourceTask("findDuplicateFile$variantSuffix", FindDuplicateFileTask::class, variant)
        scan.configure { it.variantName.set(variantName) }

        // Variant API 允许没有构建类型，此时只需要完整变体入口。
        val buildType = variant.buildType ?: return
        val buildTypeSuffix = buildType.replaceFirstChar { it.uppercaseChar() }
        // 无 flavor 时两个入口同名，扫描任务已经可以直接执行。
        if (buildTypeSuffix == variantSuffix) return

        createTask("findDuplicateFile$buildTypeSuffix", DefaultTask::class).configure {
            it.group = "guard"
            it.description = "Scans each enabled $buildType variant for duplicate type names."
            it.dependsOn(scan)
        }
    }

    /**
     * 返回 [taskName] 的任务 provider，并保存 [variant] 的构建类型及渠道选择。
     * 同一构建类型任务会追加多个渠道组合。只保存字符串，让任务输入与 AGP 变体对象解耦。
     * [params] 是任务自身需要的构造参数，扫描任务只需变体范围。
     */
    private fun <T : VariantSourceTask> Project.createSourceTask(
        taskName: String,
        taskClass: KClass<T>,
        variant: ApplicationVariant,
        vararg params: Any,
    ): TaskProvider<T> {
        val buildType = variant.buildType
        val flavors = variant.productFlavors.toMap()
        val task = createTask(taskName, taskClass, *params)
        task.configure {
            it.buildTypeName.set(buildType)
            it.variantFlavors.add(flavors)
        }
        return task
    }

    /**
     * 注册当前 [variantName] 的 APK 约束布局 ID 扫描。
     * AndResGuard 运行前先收集白名单，任务名沿用该插件按变体生成的名称。
     */
    private fun Project.createAndFindConstraintReferencedIdsTask(variantName: String) {
        val andResGuardTaskName = "resguard$variantName"
        val taskName = "andFindConstraintReferencedIds$variantName"
        val task =
            createTask(taskName, FindConstraintReferencedIdsTask::class, andResGuard, variantName)
        tasks.configureEach { externalTask ->
            // AndResGuard 可能晚于变体回调注册任务。使用 configureEach 延迟绑定，只绑定当前变体。
            if (externalTask.name == andResGuardTaskName) externalTask.dependsOn(task)
        }
        gradle.projectsEvaluated {
            // 等全部项目配置完成后再判断任务是否缺失，避免误报晚注册的任务。
            if (andResGuardTaskName !in tasks.names) {
                throw GradleException("Resource guard task $andResGuardTaskName missing in $path; apply the corresponding resource plugin before XmlClassGuard")
            }
        }
    }

    /**
     * 注册当前 [variantName] 的 AAB 约束布局 ID 扫描。
     * AabResGuard 打包前执行扫描并取得当前变体的白名单。
     */
    private fun Project.createAabFindConstraintReferencedIdsTask(variantName: String) {
        val aabResGuardTaskName = "aabresguard$variantName"
        val taskName = "aabFindConstraintReferencedIds$variantName"
        val task =
            createTask(taskName, FindConstraintReferencedIdsTask::class, aabResGuard, variantName)
        tasks.configureEach { externalTask ->
            // AabResGuard 的任务也可能晚注册，只为当前变体的资源任务添加扫描依赖。
            if (externalTask.name == aabResGuardTaskName) externalTask.dependsOn(task)
        }
        gradle.projectsEvaluated {
            // 仅在配置结束后仍找不到目标任务时报告集成配置错误。
            if (aabResGuardTaskName !in tasks.names) {
                throw GradleException("Resource guard task $aabResGuardTaskName missing in $path; apply the corresponding resource plugin before XmlClassGuard")
            }
        }
    }

    /** 验证 [project] 已应用 Android 应用插件，后续注册需要其 Application Variant API。 */
    private fun checkApplicationPlugin(project: Project) {
        // 缺少应用插件时 没有可供注册任务的应用变体，提前给出具体配置错误。
        if (!project.plugins.hasPlugin("com.android.application")) {
            throw GradleException("Android Application plugin required")
        }
    }

    /**
     * 懒加载注册指定名称与类型的任务。[params] 仅在首次注册时传给任务构造函数。
     * 构建类型入口可能由多个变体请求，已有任务通过原 provider 接收后续配置。
     */
    private fun <T : Task> Project.createTask(
        taskName: String,
        taskClass: KClass<T>,
        vararg params: Any
    ): TaskProvider<T> = if (taskName in tasks.names) {
        // 复用已注册的任务，并由 Gradle 校验注册类型。
        tasks.named(taskName, taskClass.java)
    } else {
        // 首次遇到这个名称时注册，任务实例等到需要时才创建。
        tasks.register(taskName, taskClass.java, *params)
    }
}
