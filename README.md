# Qz-Miner

在 Minecraft 1.7.10 / Forge 中连锁挖矿、按区域采集，或对一片方块执行交互。部分模组还提供专用模式。

## 下载与安装

GTNH 玩家请按整合包版本选择 [矿工组合包](https://github.com/QuanhuZeYu/Qz-GTNH#下载)。关闭游戏，移出旧版矿工和配套运行库，把组合包中 `mods` 目录下的全部 JAR 放入实例的 `mods`。

单独下载时，按 [Miner 版本说明](https://github.com/QuanhuZeYu/Qz-Miner/releases) 选择游戏 JAR 和配套的 UILib 完整 ZIP。在 GTNH 中还需配套的 Compat。解压 ZIP 并一起更新其中的所有 JAR，多个 Qz 模组共用一套运行库。联机时，客户端与服务端使用同一组合。

## 第一次使用

1. 拿起能采集目标方块的工具，按住 `~` 所在键位并挖掘。可以在游戏的按键设置中改键。
2. 按住连锁键滚动滚轮切换子模式，再按住潜行键滚动可切换主模式。各主模式记住上次的子模式。打开界面时滚轮照常操作界面。
3. 默认只使用启动本轮的手持工具，工具失效后结束连锁。要自动续挖，在设置中选择备用工具模式并填写工具池。服务器可以关闭工具借用，优先列表只对已授权的工具排序。

## 配置与规则

配置文件位于 `config/qz_miner.yaml`。服务端权限等级 4 可使用 `/qzminer config list|get|set|reload`。设置界面支持按名称或路径搜索、数值和 HEX 编辑及错误定位。HUD 子页的更改先写入草稿，保存主设置后才写入文件。

`server.objectRules` 管理服务器排除项，`player.objectRules` 支持按原始种子联动和追加排除。每条规则填写用途、操作范围和 selector 成员。重叠联动可合并，排除优先。修改规则在后续连锁中生效。升级旧配置时，请把 `client.objectGroups` 改写为新规则。格式有误时保留原文件并报告错误。

## 从源码构建

保留完整 Git 历史和标签。默认按 GTNH `2.9.3` 编译，游戏包使用 Java 8 字节码。复核旧版开发依赖时，可给 Gradle 传入 `-PgtnhVersion=2.9.0` 等完整版本号。运行时同一份 Miner JAR 按宿主能力选择适配，无需为不同整合包重新编译。

[gradle.properties](gradle.properties) 分别锁定 UILib 的 Core、Platform 和 Minecraft 宿主版本。

- 使用 Git 开发坐标时，运行 `node tools/uilib-baseline.mjs --repository build/ci/baseline-maven`。将输出的 `QZ_BASELINE_REPOSITORY` 值传给 Gradle 的 `-PuilibRepository=<URI>`。
- 使用发行坐标时，运行 `python3 -X utf8 tools/release-maven.py uilib gradle.properties build/qz/releases`。把输出目录转为 `file:` URI 后传给相同参数。
- 已有配套的 Maven 仓库时，可直接设置 `UILIB_REPOSITORY`。分支 CI 默认按声明准备依赖，发布流程默认使用正式 Maven ZIP。

运行 `./gradlew versionInfo build installManifest` 构建并生成 `build/install-manifest.json`。版本由 Git 派生，开发构建带提交信息，未提交的变更带内容指纹。

当前开发分支使用 `qz_miner_v2` 通道。对端未注册该通道时，矿工不会发送业务消息。正式发布需进入新的 minor 版本区间。在干净的附注标签上运行 `./gradlew verifyReleaseVersion -PreleaseTag=<tag>` 预检。

[正式规格](specs/README.md) · [协作说明](AGENTS.md)
