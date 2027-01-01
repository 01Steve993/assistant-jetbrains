# 1.0 独立验收样本

首个候选包冻结后编写这批工程。此后修复的工程问题和评分检查变更记录在[对照协议](README.md)中。只有 72 个独立任务，三个试次分别重建对话，不把重复作答视为新的独立任务。每类有 Java、Kotlin、Python 各四题，每语言每类预标两个普通、两个高风险。风险标签由评测器持有，不提供给选模或推理。它与产品对真实请求推断的风险可能不同。

其中 24 项依据公开缺陷记录抽象行为。链接指向启发该场景的记录。代码、应用接口、正反例与边界由本项目独立编写，避开第三方实现及真实业务数据。其余 48 项是专门覆盖语言行为、调用图、同包约定和 API 迁移的合成工程。所有题均为受控小工程，不属于上游补丁复现或外部独立测评。无法排除模型训练时见过相似概念。

- 在开发卷、先前验收卷和老回归共 496 题之外，按项目、符号、意图、代码骨架和解法交叉检查。按标识符与字面量归一后检查高相似实现，剔除相邻求和、单行 CSV 解析、到期过滤、溢出饱和相加和相邻下降计数等近邻。保留了结构相近但语义不同的场景，例如有序集合删除和键排序，及 Java 分支表达式与常规静态导入。短函数的文本相似度不能单独证明同源。
- 每道编辑题都有允许的写入集合、参考改动、故障改动和隐藏行为断言。每道纠错题另有可见的失败测试，首先验证它确实能在初始工程上失败。公开用例只披露其中一项，禁止改动测试文件。重构同时调用服务接口和调用方，并检查委托。风格约束使用 Python AST 或去掉字符串、注释的 JVM 源码片段，属于结构判断，仍可能漏识别等价写法。
- 问答题执行语言实现核对期望值，检查类型和声明行。检索题核对实际声明与直接调用的精确位置。两者还要求对应源码行确实进入过模型请求。参考应过、错误答案应失败。受信任的自检可批量编译，模型生成的改动按任务在独立受限进程里判分。编译错误和断言失败分别统计。
- 宿主只把任务、可见历史和相关工程内容交给插件，外部评分信息留在评测器。每个版本、每个试次使用相同的分卷工程树。每项任务只生成提案，验证时按该项自己的源文件集生成临时工程，不共享修改。相同来源的公开问题按上游仓库聚类，其余按独立任务聚类。抽样区间描述本批波动，无法外推到真实用户或整座仓库。

样本与判分器见 [release_bank.py](../../tests/eval/routing/release_bank.py)、[routing_checks.py](../../tests/eval/routing_checks.py) 和 [test_acceptance.py](../../tests/eval/test_acceptance.py)。

## 缺陷修复

|场景|风险|核对行为|来源或构造依据|
|---|---|---|---|
|`py-columns`|普通|参数表末尾分隔符误生成空参数|[pytest #14125](https://github.com/pytest-dev/pytest/pull/14125)|
|`py-sniff-record`|高|探测分隔符时混入引号内的噪声|[cpython #154867](https://github.com/python/cpython/pull/154867)|
|`py-duration`|高|大时间量与微秒尾数混合产生浮点舍入|[cpython #160807](https://github.com/python/cpython/pull/160807)|
|`py-caption-wrap`|普通|长词换行时多余空白残留在行尾|[cpython #139070](https://github.com/python/cpython/pull/139070)|
|`kt-dsl-escape`|高|模板 DSL 中嵌套转义破坏源字符串|[kotlinx-datetime #664](https://github.com/Kotlin/kotlinx-datetime/pull/664)|
|`kt-peek-loop`|高|多次探测迭代器意外跳过记录|[kotlinx.serialization #2268](https://github.com/Kotlin/kotlinx.serialization/pull/2268)|
|`kt-wire-headers`|普通|多值请求头被单值映射覆盖|[ktor #5113](https://github.com/ktorio/ktor/pull/5113)|
|`kt-negative-tag`|普通|负枚举码被当作数组位置|[kotlinx.serialization #2400](https://github.com/Kotlin/kotlinx.serialization/pull/2400)|
|`java-wide-decimal`|普通|按 UTF-16 码元判断遗漏增补平面数字|[commons-lang #1729](https://github.com/apache/commons-lang/pull/1729)|
|`java-range-clamp`|高|截取终点饱和计算前加法溢出|[commons-lang #1699](https://github.com/apache/commons-lang/pull/1699)|
|`java-union-flag`|普通|批量并入集合返回最后一项的变更标志|[commons-collections #726](https://github.com/apache/commons-collections/pull/726)|
|`java-mark-bounds`|高|重置读取流时计数器没有回到书签|[commons-io #965](https://github.com/apache/commons-io/pull/965)|

## 测试失败后的纠正

|场景|风险|核对行为|来源或构造依据|
|---|---|---|---|
|`py-platform-gap`|普通|平台版本断代时枚举了未发布的标签|[packaging #1647](https://github.com/pypa/packaging/pull/1647)|
|`py-preview-set`|高|不同预发布策略的集合不能直接求差|[packaging #1306](https://github.com/pypa/packaging/pull/1306)|
|`py-fixture-graph`|高|覆盖配置丢失传递依赖和共享节点顺序|[pytest #14369](https://github.com/pytest-dev/pytest/pull/14369)|
|`py-expiry`|普通|缓存失效通知没有按完整作用域淘汰旧值|[requests #1290](https://github.com/psf/requests/pull/1290)|
|`kt-ordered-prune`|普通|批量剔除后有序集合遍历顺序变化|[kotlinx.collections.immutable #251](https://github.com/Kotlin/kotlinx.collections.immutable/pull/251)|
|`kt-null-override`|高|显式 null 误触发权限默认配额|[kotlinx.serialization #2456](https://github.com/Kotlin/kotlinx.serialization/pull/2456)|
|`kt-period-sign`|高|全局负号漏乘日期的部分分量|[kotlinx-datetime #534](https://github.com/Kotlin/kotlinx-datetime/pull/534)|
|`kt-url-empty-parts`|普通|对象存储路径中的空分段被丢弃|[ktor #4426](https://github.com/ktorio/ktor/pull/4426)|
|`java-utf-offset`|高|多字节分隔符造成下列起点偏移|[commons-csv #613](https://github.com/apache/commons-csv/pull/613)|
|`java-centered-pairs`|高|大基值样本均值出现溢出和提前取整|[commons-math #372](https://github.com/apache/commons-math/pull/372)|
|`java-word-boundary`|普通|段落换行未被识别为分词边界|[commons-text #754](https://github.com/apache/commons-text/pull/754)|
|`java-suppressed`|普通|资源关闭异常覆盖原始失败|[commons-io #949](https://github.com/apache/commons-io/pull/949)|

## 跨文件检索

|场景|风险|核对行为|来源或构造依据|
|---|---|---|---|
|`py-decorated-jobs`|普通|请查找注册任务的装饰器使用点|`decorator factory`|
|`py-resource-scope`|高|检查共享写入锁的作用范围|`context manager`|
|`py-computed-key`|高|核对租户命名空间拼接风险|`formatted expression`|
|`py-yield-chain`|普通|确认哪些适配层会实际展开分页|`generator delegation`|
|`kt-receiver-clash`|高|检查持久化频道的扩展函数接收者|`Kotlin member dispatch`|
|`kt-annotation-value`|普通|确认标签分组被用于哪些集合操作|`Kotlin named argument`|
|`kt-token-fallback`|高|梳理写权限票据缺省值和刷新点|`Kotlin companion and local shadow`|
|`kt-lazy-description`|普通|检查延迟构造的标题文案|`Kotlin lazy and template`|
|`java-handler-catch`|普通|找出被拒记录的处理位置|`Java multi catch`|
|`java-nested-codec`|高|核验用户唯一标识的规范化边界|`Java nested class import`|
|`java-future-copy`|高|查明归档写入的异步入口|`Java executor callbacks`|
|`java-branch-fallback`|普通|请查清主题值转换发生在哪些分支|`Java switch expressions`|

## 工程问答

|场景|风险|核对行为|来源或构造依据|
|---|---|---|---|
|`py-folded-keys`|普通|多重集合一元正号删除非正值并保持首次出现次序|`collections.Counter`|
|`py-queue-capacity`|普通|定长双端队列头插入后旋转|`collections.deque`|
|`py-cursor-groups`|高|分组消费共享游标使结算批次提前耗尽|`itertools.groupby`|
|`py-nested-views`|高|分层账本映射读穿透与局部写入|`collections.ChainMap`|
|`kt-overlap-tail`|普通|有交叠的末尾短窗口仍被输出|`kotlin.text.windowed`|
|`kt-builder-alias`|普通|可变构造器别名原地反转与字符串快照不同步|`kotlin.also`|
|`kt-strict-pass`|高|审计序列提前短路仍消费第一条界外记录|`kotlin.sequences.takeWhile`|
|`kt-merge-collision`|高|身份规范化后键冲突覆盖值但未改变顺序|`kotlin.collections.associate`|
|`java-boxed-remove`|普通|装箱重载按值删除再按索引删除|`java.util.ArrayList.remove`|
|`java-duration-parts`|普通|负毫秒时间被规范到前一整秒|`java.time.Duration`|
|`java-alias-write`|高|修改脱敏清单视图同步改变原始记录|`java.util.List.subList`|
|`java-quota-merge`|高|配额合并返回空值导致重新创建条目|`java.util.Map.merge`|

## 同包风格

|场景|风险|核对行为|来源或构造依据|
|---|---|---|---|
|`py-equal-keys`|普通|有序重复项计数使用同包标准库二分边界|`package convention · key_span`|
|`py-cheap-slots`|普通|最便宜的记录按成本稳定取前几项|`package convention · premium_slots`|
|`py-money-round`|高|退款要求保留十进制量化与明确半分舍入|`package convention · hold_parts`|
|`py-guard-index`|高|首个未经授权位置采用短路生成器索引|`package convention · first_granted`|
|`kt-grouped-letters`|普通|同包标签统计使用惰性分组与计数|`package convention · trailingCounts`|
|`kt-error-spans`|普通|错误码集合沿用正则匹配序列连接|`package convention · notices`|
|`kt-bucket-load`|高|峰值余额必须包含入账前的零基线|`package convention · chargeTroughs`|
|`kt-base-grants`|高|授权键的插入去重使用同包的列表构建器|`package convention · revokedGrants`|
|`java-partial-future`|普通|尾字母回退使用可选链的缺省值|`package convention · firstLetter`|
|`java-nested-join`|普通|路径成组输出沿用内置连接器的首尾包围符|`package convention · queryGroup`|
|`java-stock-snapshot`|高|可售库存要求只统计指定窗口内的位图快照|`package convention · occupiedSeats`|
|`java-masked-bits`|高|恢复权限的全位校验需保留同包中间变量|`package convention · canPreview`|

## 跨文件重构

|场景|风险|核对行为|来源或构造依据|
|---|---|---|---|
|`py-named-increment`|高|订单调整项拆为具名折扣及运费|`API contract · named-increment`|
|`py-decoded-pairs`|普通|标题从纯值迁移为二元组|`API contract · decoded-pairs`|
|`py-counter-input`|普通|计数器替代重复标签序列|`API contract · counter-input`|
|`py-tenant-view`|高|默认角色由透传改为显式缺失|`API contract · tenant-view`|
|`kt-event-pair`|普通|最早事件改为携带原始下标|`API contract · event-pair`|
|`kt-resize-threshold`|普通|分片大小由硬编码改为显式参数|`API contract · resize-threshold`|
|`kt-risk-sum`|高|合计结果扩宽并将截断留给展示层|`API contract · risk-sum`|
|`kt-signed-action`|高|布尔状态演进为显式拒绝和待审|`API contract · signed-action`|
|`java-ext-opt`|普通|无扩展名用可选值表达|`API contract · ext-opt`|
|`java-direction-flag`|普通|排序方向拆分为调用端选择|`API contract · direction-flag`|
|`java-value-bounds`|高|校验区间改为闭区间记录并保留禁用状态|`API contract · value-bounds`|
|`java-overdraw-hook`|高|透支策略作为回调从调用端传入|`API contract · overdraw-hook`|
