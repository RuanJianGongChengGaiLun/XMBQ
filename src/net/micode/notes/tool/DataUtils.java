/*
 * Copyright (c) 2010-2011, The MiCode Open Source Community (www.micode.net)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *        http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package net.micode.notes.tool;

import android.content.ContentProviderOperation;
import android.content.ContentProviderResult;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.OperationApplicationException;
import android.database.Cursor;
import android.os.RemoteException;
import android.util.Log;

import net.micode.notes.data.Notes;
import net.micode.notes.data.Notes.CallNote;
import net.micode.notes.data.Notes.NoteColumns;
import net.micode.notes.ui.NotesListAdapter.AppWidgetAttribute;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;


/**
 * 数据工具类：对 NotesProvider 暴露的 note / data 两张表做批量删除与移动、
 * 存在性查询、摘要与通话记录读取等操作，全部为静态方法，自身不保存状态。
 * 被 net.micode.notes.ui 与 net.micode.notes.gtask.remote 包调用，是 UI 与数据库之间的便捷层。
 */
public class DataUtils {
    /** 日志标签，统一使用类名，便于 logcat 过滤。 */
    public static final String TAG = "DataUtils";
    /**
     * 批量删除便签。
     * @param resolver 访问 NotesProvider 的 ContentResolver
     * @param ids 待删除的便签 id 集合，允许为 null 或空集合
     * @return 提交成功返回 true；ids 为空表示无需删除，同样返回 true
     * 副作用：真实删除数据库记录，并通过 applyBatch 在 Provider 侧开启事务。
     */
    public static boolean batchDeleteNotes(ContentResolver resolver, HashSet<Long> ids) {
        // 入参为 null 时按“无需删除”处理，直接返回 true，保持幂等
        if (ids == null) {
            Log.d(TAG, "the ids is null");
            return true;
        }
        // 空集合同理：没有 id 需要处理，直接返回成功
        if (ids.size() == 0) {
            Log.d(TAG, "no id is in the hashset");
            return true;
        }

        // 收集成 ContentProviderOperation 列表后一次提交，避免循环里反复跨进程调用
        ArrayList<ContentProviderOperation> operationList = new ArrayList<ContentProviderOperation>();
        for (long id : ids) {
            if(id == Notes.ID_ROOT_FOLDER) { // 根目录为系统保留文件夹，禁止删除
                Log.e(TAG, "Don't delete system folder root");
                continue;
            }
            // newDelete 生成 DELETE 语句，Uri 中已带 id，无需再写 selection 条件
            ContentProviderOperation.Builder builder = ContentProviderOperation
                    .newDelete(ContentUris.withAppendedId(Notes.CONTENT_NOTE_URI, id));
            operationList.add(builder.build());
        }
        // 一次 applyBatch 提交整批删除，Provider 内部按事务执行，任一条失败则整体回滚
        try {
            ContentProviderResult[] results = resolver.applyBatch(Notes.AUTHORITY, operationList);
            // 结果为空或首项为 null，说明 Provider 未返回删除结果，按失败处理
            if (results == null || results.length == 0 || results[0] == null) {
                Log.d(TAG, "delete notes failed, ids:" + ids.toString());
                return false;
            }
            return true;
        // 跨进程调用异常（如 Provider 进程已退出），记录后统一返回 false
        } catch (RemoteException e) {
            Log.e(TAG, String.format("%s: %s", e.toString(), e.getMessage()));
        // 批量操作被 Provider 拒绝或事务回滚，同样记录后返回 false
        } catch (OperationApplicationException e) {
            Log.e(TAG, String.format("%s: %s", e.toString(), e.getMessage()));
        }
        return false;
    }

    /**
     * 把单条便签移动到目标文件夹（方法名中的 Foler 为历史拼写错误，勿改）。
     * @param id 便签 id；srcFolderId 原文件夹 id；desFolderId 目标文件夹 id
     * 副作用：直接 update note 表的 PARENT_ID、ORIGIN_PARENT_ID 与 LOCAL_MODIFIED。
     */
    public static void moveNoteToFoler(ContentResolver resolver, long id, long srcFolderId, long desFolderId) {
        ContentValues values = new ContentValues();
        values.put(NoteColumns.PARENT_ID, desFolderId); // 改挂到目标文件夹
        values.put(NoteColumns.ORIGIN_PARENT_ID, srcFolderId); // 记录原父目录，供同步识别移动
        values.put(NoteColumns.LOCAL_MODIFIED, 1); // 标记本地已修改，待同步上传
        // 单行更新，无需批量操作与事务；变更通知由 Provider 负责发送
        resolver.update(ContentUris.withAppendedId(Notes.CONTENT_NOTE_URI, id), values, null, null);
    }

    /**
     * 批量把多条便签移动到同一个目标文件夹。
     * @param ids 待移动的便签 id 集合，为 null 或空集合时直接返回 true
     * @param folderId 目标文件夹 id
     * @return 提交成功返回 true，否则返回 false
     * 副作用：通过 applyBatch 批量更新 PARENT_ID 与 LOCAL_MODIFIED。
     */
    public static boolean batchMoveToFolder(ContentResolver resolver, HashSet<Long> ids,
            long folderId) {
        if (ids == null) {
            Log.d(TAG, "the ids is null");
            return true;
        }

        // 与批量删除相同，先收集操作再一次性提交，减少 Binder 往返
        ArrayList<ContentProviderOperation> operationList = new ArrayList<ContentProviderOperation>();
        // 注意：此处没有像 batchDeleteNotes 那样跳过 Notes.ID_ROOT_FOLDER，根目录也会被移动
        for (long id : ids) {
            ContentProviderOperation.Builder builder = ContentProviderOperation
                    .newUpdate(ContentUris.withAppendedId(Notes.CONTENT_NOTE_URI, id));
            builder.withValue(NoteColumns.PARENT_ID, folderId); // 统一挂到目标文件夹
            builder.withValue(NoteColumns.LOCAL_MODIFIED, 1); // 标记本地已修改
            operationList.add(builder.build());
        }

        // 一次性提交全部 update 操作
        try {
            ContentProviderResult[] results = resolver.applyBatch(Notes.AUTHORITY, operationList);
            // 注意：日志文案沿用了“delete notes failed”，此处实际是移动失败，属历史遗留措辞
            if (results == null || results.length == 0 || results[0] == null) {
                Log.d(TAG, "delete notes failed, ids:" + ids.toString());
                return false;
            }
            return true;
        // 跨进程异常
        } catch (RemoteException e) {
            Log.e(TAG, String.format("%s: %s", e.toString(), e.getMessage()));
        // 批量操作异常
        } catch (OperationApplicationException e) {
            Log.e(TAG, String.format("%s: %s", e.toString(), e.getMessage()));
        }
        return false;
    }

    /**
     * 把便签移入回收站（软删除）。
     *
     * <p>与 {@link #batchMoveToFolder} 的区别：本方法会先查出每条便签当前的
     * parent_id，并写入 origin_parent_id，恢复时才能回到原文件夹；已经位于
     * 回收站的便签会被跳过，避免覆盖最初的来源目录。</p>
     *
     * @param resolver 访问 NotesProvider 的 ContentResolver
     * @param ids 待移入回收站的便签 id 集合
     * @return 提交成功（或无需处理）返回 true
     */
    public static boolean moveNotesToTrash(ContentResolver resolver, HashSet<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return true;
        }

        // 系统文件夹使用负数 id，回收站只接收普通便签。
        HashSet<Long> validIds = new HashSet<Long>();
        for (Long id : ids) {
            if (id != null && id > 0) {
                validIds.add(id);
            }
        }
        if (validIds.isEmpty()) {
            return true;
        }

        ArrayList<String> args = new ArrayList<String>();
        String selection = buildIdSelection(validIds, args)
                + " AND " + NoteColumns.TYPE + "=" + Notes.TYPE_NOTE;

        // 先把原父目录读出来，ContentProviderOperation 无法在 update 中引用旧值。
        HashMap<Long, Long> parents = new HashMap<Long, Long>();
        Cursor cursor = resolver.query(Notes.CONTENT_NOTE_URI, new String[] {
                NoteColumns.ID, NoteColumns.PARENT_ID
        }, selection, args.toArray(new String[args.size()]), null);
        if (cursor == null) {
            Log.e(TAG, "Query notes for trash failed");
            return false;
        }
        try {
            while (cursor.moveToNext()) {
                parents.put(cursor.getLong(0), cursor.getLong(1));
            }
        } finally {
            cursor.close();
        }

        ArrayList<ContentProviderOperation> operationList = new ArrayList<ContentProviderOperation>();
        for (Map.Entry<Long, Long> entry : parents.entrySet()) {
            long oldParent = entry.getValue();
            if (oldParent == Notes.ID_TRASH_FOLER) {
                continue;
            }
            ContentProviderOperation.Builder builder = ContentProviderOperation
                    .newUpdate(ContentUris.withAppendedId(Notes.CONTENT_NOTE_URI, entry.getKey()));
            builder.withValue(NoteColumns.PARENT_ID, Notes.ID_TRASH_FOLER);
            builder.withValue(NoteColumns.ORIGIN_PARENT_ID, oldParent);
            builder.withValue(NoteColumns.LOCAL_MODIFIED, 1);
            operationList.add(builder.build());
        }
        return applyOperations(resolver, operationList);
    }

    /**
     * 从回收站恢复便签：优先回到 origin_parent_id 记录的文件夹；原文件夹
     * 已不存在或不可用时回到根文件夹。
     *
     * @param resolver 访问 NotesProvider 的 ContentResolver
     * @param ids 待恢复的便签 id 集合
     * @return 提交成功（或无需处理）返回 true
     */
    public static boolean restoreNotesFromTrash(ContentResolver resolver, HashSet<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return true;
        }

        ArrayList<String> args = new ArrayList<String>();
        String selection = buildIdSelection(ids, args)
                + " AND " + NoteColumns.PARENT_ID + "=" + Notes.ID_TRASH_FOLER
                + " AND " + NoteColumns.TYPE + "=" + Notes.TYPE_NOTE;

        HashMap<Long, Long> origins = new HashMap<Long, Long>();
        Cursor cursor = resolver.query(Notes.CONTENT_NOTE_URI, new String[] {
                NoteColumns.ID, NoteColumns.ORIGIN_PARENT_ID
        }, selection, args.toArray(new String[args.size()]), null);
        if (cursor == null) {
            Log.e(TAG, "Query notes for restore failed");
            return false;
        }
        try {
            while (cursor.moveToNext()) {
                origins.put(cursor.getLong(0), cursor.getLong(1));
            }
        } finally {
            cursor.close();
        }

        ArrayList<ContentProviderOperation> operationList = new ArrayList<ContentProviderOperation>();
        for (Map.Entry<Long, Long> entry : origins.entrySet()) {
            long target = resolveRestoreParent(resolver, entry.getValue());
            ContentProviderOperation.Builder builder = ContentProviderOperation
                    .newUpdate(ContentUris.withAppendedId(Notes.CONTENT_NOTE_URI, entry.getKey()));
            builder.withValue(NoteColumns.PARENT_ID, target);
            // 恢复后清空来源标记，避免下次删除时沿用旧目录。
            builder.withValue(NoteColumns.ORIGIN_PARENT_ID, 0);
            builder.withValue(NoteColumns.LOCAL_MODIFIED, 1);
            operationList.add(builder.build());
        }
        return applyOperations(resolver, operationList);
    }

    /**
     * 校验恢复目标：根目录与通话记录文件夹可直接使用；用户文件夹必须仍然
     * 可见（未删除、未在回收站）；其余情况一律回到根目录。
     */
    private static long resolveRestoreParent(ContentResolver resolver, long originParent) {
        if (originParent == Notes.ID_ROOT_FOLDER
                || originParent == Notes.ID_CALL_RECORD_FOLDER) {
            return originParent;
        }
        if (originParent > 0
                && visibleInNoteDatabase(resolver, originParent, Notes.TYPE_FOLDER)) {
            return originParent;
        }
        return Notes.ID_ROOT_FOLDER;
    }

    /**
     * 取出回收站内所有普通便签的 id，供“清空回收站”使用。
     *
     * @param resolver 访问 NotesProvider 的 ContentResolver
     * @return 回收站内的便签 id 集合，永远不为 null
     */
    public static HashSet<Long> getTrashedNoteIds(ContentResolver resolver) {
        HashSet<Long> ids = new HashSet<Long>();
        Cursor cursor = resolver.query(Notes.CONTENT_NOTE_URI,
                new String[] { NoteColumns.ID },
                NoteColumns.PARENT_ID + "=? AND " + NoteColumns.TYPE + "=?",
                new String[] {
                        String.valueOf(Notes.ID_TRASH_FOLER),
                        String.valueOf(Notes.TYPE_NOTE)
                }, null);
        if (cursor != null) {
            try {
                while (cursor.moveToNext()) {
                    ids.add(cursor.getLong(0));
                }
            } finally {
                cursor.close();
            }
        }
        return ids;
    }

    /**
     * 批量设置便签的置顶状态。文件夹与系统目录不参与置顶，
     * 置顶只影响同一文件夹内部的排序。
     *
     * @param resolver 访问 NotesProvider 的 ContentResolver
     * @param ids 待设置的便签 id 集合
     * @param pinned true 置顶，false 取消置顶
     * @return 提交成功（或无需处理）返回 true
     */
    public static boolean setNotesPinned(ContentResolver resolver, HashSet<Long> ids,
            boolean pinned) {
        if (ids == null || ids.isEmpty()) {
            return true;
        }

        ArrayList<String> args = new ArrayList<String>();
        String selection = buildIdSelection(ids, args)
                + " AND " + NoteColumns.TYPE + "=" + Notes.TYPE_NOTE;

        ArrayList<ContentProviderOperation> operationList = new ArrayList<ContentProviderOperation>();
        Cursor cursor = resolver.query(Notes.CONTENT_NOTE_URI, new String[] {
                NoteColumns.ID
        }, selection, args.toArray(new String[args.size()]), null);
        if (cursor == null) {
            Log.e(TAG, "Query notes for pin failed");
            return false;
        }
        try {
            while (cursor.moveToNext()) {
                ContentProviderOperation.Builder builder = ContentProviderOperation
                        .newUpdate(ContentUris.withAppendedId(Notes.CONTENT_NOTE_URI,
                                cursor.getLong(0)));
                builder.withValue(NoteColumns.IS_PINNED, pinned ? 1 : 0);
                builder.withValue(NoteColumns.LOCAL_MODIFIED, 1);
                operationList.add(builder.build());
            }
        } finally {
            cursor.close();
        }
        return applyOperations(resolver, operationList);
    }

    /**
     * 生成 "id IN (?,?,...)" 形式的 selection，并把参数按顺序填入 args。
     */
    private static String buildIdSelection(HashSet<Long> ids, ArrayList<String> args) {
        StringBuilder selection = new StringBuilder(NoteColumns.ID + " IN (");
        boolean first = true;
        for (Long id : ids) {
            if (!first) {
                selection.append(',');
            }
            selection.append('?');
            args.add(String.valueOf(id));
            first = false;
        }
        selection.append(')');
        return selection.toString();
    }

    /**
     * 批量提交 update 操作；空列表视为成功，异常路径统一返回 false。
     */
    private static boolean applyOperations(ContentResolver resolver,
            ArrayList<ContentProviderOperation> operationList) {
        if (operationList.isEmpty()) {
            return true;
        }
        try {
            ContentProviderResult[] results = resolver.applyBatch(Notes.AUTHORITY, operationList);
            if (results == null || results.length == 0 || results[0] == null) {
                Log.d(TAG, "apply batch operations failed");
                return false;
            }
            return true;
        } catch (RemoteException e) {
            Log.e(TAG, String.format("%s: %s", e.toString(), e.getMessage()));
        } catch (OperationApplicationException e) {
            Log.e(TAG, String.format("%s: %s", e.toString(), e.getMessage()));
        }
        return false;
    }

    /**
     * Get the all folder count except system folders {@link Notes#TYPE_SYSTEM}}
     */
    // 统计用户可见的文件夹数量，排除 TYPE_SYSTEM 系统文件夹与回收站中的文件夹。
    // 返回 0 既可能是真的没有文件夹，也可能是查询失败，调用方不能只看返回值。
    public static int getUserFolderCount(ContentResolver resolver) {
        // 只查询 COUNT(*) 聚合列，避免把整张表的数据读进内存
        Cursor cursor =resolver.query(Notes.CONTENT_NOTE_URI,
                new String[] { "COUNT(*)" },
                NoteColumns.TYPE + "=? AND " + NoteColumns.PARENT_ID + "<>?",
                new String[] { String.valueOf(Notes.TYPE_FOLDER), String.valueOf(Notes.ID_TRASH_FOLER)},
                null);

        // 游标为 null 表示查询失败，此时 count 保持 0
        int count = 0;
        if (cursor != null) {
            // 关闭游标放在最外层 finally：结果集为空时也会走到，避免句柄泄漏
            try {
                if (cursor.moveToFirst()) {
                    count = cursor.getInt(0);
                }
            } catch (IndexOutOfBoundsException e) {
                Log.e(TAG, "get folder count failed:" + e.toString());
            } finally {
                cursor.close();
            }
        }
        return count;
    }

    /**
     * 判断某条便签在 note 表中是否“可见”：类型匹配且不在回收站内。
     * @return 存在满足条件的记录返回 true，否则返回 false
     * 注意：projection 传 null 会取回所有列，仅判断存在性时属于额外开销。
     */
    public static boolean visibleInNoteDatabase(ContentResolver resolver, long noteId, int type) {
        Cursor cursor = resolver.query(ContentUris.withAppendedId(Notes.CONTENT_NOTE_URI, noteId),
                null,
                NoteColumns.TYPE + "=? AND " + NoteColumns.PARENT_ID + "<>" + Notes.ID_TRASH_FOLER,
                new String [] {String.valueOf(type)},
                null);

        boolean exist = false;
        // 游标非空说明查询成功，再用 getCount() 判断是否有匹配行
        if (cursor != null) {
            if (cursor.getCount() > 0) {
                exist = true;
            }
            // 查询结束立即关闭游标
            cursor.close();
        }
        return exist;
    }

    /**
     * 判断指定 id 的便签是否存在于 note 表，不区分类型与父目录。
     * 注意：projection 同样为 null，会把整行数据读回，只为 count 判断并不经济。
     */
    public static boolean existInNoteDatabase(ContentResolver resolver, long noteId) {
        Cursor cursor = resolver.query(ContentUris.withAppendedId(Notes.CONTENT_NOTE_URI, noteId),
                null, null, null, null);

        boolean exist = false;
        if (cursor != null) {
            // 只关心行数，getCount() 不会真正解析各列数据
            if (cursor.getCount() > 0) {
                exist = true;
            }
            cursor.close();
        }
        return exist;
    }

    /**
     * 判断指定 id 的数据行是否存在于 data 表，用于校验便签内容是否已落库。
     * 注意：与 existInNoteDatabase 一样使用 null projection，会取回全部列。
     */
    public static boolean existInDataDatabase(ContentResolver resolver, long dataId) {
        Cursor cursor = resolver.query(ContentUris.withAppendedId(Notes.CONTENT_DATA_URI, dataId),
                null, null, null, null);

        boolean exist = false;
        if (cursor != null) {
            // 有任意一行即视为存在
            if (cursor.getCount() > 0) {
                exist = true;
            }
            cursor.close();
        }
        return exist;
    }

    /**
     * 检查是否已存在同名的可见文件夹，用于新建文件夹时防止重名。
     * 注意：类型与回收站条件直接拼进 SQL 字符串，只有 name 通过占位符传入。
     */
    public static boolean checkVisibleFolderName(ContentResolver resolver, String name) {
        Cursor cursor = resolver.query(Notes.CONTENT_NOTE_URI, null,
                NoteColumns.TYPE + "=" + Notes.TYPE_FOLDER +
                " AND " + NoteColumns.PARENT_ID + "<>" + Notes.ID_TRASH_FOLER +
                " AND " + NoteColumns.SNIPPET + "=?",
                new String[] { name }, null);
        // 命中任意一行即说明重名，无需读取具体列值
        boolean exist = false;
        if(cursor != null) {
            if(cursor.getCount() > 0) {
                exist = true;
            }
            cursor.close();
        }
        return exist;
    }

    /**
     * 取出指定文件夹下所有便签关联的桌面小部件属性（widgetId 与 widgetType）。
     * @return 无匹配记录时返回 null，调用方必须判空
     * 副作用：只读查询 note 表，逐行构造 AppWidgetAttribute 放入 HashSet。
     */
    public static HashSet<AppWidgetAttribute> getFolderNoteWidget(ContentResolver resolver, long folderId) {
        Cursor c = resolver.query(Notes.CONTENT_NOTE_URI,
                new String[] { NoteColumns.WIDGET_ID, NoteColumns.WIDGET_TYPE },
                NoteColumns.PARENT_ID + "=?",
                new String[] { String.valueOf(folderId) },
                null);

        HashSet<AppWidgetAttribute> set = null;
        if (c != null) {
            // 只有确实存在记录时才创建集合，无匹配时保持返回 null 的约定
            if (c.moveToFirst()) {
                set = new HashSet<AppWidgetAttribute>();
                // 逐行映射为 AppWidgetAttribute，供桌面小部件刷新时按 id 取背景
                do {
                    try {
                        AppWidgetAttribute widget = new AppWidgetAttribute();
                        widget.widgetId = c.getInt(0);
                        widget.widgetType = c.getInt(1);
                        set.add(widget);
                    // 列下标越界时只跳过当前行，已收集的记录仍然返回
                    } catch (IndexOutOfBoundsException e) {
                        Log.e(TAG, e.toString());
                    }
                } while (c.moveToNext());
            }
            // 游标在 if 内统一关闭，空结果集也会走到这里
            c.close();
        }
        return set;
    }

    /**
     * 根据便签 id 查询其关联通话记录的电话号码。
     * @return 查不到时返回空字符串 ""，不返回 null
     * 副作用：查询 data 表；游标在 finally 中关闭。
     */
    public static String getCallNumberByNoteId(ContentResolver resolver, long noteId) {
        Cursor cursor = resolver.query(Notes.CONTENT_DATA_URI,
                new String [] { CallNote.PHONE_NUMBER },
                CallNote.NOTE_ID + "=? AND " + CallNote.MIME_TYPE + "=?",
                new String [] { String.valueOf(noteId), CallNote.CONTENT_ITEM_TYPE },
                null);

        // 关闭游标放在最外层 finally：结果集为空时也会走到，避免句柄泄漏
        if (cursor != null) {
            try {
                if (cursor.moveToFirst()) {
                    // 第 0 列就是查询投影中的 PHONE_NUMBER
                    return cursor.getString(0);
                }
            } catch (IndexOutOfBoundsException e) {
                Log.e(TAG, "Get call number fails " + e.toString());
            } finally {
                cursor.close();
            }
        }
        return "";
    }

    /**
     * 通过“通话时间 + 电话号码”反查对应的便签 id，用于来电/去电后挂接便签。
     * @return 找到返回 note id，找不到返回 0
     * 注意：SQL 中调用了 PHONE_NUMBERS_EQUAL 自定义函数做号码归一化比较。
     */
    public static long getNoteIdByPhoneNumberAndCallDate(ContentResolver resolver, String phoneNumber, long callDate) {
        Cursor cursor = resolver.query(Notes.CONTENT_DATA_URI,
                new String [] { CallNote.NOTE_ID },
                CallNote.CALL_DATE + "=? AND " + CallNote.MIME_TYPE + "=? AND PHONE_NUMBERS_EQUAL("
                + CallNote.PHONE_NUMBER + ",?)",
                new String [] { String.valueOf(callDate), CallNote.CONTENT_ITEM_TYPE, phoneNumber },
                null);

        // 先判空再 moveToFirst，两条失败路径最后都汇聚到统一的 cursor.close()
        if (cursor != null) {
            if (cursor.moveToFirst()) {
                try {
                    // 投影只有一列，下标 0 即 NOTE_ID
                    return cursor.getLong(0);
                } catch (IndexOutOfBoundsException e) {
                    Log.e(TAG, "Get call note id fails " + e.toString());
                }
            }
            cursor.close();
        }
        // 没有匹配记录时返回 0，作为无效 id 的约定值
        return 0;
    }

    /**
     * 读取便签的摘要文本（snippet），列表界面用它显示便签首行。
     * @return 找到时返回摘要，字段可能为 null；查询失败时抛 IllegalArgumentException
     * 注意：用运行时异常表达“查询失败”，调用方需要自行捕获。
     */
    public static String getSnippetById(ContentResolver resolver, long noteId) {
        Cursor cursor = resolver.query(Notes.CONTENT_NOTE_URI,
                new String [] { NoteColumns.SNIPPET },
                NoteColumns.ID + "=?",
                new String [] { String.valueOf(noteId)},
                null);

        if (cursor != null) {
            // 游标有效但没有结果集时，返回空串而不是 null
            String snippet = "";
            if (cursor.moveToFirst()) {
                snippet = cursor.getString(0);
            }
            cursor.close();
            return snippet;
        }
        // 只有 cursor 为 null（查询本身失败）才抛异常，与“记录不存在”语义混在一起
        throw new IllegalArgumentException("Note is not found with id: " + noteId);
    }

    /**
     * 把多行摘要裁剪为单行：先去掉首尾空白，再截断到第一个换行符之前。
     * @param snippet 原始摘要，允许为 null
     * @return 处理后的单行摘要；入参为 null 时原样返回 null
     */
    public static String getFormattedSnippet(String snippet) {
        if (snippet != null) {
            snippet = snippet.trim();
            // 换行符在 Java 源码中写作 '\n'，indexOf 找不到时返回 -1
            int index = snippet.indexOf('\n');
            if (index != -1) {
                // substring 的结束下标不含换行符本身，换行符被丢弃
                snippet = snippet.substring(0, index);
            }
        }
        return snippet;
    }
}
