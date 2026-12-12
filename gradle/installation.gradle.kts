import groovy.json.JsonOutput
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.tasks.TaskProvider
import org.gradle.jvm.tasks.Jar
import java.security.MessageDigest

// 直接消费 GTNH 发布插件的正式混淆制品，不从 build/libs 猜测最新文件。
@Suppress("UNCHECKED_CAST")
val minerRelease = extensions.extraProperties.get("publishableObfJar") as TaskProvider<out Jar>
val minerArchive = minerRelease.flatMap { it.archiveFile }
val minerVersion = project.version.toString()
val hostVersion = providers.gradleProperty("uilibVersion").get()
val coreVersion = providers.gradleProperty("uilibCoreVersion").orElse(hostVersion).get()
val platformVersion = providers.gradleProperty("uilibPlatformVersion").orElse(hostVersion).get()
val expectedVersions = mapOf(
    "core" to coreVersion,
    "gl-renderer" to platformVersion,
    "font-adapter" to platformVersion,
    "minecraft-host" to hostVersion
)
val consumedArtifacts = listOf("compileClasspath", "runtimeClasspath").map { name ->
    configurations.named(name).get().incoming.artifactView {
        componentFilter { id ->
            id is ModuleComponentIdentifier && id.group == "asia.quanhuzeyu.uilib" && id.module in expectedVersions
        }
    }.artifacts.resolvedArtifacts.map { resolved ->
        resolved.map { artifact ->
            val id = artifact.id.componentIdentifier as ModuleComponentIdentifier
            mapOf("group" to id.group, "module" to id.module, "version" to id.version,
                "source" to artifact.file.canonicalPath)
        }
    }
}
val manifestFile = layout.buildDirectory.file("install-manifest.json")

tasks.register("installManifest") {
    val releaseArchive = minerArchive
    val selectedVersion = minerVersion
    val selectedDependencies = expectedVersions
    val resolvedInputs = consumedArtifacts
    val outputFile = manifestFile
    group = "distribution"
    description = "冻结 Miner 正式发行 Jar 与实际消费的 UILib Maven 组合"
    // 本地联调只冻结实际制品。完整 build 和 CI 仍各自运行 check。
    dependsOn(minerRelease)
    inputs.property("minerVersion", minerVersion)
    inputs.property("uilibVersions", expectedVersions)
    inputs.file(minerArchive)
    consumedArtifacts.forEachIndexed { index, artifacts ->
        inputs.files(artifacts.map { resolved -> resolved.map { it.getValue("source") } })
        inputs.property("coordinates$index", artifacts)
    }
    outputs.file(manifestFile)
    doLast {
        fun sha256(file: java.io.File): String {
            val hash = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(8192)
                var count = input.read(buffer)
                while (count != -1) {
                    hash.update(buffer, 0, count)
                    count = input.read(buffer)
                }
            }
            return hash.digest().joinToString("") { "%02x".format(it) }
        }
        val dependencies = resolvedInputs.flatMap { it.get() }.distinct().map { identity ->
            val module = identity.getValue("module")
            val version = identity.getValue("version")
            val file = java.io.File(identity.getValue("source"))
            val classifier = if (module == "minecraft-host") "development-java8" else "java8"
            require(version == selectedDependencies.getValue(module)) { "实际 UILib 版本与声明不同：$identity" }
            require(file.name == "$module-$version-$classifier.jar") {
                "安装清单要求原始 Java8 Maven 制品：$file"
            }
            identity + mapOf("classifier" to classifier, "sha256" to sha256(file))
        }.sortedBy { it.getValue("module") }
        require(dependencies.map { it.getValue("module") }.toSet() == selectedDependencies.keys
            && dependencies.size == selectedDependencies.size) {
            "安装清单需要唯一的 Core、Platform 和宿主 Maven 制品，请显式配置 uilibRepository"
        }
        val archive = releaseArchive.get().asFile
        require(archive.name == "qz_miner-$selectedVersion.jar") { "Miner 正式发行名称不符：$archive" }
        val manifest = mapOf("schemaVersion" to 1, "component" to "miner", "host" to "legacy",
            "version" to selectedVersion, "files" to listOf(mapOf("source" to archive.canonicalPath,
                "name" to archive.name, "sha256" to sha256(archive))), "dependencies" to dependencies)
        val output = outputFile.get().asFile
        output.parentFile.mkdirs()
        output.writeText(JsonOutput.prettyPrint(JsonOutput.toJson(manifest)) + "\n", Charsets.UTF_8)
    }
}
