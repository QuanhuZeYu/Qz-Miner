// 运行下界与本次正式消费的宿主坐标一致，避免新API仍接受缺少能力的旧宿主。
val uilibRuntimeVersion = providers.gradleProperty("uilibVersion")
val generatedUilibDependencyDir = layout.buildDirectory.dir("generated/sources/uilibDependency/java")
val generateUilibDependency = tasks.register("generateUilibDependency") {
    val selectedVersion = uilibRuntimeVersion
    val outputDirectory = generatedUilibDependencyDir
    inputs.property("uilibVersion", selectedVersion)
    outputs.dir(outputDirectory)
    doLast {
        val version = selectedVersion.get()
        require(version.matches(Regex("[0-9A-Za-z.+_-]+"))) { "非法UILib宿主版本：$version" }
        val major = version.substringBefore('.').toInt()
        val dependency = "required-after:qz_uilib@[$version,${major + 1}.0.0);"
        val packageDir = outputDirectory.get().asFile.resolve("club/heiqi/qz_miner")
        packageDir.mkdirs()
        packageDir.resolve("UilibRuntimeDependency.java").writeText(listOf(
            "package club.heiqi.qz_miner;",
            "",
            "/** 由实际UILib宿主依赖生成的FML运行约束。 */",
            "final class UilibRuntimeDependency {",
            "    static final String VALUE = " + '"' + dependency + '"' + ";",
            "    private UilibRuntimeDependency() {}",
            "}",
            ""
        ).joinToString(System.lineSeparator()))
    }
}
extensions.getByType<org.gradle.api.tasks.SourceSetContainer>().named("main") {
    java.srcDir(generateUilibDependency)
}
