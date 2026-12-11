# Qz-Miner

面向 Minecraft 1.7.10 / Forge / GTNH 的连锁挖矿模组，提供 CHAIN、AREA、INTERACT 与按可选 Mod 注册的 SPECIAL。

- 版本由 Git tag 自动派生；运行基线为 GTNH `2.9.0`、Java 8 字节码。
- 依赖：同版本的 Qz-UILib 5.0 制品；Core 与字体适配 Java 8 经 Maven，Minecraft 1.7.10 宿主经正式 Release 或显式 Maven。发布包不内嵌，由整合包独立安装。
- 操作：默认连锁键为 `~` 所在键位，可在按键设置修改；按住连锁键使用当前模式，滚轮切子模式，叠加潜行键切主模式，各主模式记忆子模式。该组合独占滚轮，打开 GUI 时保留原版行为。
- 配置：编辑 `config/qz_miner.yaml`；服务端权限等级 4 可使用 `/qzminer config list|get|set|reload`。
- 工具：默认只用触发本轮的手持工具，失效后结束连锁。需要续挖时，在设置中选择备用工具模式并填写工具池；服务端可关闭借用，优先列表只对已授权工具排序。

对象规则统一使用 `server.objectRules` 与 `player.objectRules`：服务器只作排除约束，玩家可设置原始种子联动或追加排除。每条规则声明用途、操作范围和 selector 成员；联动重叠可合并，排除始终优先。已保存、服务器确认和当前轮采用分别表达，本轮保持启动策略，更新影响后续轮。旧 `client.objectGroups` 格式退出；升级配置需明确改写，非法文档保留原文并报错。

当前分支消费尚未发布的 UILib `5.0.0-beta5-miner-ui2`。仓库优先使用 `-PuilibRepository=<Maven URI>` 或 `UILIB_REPOSITORY`，工作站默认依次发现根 `.local/maven`、`build/uilib-maven`、`build/maven`；Core、Platform 与 Minecraft 宿主须已按所选同版发布到该仓。外部 CI 必须配置仓库变量 `UILIB_REPOSITORY`，单独检出也可显式传入相同参数。配置页提供数值/HEX 编辑、名称/路径搜索和错误定位，保存更改后可继续编辑；HUD 子页应用回同一草稿，主设置保存时才落盘。规则成员支持 canonical 文本编辑。当前新业务通道为 `qz_miner_v2`，对端未注册时不发送业务消息；正式发布须使用新的 minor 区间，构建版本仍由 Git 唯一派生。

`./gradlew versionInfo` 显示实际构建版本；数字 tag 后的提交由 Git 派生距离与哈希，dirty 构建附内容指纹，无数字 tag 使用 `0.0.0-dev-g<sha>`。正式发布先执行 `./gradlew verifyReleaseVersion -PreleaseTag=<tag>`，要求 clean、精确 annotated 数字 tag；自身版本统一消费 Git 结果。

合同与验收边界见[正式规格](<specs/README.md>)；协作入口见 [AGENTS](<AGENTS.md>)。
