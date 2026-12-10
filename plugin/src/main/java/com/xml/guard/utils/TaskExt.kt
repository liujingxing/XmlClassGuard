package com.xml.guard.utils

import org.gradle.api.Project
import org.gradle.api.Task

/**
 * User: ljx
 * Date: 2022/7/6
 * Time: 22:49
 */
/**
 * 返回当前任务所在项目和它通过 api、implementation 直接或传递依赖的本地 Android 模块。
 * 首项是任务所属项目，使调用者在遍历同一列表时也能处理应用自身。此入口不筛选渠道配置。
 */
fun Task.allDependencyAndroidProjects(): List<Project> {
    val dependencyProjects = mutableListOf<Project>()
    project.findDependencyAndroidProject(dependencyProjects)
    val androidProjects = mutableListOf<Project>()
    androidProjects.add(project)
    androidProjects.addAll(dependencyProjects)
    return androidProjects
}
