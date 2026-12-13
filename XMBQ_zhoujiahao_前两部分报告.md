# MiCode Notes 开源代码阅读、标注报告

撰写人员：zhoujiahao

## 1 开源软件的代码泛读

### 1.1 开源软件的功能描述

MiCode Notes 是一个基于 Android 的开源便签应用，用于创建、编辑、保存、分类和检索文本便签，并提供提醒、桌面小组件、便签导出以及 Google Tasks 同步等功能。源码位于 `src/net/micode/notes`，采用按职责划分的包结构，使用 Activity、ContentProvider、SQLite 和后台 Service 完成功能。

主要功能如下：

1. **新建便签**：`NotesListActivity.createNewNote()` 创建编辑请求，`NoteEditActivity.createNewNote()` 创建 `WorkingNote`，输入内容后由 `saveNote()` 持久化。
2. **编辑和保存便签**：`WorkingNote.setWorkingText()` 更新工作对象，`WorkingNote.saveNote()` 通过 `Note.syncNote()` 和 `NotesProvider` 写入数据库。
3. **查看便签和文件夹**：`NotesListActivity.openNode()` 打开便签或文件夹，`NotesProvider.query()` 按 URI 查询数据。
4. **删除、批量删除和移动便签**：`NotesListActivity.batchDelete()`、`DataUtils.batchDeleteNotes()` 和 `DataUtils.batchMoveToFolder()` 完成操作。
5. **搜索便签**：`NotesProvider` 处理搜索 URI，按 `snippet` 字段执行查询。
6. **设置提醒**：`NoteEditActivity.setReminder()` 配置提醒，`AlarmReceiver` 和 `AlarmAlertActivity` 负责接收和显示。
7. **便签导出**：`NotesListActivity.exportNoteToText()` 调用 `BackupUtils.exportToText()` 导出文本。
8. **Google Tasks 同步**：`GTaskManager.sync()` 协调本地与远程任务，`GTaskClient` 负责网络请求，`GTaskSyncService` 负责后台同步。
9. **桌面小组件**：`NoteWidgetProvider` 及其 2x、4x 子类更新桌面小组件。

用例图见 `XMBQ_use_case.puml`。参与者为便签用户、Android 系统和 Google Tasks 服务。用户用例由 UI 层触发，Android 系统负责提醒和小组件生命周期，Google Tasks 服务参与同步。

### 1.2 软件架构及各个包和类的作用

项目可划分为 6 个主要子系统：

| 子系统/包 | 主要职责 | 代表类 |
|---|---|---|
| `ui` | Activity、Adapter、自定义控件和提醒界面 | `NotesListActivity`、`NoteEditActivity`、`NotesListAdapter` |
| `model` | 便签领域对象、编辑状态和数据库同步封装 | `Note`、`WorkingNote` |
| `data` | URI、数据表、数据库升级和 ContentProvider | `Notes`、`NotesDatabaseHelper`、`NotesProvider` |
| `tool` | 删除、移动、导出、资源解析等通用能力 | `DataUtils`、`BackupUtils`、`ResourceParser` |
| `gtask` | Google Tasks 数据模型、远程访问、同步任务和异常 | `GTaskManager`、`GTaskClient`、`SqlNote` |
| `widget` | Android 桌面小组件 | `NoteWidgetProvider`、`NoteWidgetProvider_2x` |

调用关系为：`ui` 接收用户操作并调用 `model`；`model` 通过 ContentResolver 访问 `data` 中的 `NotesProvider`；`NotesProvider` 使用 `NotesDatabaseHelper` 操作 SQLite。同步功能由 `gtask.remote` 调用 `gtask.data` 与 `model`，导出功能由 `tool.BackupUtils` 完成。

包图见 `XMBQ_package.puml`，核心类图见 `XMBQ_core_class.puml`。

### 1.3 软件功能与类间的对应关系

| 序号 | 功能名称 | 涉及的类 | 涉及的类方法 |
|---:|---|---|---|
| 1 | 新建便签 | `NotesListActivity`、`NoteEditActivity`、`WorkingNote`、`Note`、`NotesProvider` | `createNewNote()`、`createEmptyNote()`、`getNewNoteId()`、`insert()` |
| 2 | 编辑并保存便签 | `NoteEditActivity`、`WorkingNote`、`Note`、`NotesProvider` | `onTextChange()`、`setWorkingText()`、`saveNote()`、`syncNote()`、`update()` |
| 3 | 查看便签/文件夹 | `NotesListActivity`、`NotesProvider`、`NotesListAdapter` | `openNode()`、`openFolder()`、`query()`、`onQueryComplete()`、`bindView()` |
| 4 | 删除或移动便签 | `NotesListActivity`、`DataUtils`、`NotesProvider` | `batchDelete()`、`batchDeleteNotes()`、`batchMoveToFolder()`、`delete()` |
| 5 | 搜索便签 | `NotesListActivity`、`NotesProvider` | `onSearchRequested()`、`query()` |
| 6 | 设置提醒 | `NoteEditActivity`、`AlarmReceiver`、`AlarmAlertActivity` | `setReminder()`、`onReceive()`、`showActionDialog()` |
| 7 | 导出便签 | `NotesListActivity`、`BackupUtils` | `exportNoteToText()`、`exportToText()`、`exportFolderToText()` |
| 8 | Google Tasks 同步 | `GTaskSyncService`、`GTaskASyncTask`、`GTaskManager`、`GTaskClient` | `startSync()`、`doInBackground()`、`sync()`、`syncContent()`、`postRequest()` |

## 2 开源软件的代码标注

本次标注重点放在与主要功能直接相关的 6 个包，共 15 个核心类。标注内容包括类职责、关键字段、生命周期入口、数据库边界、异常处理和同步流程说明。

| 序号 | 包名称 | 类名称 | 标注重点 |
|---:|---|---|---|
| 1 | `ui` | `NotesListActivity` | 列表初始化、创建便签、文件夹操作、批量操作、查询回调 |
| 2 | `ui` | `NoteEditActivity` | 编辑生命周期、保存入口、提醒、背景色和字体设置 |
| 3 | `ui` | `NotesListAdapter` | Cursor 映射、选择状态和列表展示 |
| 4 | `model` | `WorkingNote` | 工作对象、加载、修改、删除标记和保存流程 |
| 5 | `model` | `Note` | 新建 ID、差异字段、文本数据和同步提交 |
| 6 | `data` | `Notes` | URI、列名、数据类型和系统文件夹常量 |
| 7 | `data` | `NotesProvider` | URI 匹配、CRUD、搜索和数据库边界 |
| 8 | `data` | `NotesDatabaseHelper` | 表结构、触发器、初始化和版本升级 |
| 9 | `tool` | `DataUtils` | 批量删除、移动、存在性检查和摘要获取 |
| 10 | `tool` | `BackupUtils` | 文本导出、文件名和外部存储检查 |
| 11 | `gtask.remote` | `GTaskManager` | 本地节点与远程节点同步策略 |
| 12 | `gtask.remote` | `GTaskClient` | 登录、HTTP 请求和任务增删改 |
| 13 | `gtask.remote` | `GTaskSyncService` | 后台 Service 生命周期和同步广播 |
| 14 | `gtask.data` | `SqlNote` | 数据库便签与远程任务对象映射 |
| 15 | `gtask.data` | `Task` | Google Tasks JSON 转换和同步动作判断 |

标注代码行数应在注释合并后使用 `git diff --stat` 或 IDE 统计补录；当前不虚构新增注释行数。
