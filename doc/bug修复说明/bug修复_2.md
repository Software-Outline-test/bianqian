# 第二轮 Bug 修复记录

> 目录说明：2026年12月10日工程入口迁至 `src`，本文源码路径已同步调整；历史测试结论仍对应原阶段，当前运行方式见[项目介绍与运行说明](../../README.md)。

## 维护范围

- 日期为 2026 年 12 月 1 日。
- 基于 YLJ_action 分支提交 d37c6a39e25a152040168fe33d86ce7ef17153a4。
- 本轮围绕保存失败、前后台恢复、删除与移动失败反馈，以及保存事务完整性修复。改动目前保存在本地工作区。
- 验证采用 Android 14（API 34）模拟器，JDK 21、Gradle 9.3.1、Android Gradle Plugin 9.1.0、compileSdk 36.1。应用沿用本机 targetSdk 22 配置。

## 1 保存失败后仍切换到新便签

**原问题**

编辑页菜单的“新建便签”在调用 saveNote() 后直接关闭当前编辑页并打开新页面，没有检查保存结果。数据库写入失败时，当前编辑内容可能随页面关闭而丢失。

**修复**

NoteEditActivity.createNewNote() 改为先调用 saveNoteOrShowError()。只有保存成功、内容已保存或新便签为空白时才切换页面。保存失败时显示失败提示，保留当前编辑页和待保存内容。

**验证**

自动化测试在模型的数据访问层注入批处理失败，从编辑页调用新建入口的处理方法，断言当前 Activity 未关闭、原正文与待保存状态仍在，并且数据库没有产生新的便签主记录。

## 2 返回前台后误判内容已保存

**原问题**

onResume() 无条件将当前正文记录为“最后保存正文”。如果后台自动保存失败，返回前台也会把未保存内容当作已保存，导致保存按钮或退出判断跳过必要写入。仅比较正文还会忽略背景颜色等设置变化。

**修复**

移除 mLastSavedContent 及 onResume() 中的无条件赋值。新增 WorkingNote.hasUnsavedChanges()，依据便签是否已删除、是否为空白新便签及模型内的待写字段判断。编辑页保存和退出统一使用该状态，正文与设置均参与判断。数据库事务成功后才清理待写字段，失败后持续保留。

**验证**

测试从编辑页修改正文，注入后台保存失败，再调用暂停和恢复生命周期。恢复后再次保存仍返回失败、模型仍为待保存状态，数据库保留旧正文。解除故障后重试可成功写入。另有测试确认仅修改背景颜色也能通过编辑页保存入口写入。

## 3 删除失败后仍关闭编辑页

**原问题**

编辑页删除失败只输出日志，随后仍将便签标记为已删除，确认框回调也无条件关闭页面。列表批量删除和文件夹删除同样缺少完整的失败反馈。

**修复**

- deleteCurrentNote() 返回布尔结果。真实删除或同步模式下移动到回收站失败时，提示错误并返回 false。
- 只有删除成功才标记已删除并关闭编辑页。
- 列表批量删除在主线程固定选中项及同步模式，后台返回真实成功状态。失败时提示并保留选择状态，成功后才更新 Widget、退出选择模式和刷新列表。
- 文件夹删除失败时提示并停止后续成功路径。
- DataUtils 批量删除要求每项操作影响一行，逐项校验结果，捕获数据库等运行异常。任一项失败，由现有 NotesProvider.applyBatch() 事务回滚整批操作。

**验证**

测试对不存在的记录执行编辑页删除处理，返回 false，Activity 保持打开且模型未标记删除。批量删除测试固定操作顺序，先删除存在记录，再对不存在记录触发预期行数失败，确认前一项也被回滚、正文仍在。成功删除便签和含子便签的文件夹均通过，关联正文随触发器正确清理。

## 4 移动失败后仍显示成功

**原问题**

文件夹选择回调忽略 batchMoveToFolder() 的返回结果，失败时也会提示成功并退出选择模式。辅助方法只检查结果数组中的第一项，没有校验每项实际影响的行数。

**修复**

- 文件夹回调先判断移动结果。失败时显示错误提示，保留多选状态，供用户重新选择目标后重试。
- 成功后显示成功提示、退出选择模式并重新查询列表。
- 每项更新均使用 withExpectedCount(1)，并逐项校验结果。遇到数据库异常或任一记录不存在时返回 false，事务回滚。
- 批量接口继续支持空集合的无操作成功语义，并拒绝将系统文件夹作为待删除或待移动记录。
- 新增删除失败和移动失败的默认语言、简体中文、繁体中文文案。

**验证**

测试先移动存在记录，再移动不存在记录，确认失败返回 false，第一条便签的原文件夹关系仍保留。只移动有效记录时成功，移动至回收站后正文也保持一致。另测批处理运行异常、空集合和系统文件夹边界。

## 5 首次保存及更新缺少整体事务

**原问题**

首次保存先创建便签主记录，再更新主记录和写入正文。原有事务只覆盖正文与通话数据的批处理，无法同时回滚主记录创建。正文写入失败时可能留下不完整记录，已有便签的元数据也可能先于正文提交。

**修复**

- Note.createNote() 与 syncNote() 复用 persist() 组织一批操作，将主记录及待写正文、通话数据交给一次 applyBatch()。
- 新便签的正文和通话数据通过 withValueBackReference(NOTE_ID, 0) 引用同批次创建的主记录。
- 已有记录更新使用预期影响行数校验。主记录、正文或通话数据的任一操作失败时，现有 Provider 事务整体回滚。
- 对所有返回结果校验完成后，才更新内存中的数据 ID、清理待写字段。WorkingNote 也仅在成功后接收新便签 ID。
- 保留原公共 getNewNoteId() 接口，WorkingNote 的首次保存已改走整体事务。数据表结构和数据库版本无需调整。

**验证**

在正文已执行插入后主动抛出异常，确认主记录、正文及相关触发器变化回滚，新便签 ID 仍为 0。连续失败两次后再重试，仅产生一条完整便签。通话数据插入失败时，主记录与此前插入的正文也回滚。已有正文记录缺失时，元数据更新回滚，恢复缺失记录后同一模型对象可继续重试。

## 自动化测试情况

测试源码为 src/tests/net/micode/notes/FailureRegressionTest.java，使用 Android 内置 JUnit 3 仪器化测试设施与 MockContentResolver，将实际 NotesProvider 和 SQLite 数据库连接到独立的重命名测试库。编辑页测试启动实际 NoteEditActivity 并调用相应事件处理和生命周期方法。

| 序号 | 自动化测试内容 | 最终结果 |
| --- | --- | --- |
| 1 | 新便签主记录与正文一起提交 | 通过 |
| 2 | 正文插入后故障回滚，并能重试 | 通过 |
| 3 | 已有正文缺失时回滚元数据，恢复后重试 | 通过 |
| 4 | 通话数据插入失败时回滚主记录和正文 | 通过 |
| 5 | 空白新便签不创建记录 | 通过 |
| 6 | 清空已有便签正文仍可保存 | 通过 |
| 7 | 仅修改设置也能保存 | 通过 |
| 8 | 连续首次保存失败不产生重复或空记录 | 通过 |
| 9 | 已有正文更新及移入回收站保持内容一致 | 通过 |
| 10 | 批量移动中后续记录失败时回滚前序操作 | 通过 |
| 11 | 批量删除中后续记录失败时回滚，正常删除及文件夹级联删除可用 | 通过 |
| 12 | 批处理抛出运行异常时返回失败并保留记录 | 通过 |
| 13 | 系统文件夹保护与空批次行为 | 通过 |
| 14 | 编辑页“新建便签”保存失败时保持当前页面 | 通过 |
| 15 | 后台保存失败、返回前台、再次保存与解除故障重试 | 通过 |
| 16 | 编辑页保存入口处理设置变化 | 通过 |
| 17 | 编辑页删除失败保持可编辑状态 | 通过 |

最终执行输出为 OK (17 tests)，Failures 和 Errors 均为 0。测试覆盖模型、实际 SQLite 事务和编辑页处理路径。列表移动失败提示与选择状态保留已核查对应回调分支，尚未进行独立的端到端界面自动化断言。

测试前已备份模拟器原有应用数据。测试前后对照原 note.db 与 shared_prefs，原有数据库与设置文件内容一致。测试库按实际生成的文件名清理。

## 构建与复现

本机执行以下命令成功。

```powershell
# 请先将 JAVA_HOME 配置为本机可用的 JDK 目录
.\gradlew.bat assembleDebug assembleDebugAndroidTest --offline --console=plain
git diff --check
```

测试构建需要配置 Android 测试源码路径和内置测试库。本机已在本地 build.gradle 配置以下项目，构建配置仍通过本地 Git 排除规则保留。

- defaultConfig.testInstrumentationRunner 为 android.test.InstrumentationTestRunner。
- sourceSets.androidTest.java.srcDirs 为 tests，manifest 为 src/tests/AndroidManifest.xml。
- androidTestCompileOnly 引入所用 SDK 平台 optional 目录的 android.test.base.jar、android.test.runner.jar 和 android.test.mock.jar。

连接 Android 14 模拟器后，使用下列命令安装与执行。bypass 参数用于在该测试环境安装 targetSdk 22 的历史应用。

```powershell
adb install -r --bypass-low-target-sdk-block build/outputs/apk/debug/MiNotes-debug.apk
adb install -r --bypass-low-target-sdk-block build/outputs/apk/androidTest/debug/MiNotes-debug-androidTest.apk
adb shell am instrument -w -r -e class net.micode.notes.FailureRegressionTest net.micode.notes.test/android.test.InstrumentationTestRunner
```

本机构建输出保存在 work/regression/build.log，最终测试输出保存在 work/regression/instrumentation.log。测试源码和 Manifest 与业务源码分开存放，测试依赖不会打包进正式应用。

## 验证边界

本轮确认调试包和测试包构建成功，17 项故障注入及回归测试通过，Git 差异空白检查通过。构建仍有原有旧 API、Java 8 编译目标和 Gradle 兼容选项的弃用提示。

本轮验证基于单个 Android 14 模拟器，未配置真实 Google Tasks 同步账号，未覆盖所有厂商桌面、Widget 和其他 Android 版本。测试结果用于降低已识别路径的回归风险，后续修改仍应重新执行相应测试。
