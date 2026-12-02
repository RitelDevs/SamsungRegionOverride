# Samsung Region Override 全项目复审

## 实施结果

恢复服务现按层返回未执行、已提交但结果未知、已确认三种结果。仓库按回执更新物理 SIM 的会话记录。无标记 Network 恢复失败会跳过 Country，已明确跳过的写入不会留下新的恢复债务。新会话重新采集原始值。已验证的同卡记录可随订阅 ID 迁移，名称单独恢复失败时保留名称重试入口。

Country 操作核对本次请求令牌、同卡配置回读及公开 ISO。普通恢复仍使用 Android 提供的整组临时清除，应用在执行前告知影响范围并请求确认。API 29/30 可使用 Network，Country 要求支持相应接口的 Android 12 及以上固件。升级前旧版和外部工具不参与设备会话协调。更新后的两个安装按同一张卡争用持久会话；在拥有会话的安装清除数据或卸载后，丢失的快照无法由另一个安装重建。

界面与通知现绑定已核验的 SIM，区分生效、待核验及仅名称需要恢复的情况。恢复记录提交后同步通知。目标应用的清数据确认框显示包名，重新打开的结果按系统返回分类。发布验收中的运营商网络、双 SIM 隔离、通话及音频仍需在三星真机执行。[用户指南](../README.zh-CN.md) · [发布验收](RELEASING.md) · [仓库集成测试](../app/src/androidTest/java/com/riteldevelopment/carriertestoverride/data/OverrideSessionIntegrationTest.kt)

**修复验证。** 当前源码通过 112 项 JVM 测试，调试 APK 和 Android 测试 APK 构建成功。Lint 报告 0 个错误、15 个警告和 1 条提示。Android 16 模拟器上通过了 20 项 instrumentation 测试，其中 7 项经过实际仓库入口与独立持久化存储，并以电话服务替身检查失败顺序和日志。设备级会话还在启用 SELinux 的模拟器上通过了 7 步跨 shell 进程占用、冲突、释放及移交测试。模拟的调用方 UID 用于验证记录规则，真实工作资料与运营商电话系统仍需真机验收。

## 实施前审查记录

2026-12-02。审查对象为本地 `main` 工作树，基点为 `432ab5a`（`v4.0.1`），包括基点之后尚未提交的修改和新增源码。产品契约来自两份 README、诊断说明和 IMS 调查。以下问题和行号记录修复前的工作树；当前实现的入口见上节。10 月审计中的测试数和 9 月的真机记录属于历史验证。

**建议先修复恢复顺序、逐层写入记录和普通恢复的实际清除范围，再发布当前工作树。** 这三处可使一次标为“恢复”的操作触发新的电话框架写入，或删除其他工具的设置。现有测试可以在这些情况下全部通过。

## 核心行为与产品契约（Spec）

### 1. P1 · 没有本地标记时，Network 恢复失败仍会重载 Country

从“恢复已保存设置”进入无标记确认框，两层开关保持开启。如果缺少原始 MCC/MNC，Network 在参数校验时就会失败。此时 `networkWasLive=false` 仅来自本应用的空记录。`canRecoverIms(false, true, false)` 仍返回 `true`，服务继续清除 Country，并进入 IMS 观察和显示名称恢复。如果旧安装或其他实例留下了 Network 覆盖，Country 重载可能触发使用伪装身份的 IMS 重连。

桌面测试实际经过了 `Network.restore(null) → Country.clear(null) → IMS.registration → display.restore`，终态为 `Layers: 1/2 succeeded`。当本次请求恢复 Network 且这一步失败时，应跳过其后的 Country 重载；下一次恢复需保留可用原值。验收时同时断言 Country 的调用次数为零。[依赖判断](../app/src/main/java/com/riteldevelopment/carriertestoverride/CarrierOverrideUserService.java#L221) · [无标记入口](../app/src/main/java/com/riteldevelopment/carriertestoverride/ui/OverrideViewModel.kt#L491)

### 2. P1 · 已明确跳过的 Network 写入被记为待恢复

双层 Apply 会先为两层都写 `pending`。Country 若在写入前就失败，服务会跳过 Network，却为它返回通用失败标记。仓库把这次 Network 失败保留为 `pending`，下次正常恢复会调用 `setCarrierTestOverride` 写入原始 MCC/MNC。若该设备本来就不支持 Network 写入，恢复还会在这个无关步骤上反复失败，挡住真正需要处理的 Country。

桌面测试观察到 Network 写入 **0 次**，服务仍发出两层失败标记和 `0/2`。应记录“未执行、已提交但结果未知、已确认”三种结果，并为“未执行”恢复操作前的标记，保留此前已经生效的覆盖。进程死亡导致的真实不确定性仍需要 `pending`。[服务分支](../app/src/main/java/com/riteldevelopment/carriertestoverride/CarrierOverrideUserService.java#L110) · [写前记录](../app/src/main/java/com/riteldevelopment/carriertestoverride/data/OverrideRepository.kt#L171) · [持久化转换](../app/src/main/java/com/riteldevelopment/carriertestoverride/data/OverrideStore.kt#L14)

这个差别也影响用户判断。`flags()` 将 pending 折叠进已生效的标志，身份对照卡随即突出“伪装”，通知也使用生效标题。即使已知没有写入，状态栏仍可能显示正在伪装。界面应为“需要恢复、结果未知”提供独立文案，同时保留快捷恢复入口。[状态映射](../app/src/main/java/com/riteldevelopment/carriertestoverride/data/OverrideStore.kt#L135) · [身份对照卡](../app/src/main/java/com/riteldevelopment/carriertestoverride/ui/components/RealVersusDisguise.kt#L91) · [通知标题](../app/src/main/java/com/riteldevelopment/carriertestoverride/data/OverrideNotifier.kt#L146)

### 3. P1 · 普通 Country 恢复会清除同卡其他工具的临时设置

在 AOSP 实现上，普通恢复的最后一步 `overrideConfig(subId, null, false)` 会清空该卡的整组临时 CarrierConfig 测试覆盖。其他工具在此前写入的临时键也会消失；若那些键用于 IMS 配置，其有效配置可能随之改变。持久覆盖另行存储。用户只在高级“清除全部”对话框看到跨工具影响，而点击通知上的普通恢复即可触发临时设置清除。

应在首次 Country 写入前处理同卡已有临时覆盖的归属。若平台能可靠识别旧有临时键，可以恢复它们；若平台只能读取合并后的有效配置，应告知并处理共存冲突。把整份有效配置写回会把系统默认值也固化为测试覆盖。[普通恢复](../app/src/main/java/com/riteldevelopment/carriertestoverride/CarrierConfigInstrumentation.java#L101) · [AOSP Android 15 实现](https://android.googlesource.com/platform/packages/services/Telephony/+/refs/tags/android-15.0.0_r1/src/com/android/phone/CarrierConfigLoader.java#1476)

### 4. P1 · 同一订阅的其他广播可提前确认 Country 操作

接收器在提交写入前注册。任意针对同一 `subId` 的非初始 sticky 广播都能打开锁存器。普通配置刷新、解锁重播或之前写入的迟到广播若落在此窗口，就能放行下一步。双层 Apply 可能在本次 Country 重载完成前写 Network；Restore 可能提前丢弃 Country 恢复标记。

应排除已知的解锁重播，将提交时点、广播和同卡有效配置的回读一起纳入判断。平台缺少逐请求的重载凭据时，应保留无法确认的结果。可用测试分别投递“写入前同卡广播”“上轮迟到广播”和“本轮配置可见但仍未收到新广播”。[广播接收与写入](../app/src/main/java/com/riteldevelopment/carriertestoverride/CarrierConfigInstrumentation.java#L294) · [AOSP 解锁重播](https://android.googlesource.com/platform/packages/services/Telephony/+/refs/tags/android-15.0.0_r1/src/com/android/phone/CarrierConfigLoader.java#858)

### 5. P1 · 两个独立安装可以将对方的伪装保存为真实身份

电话框架按 `subId` 修改设备状态。恢复快照、互斥锁和会话标记却只属于当前应用安装。release/debug 版本能够并存；个人与工作配置文件在两边均可见该卡且都获得 Shizuku 授权时也满足此条件。A 先执行 Network，B 选择另一目标时看到空记录，就可能把 A 的假 MCC/MNC 保存为 B 的原值。B 随后的恢复会写回 A 的伪装。它也能在 A 的 Network 生效时执行 Country 重载。

应明确哪一个安装拥有同卡的写入权，或让可被参与方共同访问的特权模块持有可恢复的会话记录。给 `am` 和目标应用命令指定正确 Android 用户解决了包操作的用户归属，电话覆盖仍为全局。此项为跨实例的静态推演，需用同卡双安装验收。[安装隔离](../app/build.gradle#L74) · [快照和日志](../app/src/main/java/com/riteldevelopment/carriertestoverride/data/OverrideStore.kt#L52) · [首次快照](../app/src/main/java/com/riteldevelopment/carriertestoverride/data/OverrideRepository.kt#L147)

### 其他会影响实际结果的发现

| 级别 | 触发与可见后果 | 修正和验收重点 |
|---|---|---|
| P2 | **Android 10/11 的默认双层操作在原生系统上无法完成。** Country 预检依赖这些版本缺少的 `getDelegatedShellPermissions`，命令同时依赖 Android 12 才接受的 `--no-restart`。失败发生在已为两层记录 pending 之后。 | 在建恢复记录前判断能力，保留单独使用 Network 的入口。若维持 Android 10 起的 Country 支持契约，需验证独立的旧版实现。[项目预检](../app/src/main/java/com/riteldevelopment/carriertestoverride/CarrierConfigBridge.java#L105) · [命令参数](../app/src/main/java/com/riteldevelopment/carriertestoverride/CarrierConfigBridge.java#L208) · [Android 11 接口](https://android.googlesource.com/platform/frameworks/base/+/android-11.0.0_r48/core/java/android/app/IActivityManager.aidl) · [Android 11 命令](https://android.googlesource.com/platform/frameworks/base/+/android-11.0.0_r48/cmds/am/src/com/android/commands/am/Am.java) |
| P2 | **Country-only 缺少原始 ISO 时，恢复会把伪装值写回缓存。** 例如公开 ISO 为空，且 MCC 为无法映射到单一国家的 `901`。Apply 可继续，Restore 随后从当前 SIM 取得的 ISO 已是目标国家。 | 仅使用写入前取得且来源可信的值预热。缺原值时跳过预热并报告可验证的恢复程度。三星缓存最终保留何值需真机检查。[恢复回退](../app/src/main/java/com/riteldevelopment/carriertestoverride/data/OverrideRepository.kt#L259) · [原值推导](../app/src/main/java/com/riteldevelopment/carriertestoverride/data/SimRepository.kt#L54) · [缓存写入](../app/src/main/java/com/riteldevelopment/carriertestoverride/CarrierConfigInstrumentation.java#L246) |
| P2 | **高级清除会直接结束未完成的 Country 恢复。** 只有 Country 活跃时允许执行 Clear All，成功即清该标记。此路径跳过真实 ISO 预热和订阅显示名称恢复，伪装名称可能在恢复通知消失后继续存在。 | 本应用有 Country 记录时先走完整恢复，再进行明确授权的高级清除。验收同时读取 ISO、订阅名称和日志标记。[高级操作](../app/src/main/java/com/riteldevelopment/carriertestoverride/data/OverrideRepository.kt#L271) · [直接清除](../app/src/main/java/com/riteldevelopment/carriertestoverride/CarrierConfigInstrumentation.java#L107) |
| P2 | **高级清除缺少物理卡核验，常规操作的核验也早于延迟写入。** 若换卡后系统复用原 `subId` 和卡槽，Clear All 可能删除替换卡的配置。普通 Restore 在 IMS 观察约 15 秒后还会按原 `subId` 回写名称。 | 把期望卡指纹带入特权操作，在破坏性清除和延迟写入前重新比对。验收覆盖弹出授权框期间和 IMS 观察期间换卡。风险以系统复用标识为前提。[高级清除](../app/src/main/java/com/riteldevelopment/carriertestoverride/data/OverrideRepository.kt#L273) · [延迟写名](../app/src/main/java/com/riteldevelopment/carriertestoverride/CarrierOverrideUserService.java#L243) |
| P2 | **新卡复用旧 `subId` 后可能同时失去开始与恢复入口。** 如果旧卡留下 Network pending，扫描按 `subId` 取出旧标记，UI 禁用新卡的 Apply，Restore 又因指纹不同而拒绝。原本处理换卡的 `prepareForApply` 只有进入 Apply 后才会运行。 | 按物理卡归属保留旧会话，同时允许用户识别并选用已核验的新卡。用两张不同指纹、同槽同 `subId`、旧卡有 pending 的记录验证按钮和快照。[界面门槛](../app/src/main/java/com/riteldevelopment/carriertestoverride/ui/OverrideUiState.kt#L244) · [换卡逻辑](../app/src/main/java/com/riteldevelopment/carriertestoverride/data/OverrideStore.kt#L235) |
| P2 | **完全恢复后继续使用第一次会话的快照。** 用户在两次会话之间手工改名，下次恢复仍尝试写回第一次的名称，Network-only 也会走写名分支。名称 setter 的返回值也被丢弃，遇到较高优先级名称时，系统可维持现值而应用报告已恢复。 | 在上一会话完整结束后，于下一会话首次写入前重新捕获。仅回写本轮可能影响的字段，并核对名称及其来源。部分恢复期间继续保护旧快照。[快照捕获](../app/src/main/java/com/riteldevelopment/carriertestoverride/data/OverrideStore.kt#L120) · [写名结果](../app/src/main/java/com/riteldevelopment/carriertestoverride/TelephonyBridge.java#L257) |
| P2 | **Network Apply 以 Binder 正常返回作为成功。** AOSP 的 `GsmCdmaPhone` 在 `IccRecords` 为空时可以跳过身份写入。双层模式在最初的 READY 检查后还经历 Country 重载。UI 此时可能宣布已生效。 | 对同一订阅回读目标 MCC/MNC 及可观测的运营商字段，区分完全确认、部分可见和结果未知；原值等于目标值时另行处理证据强度。[Network 写入](../app/src/main/java/com/riteldevelopment/carriertestoverride/TelephonyBridge.java#L49) |
| P2 | **数据 SIM 徽标和默认选择会误指另一张卡。** 系统自动切换移动数据时，默认数据订阅可以和实际承载数据的订阅不同。当前界面以默认订阅标识实际数据卡，甚至在一次刷新中分别读取两次。 | API 30 起优先展示 `activeDataSubscriptionId`，为不可用值和 API 29 标明含义。用同一次扫描决定徽标和默认选择。第三方应用自行选择读取哪张卡。[扫描](../app/src/main/java/com/riteldevelopment/carriertestoverride/data/SimRepository.kt#L241) · [选择](../app/src/main/java/com/riteldevelopment/carriertestoverride/ui/OverrideViewModel.kt#L137) · [Android 接口说明](https://developer.android.com/reference/android/telephony/SubscriptionManager#getActiveDataSubscriptionId()) |

## 操作、通知与交互

| 级别 | 用户经历 | 修正和验收重点 |
|---|---|---|
| P2 | **关闭任务时完成的 Apply 可能没有恢复通知。** 在写入中结束 Activity 后，Binder 调用和日志可继续完成。但唯一通知同步由 `viewModelScope` 的最后扫描启动，此时该 scope 已取消。Restore 也可能留下过时通知。单纯回到桌面通常会保留 ViewModel。 | 将至少一次最终通知同步放到能活到操作提交的作用域。已授予通知权限时，分别在 Apply、Restore 中途结束任务，再检查系统通知。[资源释放](../app/src/main/java/com/riteldevelopment/carriertestoverride/ui/OverrideViewModel.kt#L101) · [最终扫描](../app/src/main/java/com/riteldevelopment/carriertestoverride/ui/OverrideViewModel.kt#L623) |
| P2 | **状态栏国旗胶囊缺少标准 Android Live Update 所需权限。** 通知调用 `setRequestPromotedOngoing(true)`，但本次合并后的应用 manifest 只有普通通知权限。遵循官方准入条件的设备无法把这条常驻提醒提升为 Live Update。三星文档截图只能证明对应固件当时的表现。 | 声明普通安装权限 `POST_PROMOTED_NOTIFICATIONS`，区分允许普通通知与允许提升，并在支持的设备上分别验证状态栏胶囊和通知栏恢复按钮。[权限声明](../app/src/main/AndroidManifest.xml#L9) · [通知构建](../app/src/main/java/com/riteldevelopment/carriertestoverride/data/OverrideNotifier.kt#L150) · [Android Live Updates 要求](https://developer.android.com/develop/ui/views/notifications/live-update) |
| P2 | **多卡通知会打开错误目标，忙碌时的恢复还会被吞掉。** 点击 SIM 2 通知正文传入了 `subId`，入口只处理恢复动作，正文仍可能打开选中 SIM 1 的界面。另一条路径是 SIM 1 有操作时点击 SIM 2 的“恢复”，程序先切选中卡，再因忙碌直接返回。 | 正文导航绑定到对应卡。恢复请求按卡判断、合并或明确提示忙碌，实际接单前保持当前操作归属；完成时标明结果所属卡。[通知意图](../app/src/main/java/com/riteldevelopment/carriertestoverride/data/OverrideNotifier.kt#L201) · [入口](../app/src/main/java/com/riteldevelopment/carriertestoverride/MainActivity.kt#L116) · [占用判断](../app/src/main/java/com/riteldevelopment/carriertestoverride/ui/OverrideViewModel.kt#L559) |
| P2 | **取消按钮将操作推迟到动画结束。** 点击时仍可取消，动画期间绑定若已前进，按钮离开组合会取消承载回调的协程。用户已点取消，特权操作仍可能继续。 | 先交付取消意图，再播放可中断的视觉反馈。以同一操作的阶段决定能否取消，覆盖快速连接与连续点击。[按钮实现](../app/src/main/java/com/riteldevelopment/carriertestoverride/ui/components/Primitives.kt#L171) · [取消入口](../app/src/main/java/com/riteldevelopment/carriertestoverride/ui/OverrideScreen.kt#L1086) |
| P2 | **绑定可能无限等待，并占住其他卡的恢复操作。** 系统接受默认进程或 Shizuku UserService 绑定后，如果首次回调没有到达，Host/Binding 两阶段均无截止时间，UI 也未提供取消。这两个阶段覆盖了目标应用刷新。 | 为写入前绑定设定期限并释放连接。Shizuku 的绑定生命周期应覆盖共享连接的所有使用者。针对服务死亡、无连接回调和 ViewModel 交替建立连接测试。[Host](../app/src/main/java/com/riteldevelopment/carriertestoverride/data/InstrumentationHost.kt#L65) · [Shizuku](../app/src/main/java/com/riteldevelopment/carriertestoverride/data/ShizukuController.kt#L238) · [可取消阶段](../app/src/main/java/com/riteldevelopment/carriertestoverride/ui/OverrideUiState.kt#L161) |
| P2 | **旧授权回调可结束新请求。** 用户取消后重试，两次共用请求码 `41`，旧回调会取走当前等待者。第一次拒绝的结果可能显示在第二次请求上。 | 给每次请求独立的关联标识，单独测试“取消 A → 请求 B → A 迟到 → B 返回”。[结果监听](../app/src/main/java/com/riteldevelopment/carriertestoverride/data/ShizukuController.kt#L115) · [等待者取出](../app/src/main/java/com/riteldevelopment/carriertestoverride/data/CallbackWaiter.kt#L17) |
| P2 | **清除目标应用数据的最终确认无法区分同名应用。** 面板和确认框均只显示应用名称，两个同名包可能还有相同图标。确认后会清空实际选中包的草稿、登录状态等。 | 在破坏性确认中显示包名。列表存在同名项时也应帮助区分。测试可使用名称相同、包名不同的两条记录。[最终确认](../app/src/main/java/com/riteldevelopment/carriertestoverride/ui/components/StatusAndDialogs.kt#L108) |
| P2 | **“停止并打开”可以在应用未打开时显示成功。** Android 的 `am start` 有几种退出码为零的结果，其中包括系统拒绝切换当前 Activity。代码仅识别 `Error:`。 | 区分拒绝切换、已向现有 Activity 交付和已把原任务带到前台。在停止或清数据之后单独报告启动结果。[命令判断](../app/src/main/java/com/riteldevelopment/carriertestoverride/TargetApps.java#L223) · [Android 启动结果](https://github.com/aosp-mirror/platform_frameworks_base/blob/android-16.0.0_r1/services/core/java/com/android/server/am/ActivityManagerShellCommand.java#L877-L904) |
| P2 | **单层全失败被报告为部分成功。** 唯一请求的层返回 `0/1`，结果卡和可分享诊断却按单个失败标记生成 `PARTIAL`。小屏上结果卡还可能在视口外，表单顶部的用户只能看到工具栏恢复空闲。 | 用实际成功层数区分 `0/1` 和 `1/2`，并让校验失败及 IMS 注销在当前视口和辅助功能中可感知。[结果分类](../app/src/main/java/com/riteldevelopment/carriertestoverride/ui/OverrideUiState.kt#L21) · [结果卡位置](../app/src/main/java/com/riteldevelopment/carriertestoverride/ui/OverrideScreen.kt#L290) |
| P3 | 仅开启 Country、关闭重命名，预览仍显示目标运营商名称。选择器在短窗口或软键盘打开时，最高 400dp 的应用列表也可能把底部“保存”挤出可用空间。 | 预览使用本次启用的字段，列表先给确认按钮留出高度。应在短横屏和大字体下实测布局。[预览名称](../app/src/main/java/com/riteldevelopment/carriertestoverride/ui/components/RealVersusDisguise.kt#L130) · [选择器布局](../app/src/main/java/com/riteldevelopment/carriertestoverride/ui/components/TargetAppPicker.kt#L185) |

## 架构与工程规范（Standards）

工程中已具备写前同步日志、针对物理卡的指纹、受保护的通知入口，以及独立的诊断导出对象。复制和分享动作读取 `toSafeText()`，完整运行报告只用于本地展示。默认进程和 `:ui` 进程分离也有明确的平台生命周期原因。以下是针对已经发生行为分歧的设计判断。

1. **让每层写入及其恢复记录由同一个模块解释。** 当前 AIDL 返回一整段供人阅读的字符串，服务追加计数和失败文案，仓库搜索字符串，UI 再把布尔值映射为成功或部分成功。它表达不了“某层根本没被调用”。建议定义可版本化的逐层结果，包含操作标识、是否提交、确认状态和诊断文本。日志转换、按钮状态和用户可见结果共用该结果。旧记录逐条读取，优先保留 active/pending 会话的原值。[AIDL](../app/src/main/aidl/com/riteldevelopment/carriertestoverride/ICarrierOverrideService.aidl#L7) · [结果解析](../app/src/main/java/com/riteldevelopment/carriertestoverride/data/OverrideRepository.kt#L405)
2. **把设备操作的生命周期从屏幕生命周期中独立出来。** 写入、收据、恢复日志和最终通知需要同一完成时点。ViewModel 适合拥有表单、选中卡和动画；持续进行的操作需要能被重建后的屏幕重新观察。在此处为跨实例所有权做决定，也便于回答“哪个操作完成、用户正在看哪张卡”。[操作所有者](../app/src/main/java/com/riteldevelopment/carriertestoverride/ui/OverrideViewModel.kt#L52) · [互斥锁](../app/src/main/java/com/riteldevelopment/carriertestoverride/data/OverrideRepository.kt#L429)
3. **把测试放在真实入口与系统调用之间。** 当前 `OverrideRepositoryTest` 主要调用计数解析和布尔判断，`OverrideStoreTest` 验证少数独立转换。二者可以同时通过，而 `restoreTransient` 仍调用错误的下一步。适合替换的依赖是电话系统、时钟和记录存储；让测试经过同一操作入口，断言调用顺序、未发生的调用、持久状态和通知。[仓库测试](../app/src/test/java/com/riteldevelopment/carriertestoverride/data/OverrideRepositoryTest.kt#L10) · [存储测试](../app/src/test/java/com/riteldevelopment/carriertestoverride/data/OverrideStoreTest.kt#L8)

## 平台与验证边界

- **超时后的上一轮执行。** `am` 客户端超时退出后，默认进程中的 instrumentation 可能还在执行。当前最终结果只携带正文和状态码，缺少本轮令牌。AOSP 按目标进程登记的活动 instrumentation 交付结果。旧执行尚未退出就重试这一重叠时序需要设备验证。应在允许重试前确认上一轮已结束，并让结果携带本轮操作身份。[超时分支](../app/src/main/java/com/riteldevelopment/carriertestoverride/CarrierConfigBridge.java#L124) · [结果解析](../app/src/main/java/com/riteldevelopment/carriertestoverride/CarrierConfigBridge.java#L228) · [AOSP 投递](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-15.0.0_r1/services/core/java/com/android/server/am/ActivityManagerService.java#16848)
- **高级清除与隐藏 API。** 三参数 `overrideConfig` 在部分原生版本被列为隐藏 API，复用已运行的宿主与启动新进程时的豁免方式不同。三参数反射失败会退到二参数接口，持久清除随后必然报不支持。应分别记录普通 Country 与持久清除的可用性，在受支持旧系统和三星固件上单独测量。[方法选择](../app/src/main/java/com/riteldevelopment/carriertestoverride/CarrierConfigInstrumentation.java#L332) · [Android 15 策略](https://dl.google.com/developers/android/vic/non-sdk/hiddenapi-flags.csv)
- **IMS 观察的精确表述。** Apply 在约第 0 至 7 秒采样，第 8 秒直接报告仍已注册。最后一秒的掉线可能漏报。Restore 遇到一次读取异常会立即返回“未确认”，两份 README 所说的完整 15 秒观察存在这个例外；IMS 调查文档已提到它。应在窗口终点采样，区分暂时读失败与中断。同一结果中应继续把实际通话留作单独验证。[Apply 采样](../app/src/main/java/com/riteldevelopment/carriertestoverride/CarrierOverrideUserService.java#L162) · [Restore 采样](../app/src/main/java/com/riteldevelopment/carriertestoverride/CarrierOverrideUserService.java#L317)
- **文档中的 Android 17 权限路径。** 中英文 README 仍称完成 UiAutomation 握手，实际实现由 shell 宿主委托两项权限，instrumentation 在确认授权后写入。9 月真机记录描述了当前机制。[中文 README](../README.zh-CN.md#L171) · [实现](../app/src/main/java/com/riteldevelopment/carriertestoverride/CarrierConfigBridge.java#L168) · [历史验证](recovery-validation-2026-09-10.md#L14)
- **清缓存超时。** 项目已经记录参考机型存在缓存清理回调不返回的情况。应用的超时只结束本地命令；AOSP 系统侧也在等待观察者。是否在三星该版本留下未退出的系统处理线程，本轮没有设备证据。该路径应按具体实现选用可结束的异步调用或报告不支持。[命令实现](../app/src/main/java/com/riteldevelopment/carriertestoverride/TargetApps.java#L181) · [AOSP 包管理器](https://github.com/aosp-mirror/platform_frameworks_base/blob/android-16.0.0_r1/services/core/java/com/android/server/pm/PackageManagerShellCommand.java#L2354-L2368)

## 验证与修复顺序

| 阶段 | 应验证的结果 |
|---|---|
| 恢复与逐层写入 | 无标记 Network 恢复失败时 Country 调用为零。双层 Apply 因 Country 前置失败时，Network 保留其操作前状态。在每个提交点模拟丢失回执，重新打开后仍能恢复真正可能生效的层。 |
| 配置与快照归属 | 同卡预置另一个工具的临时键，两轮会话之间改 SIM 名称，缺少原始 ISO，双安装交替申请，以及换卡后复用 `subId`。逐项核对真实配置、名称、标记和通知。 |
| 生命周期与交互 | 在实际写入、绑定和授权各阶段结束 Activity 或重试。两卡各有通知时分别点击正文和恢复。在有同名包、窗口短及输入无效的条件下核对确认目标与可见反馈。 |
| 真机验收 | 在可控测试卡上分别验证 Country、Network 和两层操作，记录另一张卡的读数、恢复后的呼入、呼出、双向音频及需要支持的短信行为。模拟器和 IMS 注册位不能替代运营商通话验收。 |

本次桌面验证直接编译工作树中的 `CarrierOverrideUserService.java`，使用生产 `TelephonyBridge.restoreOriginal` 的 MCC/MNC 校验，其余 Android/Binder/电话系统调用由记录替身承接。第 1、2 项的服务调用顺序和输出标记已有运行证据。15 份语言资源均含 157 个字符串，未发现缺键、重复键或格式参数签名不一致。204 个地区预设的 ID 均唯一，其国家码与项目内 MCC 表一致。4 个内置 Shizuku AAR 与各自提交的 SHA-256 相符。`git diff --check` 通过。

本次工作树通过 `testDebugUnitTest`、`lintDebug`、`assembleDebug` 和 `assembleDebugAndroidTest`。13 个 JVM 测试套件共 80 项，失败、错误及跳过均为 0。Lint 报告 0 个错误、22 个警告，其中 13 个为私有 API，8 个为版本提示，1 个为未使用资源。CI 的 Android 测试步骤只编译测试 APK。[CI 配置](../.github/workflows/android.yml#L27)

另在本次专用的 Android 16（API 36.1）模拟器上执行了全部 11 项 instrumentation 测试，全部通过，耗时 128.749 秒。覆盖通知别名的 manifest 属性、SIM/层选择、快捷预设、结果面板和目标应用组件。模拟器在手势导航下发生系统图形服务崩溃，实际测试使用三键导航。调试包在没有 Shizuku 的条件下冷启动成功，进入 `MainActivity`。三星真机上的系统电话写入、IMS 重连和实际通话仍待验证。
