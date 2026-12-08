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

package net.micode.notes.data;


import android.app.SearchManager;
import android.content.ContentProvider;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Intent;
import android.content.UriMatcher;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.text.TextUtils;
import android.util.Log;

import net.micode.notes.R;
import net.micode.notes.data.Notes.DataColumns;
import net.micode.notes.data.Notes.NoteColumns;
import net.micode.notes.data.NotesDatabaseHelper.TABLE;


/**
 * NotesProvider 是 data 层对外的唯一数据入口：把 content://micode_notes/... 形式的 Uri
 * 翻译成对 note / data 两张表的 SQL 操作，并在数据变化后通知观察者刷新界面。
 *
 * 架构位置：UI 与桌面 widget 通过 ContentResolver 调用本类，本类再持有
 * NotesDatabaseHelper 单例访问 SQLite；同时兼作 SearchManager 搜索建议的数据源。
 *
 * 注意：四个回调都运行在 Binder 线程池，不能直接操作 UI，也不宜做长耗时计算。
 */
public class NotesProvider extends ContentProvider {
    /** Uri 匹配器：把 Uri 映射为下面 6 个整型常量，静态初始化一次全进程复用。 */
    private static final UriMatcher mMatcher;

    /** 数据库帮助类单例，进程内共享同一个 SQLiteOpenHelper，避免重复打开数据库。 */
    private NotesDatabaseHelper mHelper;

    /** 日志标签。 */
    private static final String TAG = "NotesProvider";

    /** Uri 类型：note 集合，content://micode_notes/note。 */
    private static final int URI_NOTE            = 1;
    /** Uri 类型：note 单条，note/# ，路径段 1 为便签 id。 */
    private static final int URI_NOTE_ITEM       = 2;
    /** Uri 类型：data 集合。 */
    private static final int URI_DATA            = 3;
    /** Uri 类型：data 单条，data/# 。 */
    private static final int URI_DATA_ITEM       = 4;
    /** Uri 类型：搜索入口，content://micode_notes/search?pattern=关键字。 */
    private static final int URI_SEARCH          = 5;
    /** Uri 类型：搜索建议入口，路径由 SearchManager.SUGGEST_URI_PATH_QUERY 约定。 */
    private static final int URI_SEARCH_SUGGEST  = 6;

    // 静态块集中注册 Uri 模板："#" 匹配任意数字段，"*" 匹配任意字符串段。
    static {
        mMatcher = new UriMatcher(UriMatcher.NO_MATCH);
        // 集合与单条分别注册，使增删改查能区分“整表操作”和“按 id 操作”。
        mMatcher.addURI(Notes.AUTHORITY, "note", URI_NOTE);
        mMatcher.addURI(Notes.AUTHORITY, "note/#", URI_NOTE_ITEM);
        mMatcher.addURI(Notes.AUTHORITY, "data", URI_DATA);
        mMatcher.addURI(Notes.AUTHORITY, "data/#", URI_DATA_ITEM);
        mMatcher.addURI(Notes.AUTHORITY, "search", URI_SEARCH);
        // 搜索建议路径由系统搜索框架固定，必须与 SUGGEST_URI_PATH_QUERY 保持一致。
        mMatcher.addURI(Notes.AUTHORITY, SearchManager.SUGGEST_URI_PATH_QUERY, URI_SEARCH_SUGGEST);
        mMatcher.addURI(Notes.AUTHORITY, SearchManager.SUGGEST_URI_PATH_QUERY + "/*", URI_SEARCH_SUGGEST);
    }

    /**
     * x'0A' represents the '\n' character in sqlite. For title and content in the search result,
     * we will trim '\n' and white space in order to show more information.
     *
     * 搜索建议的查询投影：只取 note 表的 id 与 snippet。
     * 用 x'0A'（SQLite 中的换行符）替换后再 TRIM 掉首尾空白，避免建议列表出现多行文本；
     * 另外附加建议框架要求的 intent action/data、图标列与两行展示文本列。
     */
    private static final String NOTES_SEARCH_PROJECTION = NoteColumns.ID + ","
        + NoteColumns.ID + " AS " + SearchManager.SUGGEST_COLUMN_INTENT_EXTRA_DATA + ","
        + "TRIM(REPLACE(" + NoteColumns.SNIPPET + ", x'0A','')) AS " + SearchManager.SUGGEST_COLUMN_TEXT_1 + ","
        + "TRIM(REPLACE(" + NoteColumns.SNIPPET + ", x'0A','')) AS " + SearchManager.SUGGEST_COLUMN_TEXT_2 + ","
        + R.drawable.search_result + " AS " + SearchManager.SUGGEST_COLUMN_ICON_1 + ","
        + "'" + Intent.ACTION_VIEW + "' AS " + SearchManager.SUGGEST_COLUMN_INTENT_ACTION + ","
        + "'" + Notes.TextNote.CONTENT_TYPE + "' AS " + SearchManager.SUGGEST_COLUMN_INTENT_DATA;

    /**
     * 搜索建议 SQL：对 snippet 做 LIKE 模糊匹配，要求不在回收站、且必须是便签行，
     * 这样文件夹名不会混进搜索结果。关键字以 ? 占位后绑定，避免 SQL 注入。
     */
    private static String NOTES_SNIPPET_SEARCH_QUERY = "SELECT " + NOTES_SEARCH_PROJECTION
        + " FROM " + TABLE.NOTE
        + " WHERE " + NoteColumns.SNIPPET + " LIKE ?"
        + " AND " + NoteColumns.PARENT_ID + "<>" + Notes.ID_TRASH_FOLER
        + " AND " + NoteColumns.TYPE + "=" + Notes.TYPE_NOTE;

    /**
     * Provider 创建时由系统回调，初始化数据库帮助类。
     *
     * @return 恒为 true，表示 Provider 初始化成功
     */
    @Override
    public boolean onCreate() {
        // 取单例而非 new，保证整个进程只有一个连接池，也保证触发器/升级只初始化一次。
        mHelper = NotesDatabaseHelper.getInstance(getContext());
        return true;
    }

    /**
     * 按 Uri 类型查询 note 或 data 表。
     *
     * @param uri 目标 Uri，决定查哪张表以及是否按 id 过滤
     * @param projection 返回列，null 表示全部列
     * @param selection 附加筛选条件，会被 parseSelection 用括号包裹后 AND 拼接
     * @param selectionArgs selection 中 ? 的实参
     * @param sortOrder 排序子句；搜索模式下必须为 null
     * @return 结果 Cursor；搜索关键字为空时返回 null
     * @throws IllegalArgumentException 搜索模式传了排序/投影，或 Uri 无法识别
     */
    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs,
            String sortOrder) {
        Cursor c = null;
        // 查询只需只读库，允许与其它读操作并发。
        SQLiteDatabase db = mHelper.getReadableDatabase();
        String id = null;
        // 用 UriMatcher 分派；default 分支抛异常，让错误 Uri 尽早暴露而不是静默返回空。
        switch (mMatcher.match(uri)) {
            case URI_NOTE:
                c = db.query(TABLE.NOTE, projection, selection, selectionArgs, null, null,
                        sortOrder);
                break;
            case URI_NOTE_ITEM:
                // 路径段 0 是 "note"，段 1 才是 id；id 经 UriMatcher 的 # 约束必为数字，拼接安全。
                id = uri.getPathSegments().get(1);
                // parseSelection 把调用方条件以 AND 追加，保证 id 条件不会被覆盖。
                c = db.query(TABLE.NOTE, projection, NoteColumns.ID + "=" + id
                        + parseSelection(selection), selectionArgs, null, null, sortOrder);
                break;
            case URI_DATA:
                c = db.query(TABLE.DATA, projection, selection, selectionArgs, null, null,
                        sortOrder);
                break;
            case URI_DATA_ITEM:
                id = uri.getPathSegments().get(1);
                c = db.query(TABLE.DATA, projection, DataColumns.ID + "=" + id
                        + parseSelection(selection), selectionArgs, null, null, sortOrder);
                break;
            // 搜索与搜索建议共用一个分支，区别只在关键字从哪里取。
            case URI_SEARCH:
            case URI_SEARCH_SUGGEST:
                // 搜索 SQL 的投影与排序是固定的，调用方再传会破坏约定，直接拒绝。
                if (sortOrder != null || projection != null) {
                    throw new IllegalArgumentException(
                            "do not specify sortOrder, selection, selectionArgs, or projection" + "with this query");
                }

                String searchString = null;
                // 建议 Uri 从路径段取关键字；普通搜索 Uri 从查询参数 pattern 取。
                if (mMatcher.match(uri) == URI_SEARCH_SUGGEST) {
                    if (uri.getPathSegments().size() > 1) {
                        searchString = uri.getPathSegments().get(1);
                    }
                } else {
                    searchString = uri.getQueryParameter("pattern");
                }

                // 关键字为空时直接返回 null，避免执行 LIKE '%%' 导致全表扫描。
                if (TextUtils.isEmpty(searchString)) {
                    return null;
                }

                // 用 % 包裹关键字做前后模糊匹配，再交给 rawQuery 绑定为参数。
                try {
                    searchString = String.format("%%%s%%", searchString);
                    c = db.rawQuery(NOTES_SNIPPET_SEARCH_QUERY,
                            new String[] { searchString });
                } catch (IllegalStateException ex) {
                    // 数据库被关闭等情况下 SQLite 会抛 IllegalStateException，此处降级为记日志。
                    Log.e(TAG, "got exception: " + ex.toString());
                }
                break;
            default:
                throw new IllegalArgumentException("Unknown URI " + uri);
        }
        // 注册通知 Uri：该 Uri 上的数据变化时会唤醒观察者（如便签列表、编辑页）。
        if (c != null) {
            c.setNotificationUri(getContext().getContentResolver(), uri);
        }
        return c;
    }

    /**
     * 插入一行 note 或 data 记录，成功后通知对应 Uri 的观察者。
     *
     * @param uri 只能是 note 或 data 的集合 Uri
     * @param values 待插入的列值
     * @return 带新纪录 id 的 Uri
     * @throws IllegalArgumentException Uri 不是集合类型时抛出
     * 副作用：写库并触发数据库触发器（文件夹计数、正文 snippet 同步）。
     */
    @Override
    public Uri insert(Uri uri, ContentValues values) {
        // 写操作取可写库，这一步可能触发 SQLiteOpenHelper 的建表/升级流程。
        SQLiteDatabase db = mHelper.getWritableDatabase();
        // 分别记录 data 行与 note 行是否插入成功，用于决定稍后通知哪个 Uri。
        long dataId = 0, noteId = 0, insertedId = 0;
        switch (mMatcher.match(uri)) {
            case URI_NOTE:
                // 插入便签：noteId 与新行 id 相同，下面会通知这条便签的 Uri。
                insertedId = noteId = db.insert(TABLE.NOTE, null, values);
                break;
            case URI_DATA:
                // 插入 data 行必须带 note_id，否则触发器无法回写所属便签的 snippet。
                if (values.containsKey(DataColumns.NOTE_ID)) {
                    noteId = values.getAsLong(DataColumns.NOTE_ID);
                } else {
                    Log.d(TAG, "Wrong data format without note id:" + values.toString());
                }
                // db.insert 失败返回 -1，因此用 >0 判断是否真的插入成功。
                insertedId = dataId = db.insert(TABLE.DATA, null, values);
                break;
            default:
                throw new IllegalArgumentException("Unknown URI " + uri);
        }
        // 通知 note 条目：便签内容或归属变化，列表与编辑界面需要刷新。
        // Notify the note uri
        if (noteId > 0) {
            getContext().getContentResolver().notifyChange(
                    ContentUris.withAppendedId(Notes.CONTENT_NOTE_URI, noteId), null);
        }

        // 通知 data 条目：附件等明细变化，详情界面按 data Uri 观察变化。
        // Notify the data uri
        if (dataId > 0) {
            getContext().getContentResolver().notifyChange(
                    ContentUris.withAppendedId(Notes.CONTENT_DATA_URI, dataId), null);
        }

        // 返回值形如 content://micode_notes/note/12，调用方后续可直接用它更新或查询。
        return ContentUris.withAppendedId(uri, insertedId);
    }

    /**
     * 按 Uri 删除 note 或 data 记录。
     *
     * @param uri note/data 的集合或单条 Uri
     * @param selection 附加条件，会与 id 条件 AND 组合
     * @param selectionArgs 条件中 ? 的实参
     * @return 实际删除的行数
     * @throws IllegalArgumentException Uri 无法识别时抛出
     * 副作用：写库；删除 note 会经触发器级联删除其 data 行与子便签。
     */
    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        int count = 0;
        String id = null;
        SQLiteDatabase db = mHelper.getWritableDatabase();
        boolean deleteData = false;
        switch (mMatcher.match(uri)) {
            case URI_NOTE:
                // 整表删除时追加 id>0，保护 ID 为负数的系统文件夹不被误删。
                selection = "(" + selection + ") AND " + NoteColumns.ID + ">0 ";
                count = db.delete(TABLE.NOTE, selection, selectionArgs);
                break;
            case URI_NOTE_ITEM:
                // 单条删除先解析 id：<=0 的系统文件夹直接跳过，count 保持 0 也就不会发通知。
                id = uri.getPathSegments().get(1);
                /**
                 * ID that smaller than 0 is system folder which is not allowed to
                 * trash
                 */
                long noteId = Long.valueOf(id);
                // 系统文件夹是便签树的骨架，删掉会让子数据失去归属，故禁止删除。
                if (noteId <= 0) {
                    break;
                }
                // 非正数 id 已提前 break，走到这里只会是普通便签或用户文件夹。
                count = db.delete(TABLE.NOTE,
                        NoteColumns.ID + "=" + id + parseSelection(selection), selectionArgs);
                break;
            case URI_DATA:
                count = db.delete(TABLE.DATA, selection, selectionArgs);
                // 删的是 data 行，但 note.snippet 已被触发器改写，需要额外通知 note 集合。
                deleteData = true;
                break;
            case URI_DATA_ITEM:
                id = uri.getPathSegments().get(1);
                count = db.delete(TABLE.DATA,
                        DataColumns.ID + "=" + id + parseSelection(selection), selectionArgs);
                deleteData = true;
                break;
            default:
                throw new IllegalArgumentException("Unknown URI " + uri);
        }
        // 只有真正删除了行才发通知，避免无谓唤醒观察者。
        if (count > 0) {
            if (deleteData) {
                // 先通知 note 集合：data 变化会连带改变 note 的 snippet。
                getContext().getContentResolver().notifyChange(Notes.CONTENT_NOTE_URI, null);
            }
            // 再通知调用方传入的原始 Uri，保持观察者注册时的 Uri 一致。
            getContext().getContentResolver().notifyChange(uri, null);
        }
        return count;
    }

    /**
     * 按 Uri 更新 note 或 data 记录；更新 note 时先把 version 自增。
     *
     * @param uri note/data 的集合或单条 Uri
     * @param values 需要更新的列值
     * @param selection 附加条件
     * @param selectionArgs 条件中 ? 的实参
     * @return 实际更新的行数
     * @throws IllegalArgumentException Uri 无法识别时抛出
     * 副作用：写库并改写 version 列，供同步冲突检测使用。
     */
    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        int count = 0;
        String id = null;
        SQLiteDatabase db = mHelper.getWritableDatabase();
        boolean updateData = false;
        switch (mMatcher.match(uri)) {
            case URI_NOTE:
                // id 传 -1 表示整表更新：版本号自增的范围完全由 selection 限定。
                increaseNoteVersion(-1, selection, selectionArgs);
                count = db.update(TABLE.NOTE, values, selection, selectionArgs);
                break;
            case URI_NOTE_ITEM:
                id = uri.getPathSegments().get(1);
                // 单条更新先把该行 version 加 1，再写入新值，保证版本号单调递增。
                increaseNoteVersion(Long.valueOf(id), selection, selectionArgs);
                count = db.update(TABLE.NOTE, values, NoteColumns.ID + "=" + id
                        + parseSelection(selection), selectionArgs);
                break;
            case URI_DATA:
                count = db.update(TABLE.DATA, values, selection, selectionArgs);
                updateData = true;
                // data 更新同样要通知 note Uri，因为 snippet 可能已被触发器改写。
                break;
            case URI_DATA_ITEM:
                id = uri.getPathSegments().get(1);
                count = db.update(TABLE.DATA, values, DataColumns.ID + "=" + id
                        + parseSelection(selection), selectionArgs);
                updateData = true;
                break;
            default:
                throw new IllegalArgumentException("Unknown URI " + uri);
        }

        // 更新成功（count>0）才发通知，失败时观察者无需刷新。
        if (count > 0) {
            if (updateData) {
                getContext().getContentResolver().notifyChange(Notes.CONTENT_NOTE_URI, null);
            }
            getContext().getContentResolver().notifyChange(uri, null);
        }
        return count;
    }

    /**
     * 把调用方的 selection 用括号包裹后以 AND 拼接，避免与 id 条件产生优先级错误。
     *
     * @param selection 原始条件，可为空
     * @return 形如 " AND (...)" 的条件串；selection 为空时返回空串
     */
    private String parseSelection(String selection) {
        // 返回空串而非 null，拼接时无需再判空。
        return (!TextUtils.isEmpty(selection) ? " AND (" + selection + ')' : "");
    }

    /**
     * 手工拼接 UPDATE 语句并把目标行的 version 列加 1。
     *
     * @param id 目标行 id；<=0 表示不按 id 限定，只用 selection 圈定范围
     * @param selection 附加条件，其中的 ? 由 selectionArgs 按顺序绑定
     * @param selectionArgs 条件参数；为 null 时视为空数组
     * 副作用：execSQL 直接写库，绕过 ContentProvider 的返回值与通知机制。
     */
    private void increaseNoteVersion(long id, String selection, String[] selectionArgs) {
        String[] args = (selectionArgs == null) ? new String[0] : selectionArgs;
        boolean hasSelection = !TextUtils.isEmpty(selection);

        // update() 是外部应用也能调用的入口：占位符与实参个数对不上时交给 SQLite 会抛异常，
        // 这里放弃本次自增并记录日志，避免调用方崩溃。
        if (hasSelection) {
            int placeholders = 0;
            for (int i = 0; i < selection.length(); i++) {
                if (selection.charAt(i) == '?') {
                    placeholders++;
                }
            }
            if (placeholders != args.length) {
                Log.e(TAG, "Skip version increase: selection has " + placeholders
                        + " placeholders but " + args.length + " args");
                return;
            }
        }

        // 预估容量 120，减少 StringBuilder 扩容次数。
        StringBuilder sql = new StringBuilder(120);
        // 拼出 "UPDATE note SET version=version+1"：用列引用自增，避免读改写竞态。
        sql.append("UPDATE ");
        sql.append(TABLE.NOTE);
        sql.append(" SET ");
        sql.append(NoteColumns.VERSION);
        sql.append("=" + NoteColumns.VERSION + "+1 ");

        // 只有存在 id 或 selection 时才需要 WHERE，否则会误更新整张表。
        if (id > 0 || hasSelection) {
            sql.append(" WHERE ");
        }
        if (id > 0) {
            // id 同样用占位符绑定，实参按占位符出现顺序拼接
            sql.append(NoteColumns.ID + "=?");
        }
        if (hasSelection) {
            sql.append(id > 0 ? parseSelection(selection) : selection);
        }

        // 实参统一交给 SQLite 绑定，避免手工替换带来的注入与转义问题
        Object[] bindArgs;
        if (id > 0) {
            bindArgs = new Object[args.length + 1];
            bindArgs[0] = id;
            System.arraycopy(args, 0, bindArgs, 1, args.length);
        } else {
            bindArgs = args;
        }

        // 该语句不会触发 notifyChange，调用方需自行通知观察者。
        mHelper.getWritableDatabase().execSQL(sql.toString(), bindArgs);
    }

    /**
     * 返回 Uri 对应的 MIME 类型。
     *
     * @param uri 目标 Uri
     * @return 恒为 null：本项目未实现 MIME 协商，属已知缺失
     */
    @Override
    public String getType(Uri uri) {
        // TODO 为原项目遗留：未实现 getType，依赖 MIME 的类型判断会失效。
        // TODO Auto-generated method stub
        return null;
    }

}
