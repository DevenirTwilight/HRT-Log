# 原机加密数据打开失败：无损定位检查点

当前不是修复完成，也没有证据证明原数据或密钥丢失。用户确认最新版、同一手机此前可打开；一次强行停止后仍失败。原有错误文本不足以区分Keystore、包装认证、数据库打开/迁移和其他初始化故障。

## 已完成的有限改动

- 在原始异常cause之外保留固定失败阶段，仅输出allowlist类别，绝不显示异常文本、SQL、路径、alias、标识或医疗记录。
- 只有真实UserManager未解锁才提示设备解锁；其它打开失败不再误导为解锁/密钥丢失，保留显式新会话重开。
- 失败继续撤权；已提交的资料库切换终端消息不会被晚到错误降级；不生成新key、不覆盖或删除原库，不改Schema/密文/备份协议。
- 原生合成回归检查缺失alias及包装认证失败时，两次重开仍逐字节保留数据库/包装文件，并且不重建alias。

## 新增原件保护（不是手机根因已确认）

原实现有两个可证实的不安全初始化分支：已有wrap但数据库缺失/零字节，Room可能创建空库；root没有文件但alias还在时，freshAlias=false可能重新生成并覆盖旧alias。现在均明确拒绝，保留主库/WAL、wrap和原key。仅真正全新、没有历史key和文件的命名空间允许生成key。

合成原生用例先把已提交测试原件暂移到私有保留位置，检查两条拒绝路径不创建替代文件/alias，再放回逐字节相同的原件并重新读取原药物；由此验证原非导出Keystore key没有被同名替换，而不只是alias名称仍存在。该用例已编译，仍待真实API执行。现有missing-key、broken-wrap和正常WAL/重开回归全部保留。

## 本地证据

独立JDK21、API37.0/BT37.0.0；目标命令：`gradle robolectricJars :core:data:testDebugUnitTest --tests '*StorageOpenDiagnosticTest' --tests '*KeyBoundaryTest' :app:testFullDebugUnitTest --tests '*RuntimeLibrarySessionTest' -ProbolectricDir=build/robolectric-jars --no-parallel --max-workers=2`。首轮5m45s SUCCESS，11 PASS/0FAIL/0SKIP；加入原件保护后第二轮57s SUCCESS，12 PASS/0FAIL/0SKIP；最终原XML同目录。设计守卫61 PASS；四语XML结构PASS；`compileDebugAndroidTestKotlin`28s SUCCESS仅证明编译。最初wrapper直连被拒绝、第二次宿主JRE缺JAVA_COMPILER，均发生在测试执行前；已通过继承代理、独立完整JDK解决，不将它们伪称产品失败或测试PASS。

## 尚未通过的用户故障验收

精确手机失败阶段仍缺失，当前手机无法打开的根因未确认。没有直接访问手机、真实数据库或密钥，不凭泛化文字实施绕过/生成替代key。原生新增用例及最终SHA CI待结果；真机故障修复、覆盖更新恢复原数据、系统更新与迁移保持可用性均未验证。

首次实现的wrapping配置(038db9bff3)已使用AES-GCM、256-bit和`setUserAuthenticationRequired(false)`；不存在已证实的“切换指纹就应丢弃DB密钥”策略。SQLCipher4.10 factory字节码确认持有传入password引用，现有连接生命周期保留key的修复不得回退。

普通和完整恢复目前仍依赖能打开当前root，不将故障页旧文案误认作独立灾难恢复能力。若最终证明确实失去原Keystore解包能力，不能用签名证书替代本地数据密钥；应保留原件并验证可用密码备份，不能以空库或重置宣称成功。不得把本候选签名/公开发布为“原数据已恢复”。

7b8bea3的unsigned定位预览在发现上述原件保护缺口后主动取消（exit143，未签名/交付），不是安装包验收PASS，不占用正式交付编号45。
