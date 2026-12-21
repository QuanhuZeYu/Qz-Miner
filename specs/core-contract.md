# 核心职责与边界

状态：正式规格。统一对象规则使用新的业务协议代际，正式发布须进入新的 minor 区间；开发制品仍只由 Git 派生自身版本。

版本唯一来源为 Git tag：tag 提交使用 tag 名，后续提交由 Git 派生提交距离与哈希。构建、CI、包名和模组内版本统一消费该值，不接受环境变量或硬编码版本覆盖。

## 职责

Miner 维护 CHAIN / AREA / INTERACT / SPECIAL 的业务、服务端执行权威、网络、掉落及宿主接入；Qz-UILib 提供通用配置与 UI 能力。依赖只从 Miner 指向 UILib，业务不得复制通用框架或绕开已有抽象。

开发基线为 Minecraft 1.7.10 / Forge、GTNH 2.9.3、Java 8 字节码。UILib 5.0 的 Core 与 Platform 经明确 Java 8 Maven 坐标消费，Minecraft 1.7.10 宿主经正式 Release 或显式 Maven。构建不读取上游源码或 classes，发布包不内嵌 UILib。内部开发组合以 `uilibCoreVersion`、`uilibPlatformVersion`、`uilibVersion` 分别锁定 Core、共享绘制/字体和宿主的实际 Git 派生版本；缺少独立声明时沿原共同版本 fallback。涉及新公共能力时同步所需消费方和装配，FML 运行依赖下界由实际消费的宿主版本生成，同 major 后续版本沿 Maven 区间接受；各仓不伪造同版制品。正式 Release 仍由用户或 CI 执行。

世界、worker、掉落与事务边界归[挖矿生命周期](<mining-lifecycle.md>)；权威配置与稳定文本归[配置](<configuration.md>)；客户端能力与资源归[客户端接入](<client-integration.md>)。内部类、算法、队列、parser 与事务端口不是第三方 Java API。

## 联机兼容

- 构建从制品的 major.minor 派生 `[X.Y.0-alpha,X.(Y+1).0-alpha)`，写入 `@Mod.acceptableRemoteVersions`，采用 FML 原生 Maven 版本序；不得声明抢占区间的 `@NetworkCheckHandler`。
- 按区间比较 patch、prerelease 与 qualifier，不附加严格 SemVer 字符串 checker；例如 `X.Y` 按 Maven 语义等价于 `X.Y.0`。相邻区间不互通，5.5 与 5.4 拒绝互通。
- 缺少远端 Mod 时保留 FML 原生模组表处理，不以自定义 checker 改写。模组表放行不代表业务能力；当前唯一业务通道为 `qz_miner_v2`，实际连接的远端注册确认前不发送业务消息，不向旧通道降级。
- 正式发布的同一区间保持 packet discriminator/Side、wire framing、ordinal/code/mask 与 schema 兼容；不兼容变更须换 minor 或 major。对象规则改造以新通道明确隔离旧协议，开发期不能依赖尚未创建的发布 tag 来阻止向旧对端发包。未知协议或远端未注册时明确不可用，不猜测旧格式。

## 验收

- 实际制品声明接受自身、接受区间内版本并拒绝边界及旧 major；missing key 与 Maven 等价写法遵循 FML，不能用自造 checker 替代。旧代或缺 Mod 对端不收业务包，当前通道注册、初始规则确认与连接接管均有真实运行证据。
- 完整 build 使用真实 UILib 5.0 制品；dedicated server 的公共类加载不依赖客户端专属类型，可选 Mod 缺失可启动。
- 自动化、静态核验与游戏实机分别报告。mixed-patch、missing client、dedicated server 和真实第三方 Mod 组合须有对应运行证据，build 不代表实机通过。
