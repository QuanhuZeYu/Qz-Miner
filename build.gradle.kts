plugins {
    id("com.github.ElytraServers.elytra-conventions") version("v1.1.2")
    id("com.gtnewhorizons.gtnhconvention")
}

apply(from = "gradle/git-version.gradle")

apply(from = "gradle/network-version.gradle.kts")
apply(from = "gradle/uilib-runtime.gradle.kts")
apply(from = "gradle/shaders.gradle.kts")
apply(from = "gradle/installation.gradle.kts")

val testHostVersion = project.property("uilibVersion").toString()
val testCoreVersion = findProperty("uilibCoreVersion")?.toString() ?: testHostVersion

// 既有全量 mesh 容量验证使用独立测试堆上限。
tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach {
    maxHeapSize = "2g"
    systemProperty("qz.uilib.version", testHostVersion)
    systemProperty("qz.uilib.coreVersion", testCoreVersion)
}
