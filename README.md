# Qz-Miner

面向 Minecraft 1.7.10 / Forge / GTNH 的连锁挖矿模组，提供 CHAIN、AREA、INTERACT 与按可选 Mod 注册的 SPECIAL。

- 版本由 Git tag 自动派生；运行基线为 GTNH `2.9.0`、Java 8 字节码。
- 依赖：同版本的 Qz-UILib 5.0 制品；Core 与字体适配 Java 8 经 Maven，Minecraft 1.7.10 宿主经正式 Release 或显式 Maven。发布包不内嵌，由整合包独立安装。
- 操作：默认连锁键为 `~` 所在键位，可在按键设置修改；按住连锁键使用当前模式，滚轮切子模式，叠加潜行键切主模式，各主模式记忆子模式。该组合独占滚轮，打开 GUI 时保留原版行为。
- 配置：编辑 `config/qz_miner.yaml`；服务端权限等级 4 可使用 `/qzminer config list|get|set|reload`。
- 工具：默认只用触发本轮的手持工具，失效后结束连锁。需要续挖时，在设置中选择备用工具模式并填写工具池；服务端可关闭借用，优先列表只对已授权工具排序。

当前分支消费尚未发布的 UILib `5.0.0-beta5-miner-ui2`，构建须显式传入 `-PuilibRepository=<Maven URI>`；Core、Platform 与 Minecraft 宿主先以上述同版发布到该仓。配置页提供数值/HEX 编辑、名称/路径搜索和错误定位，保存更改后可继续编辑；HUD 子页应用回同一草稿，主设置保存时才落盘。对象组成员保留文本 selector 编辑。客户端与服务端统一使用 `5.6.x`；旧工具开关和排序配置保留，升级后的玩家工具策略默认仅手持。

合同与验收边界见[正式规格](<specs/README.md>)；协作入口见 [AGENTS](<AGENTS.md>)。
