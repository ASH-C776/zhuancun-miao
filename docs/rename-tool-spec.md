# 批量重命名工具 · 设计与契约（SPEC）

> 版本：v1.0（2026-12-11）
> 对应 App：转存喵（`D:\Doubao\zhuancunmiao`），基线 v0.16.4
> 状态：已评审，进入实现

---

## 1. 目标

给用户一个「不进任务、不新建任务」就能对网盘里**已经存在的**剧集目录批量规范化的入口。流程固定三步：**选目录 → 选命名规则 → 预览并执行**。

不做的事（硬边界，和任务改名口径保持一致）：

- 只改文件名，**不移动、不新建、不删除**任何文件或目录；
- **不改目录名**（季号以文件所在目录为准）；
- 目标名已被别的文件占用 → 记冲突，跳过，不覆盖；
- 解析不出集号 → 跳过不猜；
- 同一批里两个文件算出同一个新名 → 全部记冲突。

---

## 2. 底栏与入口

### 2.1 底栏变更

| 位置 | 变更前 | 变更后 |
| --- | --- | --- |
| 1 | 任务 | 任务 |
| 2 | 添加 | 添加 |
| 3 | 日志 | **文件** |
| 4 | 设置 | 设置 |

- 只替换第 3 格，前两位不动，减少肌肉记忆成本。
- 文案保持两字节奏（`AppTabBar` 注释约定），所以用「文件」而不是「重命名」。
- 图标沿用 material-icons-core：`Icons.Filled.Edit`（未引入 icons-extended，`Folder` / `DriveFileRenameOutline` 不可用）。

### 2.2 日志去哪了

- 移到**任务页顶栏右侧**图标按钮，图形继续用 `Icons.Filled.List`（与旧 tab 图标一致，零学习成本）。
- 当存在「最近一次运行失败」时显示红点。
- `RunLogScreen` 从 tab 页面降级为二级页：**去掉底部 AppTabBar**，顶栏加返回箭头。

---

## 3. 分层

```text
RenameToolScreen（UI，单页四步）
        │ 只读 state / 只发 intent
        ▼
RenameToolViewModel（步骤状态机 + 调 RenameCore）
        │
        ▼
RenameCore（纯业务：扫描 / 算名 / 冲突 / 执行）
        │
        ├── RenameEngine.applyRule（单条规则，纯函数，不动）
        ├── FileNameContext / EpisodeKey（解析，不动）
        └── CloudDriveAdapter.renameFile（网络）
```

`RenamePass`（任务改名）改成 `RenameCore` 的薄壳，只负责把 `TaskEntity` 翻译成参数 + 写 `RunRecordEntity`。

### 3.1 RenameCore 接口

```kotlin
package com.ashchan.cloudsaver.rename

class RenameCore(
    private val adapter: CloudDriveAdapter,
    private val rule: RenameRule,
) {
    /** 递归扫描 + 算新名，不落地任何改名 */
    suspend fun plan(
        rootFid: String,
        rootDirNames: List<String> = emptyList(),
        showName: String,
        seasonOverride: Int? = null,
        maxDepth: Int = DEFAULT_MAX_DEPTH,
        onPhase: (String) -> Unit = {},
    ): Plan

    /** 执行选中条目；返回逐条结果 */
    suspend fun execute(
        plan: Plan,
        onlyFids: Set<String>? = null,
        onProgress: (done: Int, total: Int) -> Unit = {},
    ): ExecResult
}
```

### 3.2 数据结构

```kotlin
data class Plan(
    val rootFid: String,
    val entries: List<PlannedFile>,   // 全部扫描到的视频
    val skippedNoEpisode: Int,        // 解析不出集号
    val skippedNoRuleMatch: Int,      // 规则没命中
)

data class PlannedFile(
    val dirFid: String,
    val dirNames: List<String>,
    val file: DriveFile,
    val newName: String?,             // null = 不改（已正确 / 冲突 / 无法处理）
    val status: PlanStatus,
    val note: String? = null,         // 冲突原因等
)

enum class PlanStatus {
    WILL_RENAME,   // 可改，默认勾选
    ALREADY_OK,    // 新旧同名
    CONFLICT,      // 目标名占用 / 同批撞名
    NO_EPISODE,    // 解析不出集号
    NO_RULE,       // 规则不匹配
    UNRESOLVED,    // 占位符解析失败
}

data class ExecResult(
    val renamed: List<Pair<String, String>>,  // fid to 新名（成功）
    val failures: List<String>,
) {
    /** 供「撤销本次」使用：fid to 原文件名 */
    val undoList: List<Pair<String, String>>
}
```

### 3.3 参数口径

| 参数 | 来源（任务） | 来源（工具） |
| --- | --- | --- |
| `rootFid` | `task.saveFid` + 定位剧名目录 | 用户选中的目录 fid |
| `rootDirNames` | 季目录名列表（指定季时） | 面包屑父目录名 |
| `showName` | `task.name`（含 tmdb 后缀规则） | 默认取选中目录名，用户可改 |
| `seasonOverride` | `task.seasonNo` 对应的季 | 自动 / 用户指定 |
| `maxDepth` | 3 | 3 |

补零宽度：按**同目录**内的最大集号位数决定，最少 2 位（沿用 `RenamePass` 现有逻辑）。

---

## 4. 页面状态机

单页、四步、状态在 ViewModel（切 tab 不丢）：

```kotlin
data class RenameToolState(
    val step: Int = 0,                  // 0 选目录 / 1 规则 / 2 预览 / 3 结果
    val drive: DriveType? = null,
    val crumbs: List<DriveFile> = emptyList(),   // 面包屑，最后一个是当前目录
    val dirs: List<DriveFile> = emptyList(),     // 当前目录下的子文件夹
    val loading: Boolean = false,
    val error: String? = null,

    val ruleKey: String? = null,
    val showName: String = "",
    val season: Int? = null,

    val plan: Plan? = null,
    val selected: Set<String> = emptySet(),
    val running: Boolean = false,
    val progress: Pair<Int, Int>? = null,
    val execResult: ExecResult? = null,
)
```

返回键：3 → 2 → 1 → 0 → 任务页；执行中禁止返回。

### 4.1 各步 UI

**第 0 步 · 选目录**

- 顶部网盘 chips（只列已登录网盘，未登录给「去设置登录」空状态）。
- 面包屑：`我的网盘 / 剧名 / Season 2`，点击任意一级跳回。
- 列表：只显示文件夹，行尾显示「N 个视频」可选（首版不做，避免每行发一次请求）。
- 底部按钮「下一步」，未选目录时禁用。

**第 1 步 · 规则与参数**

- 规则下拉：`RuleStore.loadRules().filter { it.enabled && it.mode == RENAME }`，默认选中上次用的（`RenameToolPrefs`），否则第一条。
- 剧名输入：默认 `crumbs.last().name`，自动去掉尾部 ` tmdb-12345`。
- 季号：`自动（按目录名）` / `S1..S20` 指定。
- 提示条：说明「只改文件名，不改目录、不移动文件」。

**第 2 步 · 预览**

- 统计条：`共 N · 将改 M · 已正确 K · 冲突 C · 无法识别 U`。
- 列表行：`原文件名` → `新文件名`，冲突/无法识别置灰且不可勾选。
- 顶部全选/全不选。
- 底部按钮：`执行 M 个`，点击弹二次确认。

**第 3 步 · 结果**

- 成功 M / 失败 F，失败项可「重试失败项」。
- 「撤销本次」：按 `undoList` 倒着改回原名，冲突则跳过并提示。

---

## 5. 复用与不改动

| 模块 | 处理 |
| --- | --- |
| `rename/RenameEngine` | 不动，直接调 `applyRule` |
| `rename/FileNameContext` | 不动 |
| `data/EpisodeKey`、`data/SeasonParser` | 不动 |
| `transfer/RenamePass` | 改为调用 `RenameCore`，对外行为不变 |
| `core/adapter/CloudDriveAdapter.renameFile` | 不动 |
| `drive/DriveSession` | 工具页每次操作前 `ensure(drive, store)` |

并发与重试沿用现有参数：并发 2、4 次重试、限流退避 2.5s×尝试次数。

---

## 6. 边界用例

1. 目录里全是电影（无集号）→ 预览显示「无法识别 N」，执行按钮禁用并提示改用电影规则（首版只做剧集）。
2. 目录里同时有 `01.mp4` 和 `1.mp4` → 都算第 1 集，撞名，两条都记冲突。
3. 整体移位 `01→02、02→03` → 不算冲突（沿用 `plannedAway` 逻辑）。
4. 目标名与某个**不会被改**的已有文件同名 → 冲突。
5. 规则没命中（例如文件名无扩展名）→ `NO_RULE`，跳过。
6. `{TASKNAME}` 为空 → 提示「请填写剧名」，不进入预览。
7. 执行中掉网 → 该条失败入 `failures`，不中断整批。
8. 目录深度超过 3 层 → 保留节点不展开（与任务一致）。
9. 未登录 / 凭证过期 → `DriveSession.ensure` 抛错，页面显示「登录已失效，请到设置重新登录」。
10. 光鸭连续改名触发限流 → 退避重试，仍失败记失败项。

---

## 7. 验收

- [ ] 底栏为 任务 / 添加 / 文件 / 设置，日志从任务页顶栏进入并可返回。
- [ ] 文件页可选目录、切网盘、面包屑回退。
- [ ] 预览结果与任务改名一致（同一目录、同一规则、同一剧名）。
- [ ] 冲突、无法识别置灰不可执行。
- [ ] 执行后可撤销本次。
- [ ] 任务改名功能回归：跑一次任务的 `RenamePass`，行为与 v0.16.4 一致。