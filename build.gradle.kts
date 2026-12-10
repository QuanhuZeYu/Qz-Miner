plugins {
    id("com.github.ElytraServers.elytra-conventions") version("v1.1.2")
    id("com.gtnewhorizons.gtnhconvention")
}

// tag 提交直接使用 tag 名，后续提交由 Git 自动追加距离与哈希。
val buildVersion = providers.exec {
    commandLine("git", "describe", "--tags", "--match", "[0-9]*.[0-9]*.[0-9]*")
}.standardOutput.asText.map { it.trim() }.get()
version = buildVersion
extra["modVersion"] = buildVersion

apply(from = "gradle/network-version.gradle.kts")
apply(from = "gradle/shaders.gradle.kts")

// 既有全量 mesh 容量验证使用独立测试堆上限。
tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach {
    maxHeapSize = "2g"
    systemProperty("qz.uilib.version", providers.gradleProperty("uilibVersion").get())
}
