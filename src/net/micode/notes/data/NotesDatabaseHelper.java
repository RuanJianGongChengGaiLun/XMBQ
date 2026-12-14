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

import android.content.ContentValues;
import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.util.Log;

import net.micode.notes.data.Notes.DataColumns;
import net.micode.notes.data.Notes.DataConstants;
import net.micode.notes.data.Notes.NoteColumns;


/**
 * 数据库帮助类：负责 note / data 两张表的建表、索引、触发器以及版本升级。
 *
 * 架构位置：NotesProvider 通过 getInstance 取得本类单例，再取 SQLiteDatabase；
 * 上层 UI 不直接接触 SQLite。表结构与列名定义见 Notes.NoteColumns / DataColumns。
 *
 * 设计要点：
 * 1) notes_count 与 snippet 由触发器维护，任何写入路径结果都一致；
 * 2) 回收站只是改 parent_id，物理删除才真正删行；
 * 3) 升级按 v1→v2→v3→v4→v5 逐级执行，最后校验版本号是否到达目标值。
 */
/**
 * SQLite schema 管理器：创建 note/data 表及触发器，并负责数据库版本升级。
 * NotesProvider 通过单例取得数据库连接，避免各次 CRUD 操作重复创建连接。
 */
public class NotesDatabaseHelper extends SQLiteOpenHelper {
    /** 数据库文件名，位于 /data/data/<包名>/databases/ 下；改名等于丢弃旧数据。 */
    private static final String DB_NAME = "note.db";

    /** 当前 schema 版本；改表结构必须 +1，否则 onUpgrade 不会被触发。 */
    private static final int DB_VERSION = 5;

    /** 表名常量：SQL 中统一引用，避免散落的字符串字面量写错。 */
    public interface TABLE {
        /** 便签/文件夹主表。 */
        public static final String NOTE = "note";

        /** 便签明细表：正文与附件按 mime 拆行存储。 */
        public static final String DATA = "data";
    }

    /** 日志标签。 */
    private static final String TAG = "NotesDatabaseHelper";

    /** 进程内单例；SQLiteOpenHelper 自身线程安全，共享可减少连接与文件句柄开销。 */
    private static NotesDatabaseHelper mInstance;

    /**
     * note 表建表语句。要点：
     * 主键 _id 直接复用系统文件夹的负数 ID，故不能用 AUTOINCREMENT；
     * 时间列默认 strftime('%s','now')*1000，即秒级时间戳转毫秒，精度只到秒；
     * type 默认 0 表示便签，widget_type 默认 -1 表示未绑定 widget。
     */
    private static final String CREATE_NOTE_TABLE_SQL =
        "CREATE TABLE " + TABLE.NOTE + "(" +
            NoteColumns.ID + " INTEGER PRIMARY KEY," +
            NoteColumns.PARENT_ID + " INTEGER NOT NULL DEFAULT 0," +
            NoteColumns.ALERTED_DATE + " INTEGER NOT NULL DEFAULT 0," +
            NoteColumns.BG_COLOR_ID + " INTEGER NOT NULL DEFAULT 0," +
            // 创建时间与修改时间共用同一默认表达式，插入时由 SQLite 自动填充。
            NoteColumns.CREATED_DATE + " INTEGER NOT NULL DEFAULT (strftime('%s','now') * 1000)," +
            NoteColumns.HAS_ATTACHMENT + " INTEGER NOT NULL DEFAULT 0," +
            NoteColumns.MODIFIED_DATE + " INTEGER NOT NULL DEFAULT (strftime('%s','now') * 1000)," +
            NoteColumns.NOTES_COUNT + " INTEGER NOT NULL DEFAULT 0," +
            NoteColumns.SNIPPET + " TEXT NOT NULL DEFAULT ''," +
            NoteColumns.TYPE + " INTEGER NOT NULL DEFAULT 0," +
            NoteColumns.WIDGET_ID + " INTEGER NOT NULL DEFAULT 0," +
            NoteColumns.WIDGET_TYPE + " INTEGER NOT NULL DEFAULT -1," +
            NoteColumns.SYNC_ID + " INTEGER NOT NULL DEFAULT 0," +
            NoteColumns.LOCAL_MODIFIED + " INTEGER NOT NULL DEFAULT 0," +
            NoteColumns.ORIGIN_PARENT_ID + " INTEGER NOT NULL DEFAULT 0," +
            NoteColumns.GTASK_ID + " TEXT NOT NULL DEFAULT ''," +
            // v5 新增：置顶标记。默认 0，老数据升级后全部为普通排序。
            NoteColumns.IS_PINNED + " INTEGER NOT NULL DEFAULT 0," +
            // version 列初始为 0，之后每次 update 由 NotesProvider 自增，用于同步冲突检测。
            NoteColumns.VERSION + " INTEGER NOT NULL DEFAULT 0" +
        ")";

    /**
     * data 表建表语句：一行代表便签的一部分内容，用 note_id 关联 note 表。
     * data1/data2 为整型通用列，data3~data5 为文本通用列，语义由 mime_type 决定。
     */
    private static final String CREATE_DATA_TABLE_SQL =
        "CREATE TABLE " + TABLE.DATA + "(" +
            DataColumns.ID + " INTEGER PRIMARY KEY," +
            DataColumns.MIME_TYPE + " TEXT NOT NULL," +
            DataColumns.NOTE_ID + " INTEGER NOT NULL DEFAULT 0," +
            NoteColumns.CREATED_DATE + " INTEGER NOT NULL DEFAULT (strftime('%s','now') * 1000)," +
            NoteColumns.MODIFIED_DATE + " INTEGER NOT NULL DEFAULT (strftime('%s','now') * 1000)," +
            DataColumns.CONTENT + " TEXT NOT NULL DEFAULT ''," +
            // data1/data2 允许 NULL（无默认值），其余列均 NOT NULL 且给出默认值。
            DataColumns.DATA1 + " INTEGER," +
            DataColumns.DATA2 + " INTEGER," +
            DataColumns.DATA3 + " TEXT NOT NULL DEFAULT ''," +
            DataColumns.DATA4 + " TEXT NOT NULL DEFAULT ''," +
            DataColumns.DATA5 + " TEXT NOT NULL DEFAULT ''" +
        ")";

    /**
     * 为 data.note_id 建索引：按便签查正文/附件是最高频查询，
     * 且删除便签时触发器要按 note_id 级联删除，缺索引会退化为全表扫描。
     */
    private static final String CREATE_DATA_NOTE_ID_INDEX_SQL =
        "CREATE INDEX IF NOT EXISTS note_id_index ON " +
        TABLE.DATA + "(" + DataColumns.NOTE_ID + ");";

    /**
     * Increase folder's note count when move note to the folder
     */
    // 触发器（AFTER UPDATE OF parent_id）：便签换文件夹后，新父文件夹计数 +1。
    // old/new 分别指更新前后的行，这里只负责“进入”的一侧，“离开”由下一条处理。
    private static final String NOTE_INCREASE_FOLDER_COUNT_ON_UPDATE_TRIGGER =
        "CREATE TRIGGER increase_folder_count_on_update "+
        " AFTER UPDATE OF " + NoteColumns.PARENT_ID + " ON " + TABLE.NOTE +
        " BEGIN " +
        "  UPDATE " + TABLE.NOTE +
        "   SET " + NoteColumns.NOTES_COUNT + "=" + NoteColumns.NOTES_COUNT + " + 1" +
        "  WHERE " + NoteColumns.ID + "=new." + NoteColumns.PARENT_ID + ";" +
        " END";

    /**
     * Decrease folder's note count when move note from folder
     */
    // 触发器（AFTER UPDATE OF parent_id）：便签离开原文件夹，old.parent_id 计数 -1；
    // 附加 notes_count>0 兜底，防止历史脏数据把计数减成负数。
    private static final String NOTE_DECREASE_FOLDER_COUNT_ON_UPDATE_TRIGGER =
        "CREATE TRIGGER decrease_folder_count_on_update " +
        " AFTER UPDATE OF " + NoteColumns.PARENT_ID + " ON " + TABLE.NOTE +
        " BEGIN " +
        "  UPDATE " + TABLE.NOTE +
        "   SET " + NoteColumns.NOTES_COUNT + "=" + NoteColumns.NOTES_COUNT + "-1" +
        "  WHERE " + NoteColumns.ID + "=old." + NoteColumns.PARENT_ID +
        "  AND " + NoteColumns.NOTES_COUNT + ">0" + ";" +
        " END";

    /**
     * Increase folder's note count when insert new note to the folder
     */
    // 触发器（AFTER INSERT）：新增便签后，其父文件夹 notes_count 加 1。
    private static final String NOTE_INCREASE_FOLDER_COUNT_ON_INSERT_TRIGGER =
        "CREATE TRIGGER increase_folder_count_on_insert " +
        " AFTER INSERT ON " + TABLE.NOTE +
        " BEGIN " +
        "  UPDATE " + TABLE.NOTE +
        "   SET " + NoteColumns.NOTES_COUNT + "=" + NoteColumns.NOTES_COUNT + " + 1" +
        "  WHERE " + NoteColumns.ID + "=new." + NoteColumns.PARENT_ID + ";" +
        " END";

    /**
     * Decrease folder's note count when delete note from the folder
     */
    // 触发器（AFTER DELETE）：删除便签后，原父文件夹 notes_count 减 1（同样有 >0 兜底）。
    private static final String NOTE_DECREASE_FOLDER_COUNT_ON_DELETE_TRIGGER =
        "CREATE TRIGGER decrease_folder_count_on_delete " +
        " AFTER DELETE ON " + TABLE.NOTE +
        " BEGIN " +
        "  UPDATE " + TABLE.NOTE +
        "   SET " + NoteColumns.NOTES_COUNT + "=" + NoteColumns.NOTES_COUNT + "-1" +
        "  WHERE " + NoteColumns.ID + "=old." + NoteColumns.PARENT_ID +
        "  AND " + NoteColumns.NOTES_COUNT + ">0;" +
        " END";

    /**
     * Update note's content when insert data with type {@link DataConstants#NOTE}
     */
    // 触发器（data 插入）：插入正文行（mime 为 NOTE）时，把 content 回写到
    // 所属便签的 snippet，使列表页无需 join 即可显示摘要。
    private static final String DATA_UPDATE_NOTE_CONTENT_ON_INSERT_TRIGGER =
        "CREATE TRIGGER update_note_content_on_insert " +
        " AFTER INSERT ON " + TABLE.DATA +
        " WHEN new." + DataColumns.MIME_TYPE + "='" + DataConstants.NOTE + "'" +
        " BEGIN" +
        "  UPDATE " + TABLE.NOTE +
        "   SET " + NoteColumns.SNIPPET + "=new." + DataColumns.CONTENT +
        "  WHERE " + NoteColumns.ID + "=new." + DataColumns.NOTE_ID + ";" +
        " END";

    /**
     * Update note's content when data with {@link DataConstants#NOTE} type has changed
     */
    // 触发器（data 更新）：正文改动后同步刷新 note.snippet；
    // WHEN 用 old.mime_type 判断，避免把附件行的内容误当成正文。
    private static final String DATA_UPDATE_NOTE_CONTENT_ON_UPDATE_TRIGGER =
        "CREATE TRIGGER update_note_content_on_update " +
        " AFTER UPDATE ON " + TABLE.DATA +
        " WHEN old." + DataColumns.MIME_TYPE + "='" + DataConstants.NOTE + "'" +
        " BEGIN" +
        "  UPDATE " + TABLE.NOTE +
        "   SET " + NoteColumns.SNIPPET + "=new." + DataColumns.CONTENT +
        "  WHERE " + NoteColumns.ID + "=new." + DataColumns.NOTE_ID + ";" +
        " END";

    /**
     * Update note's content when data with {@link DataConstants#NOTE} type has deleted
     */
    // 触发器（data 删除）：正文行被删后把 snippet 置为空串而不是 NULL，
    // 因为该列声明为 NOT NULL。
    private static final String DATA_UPDATE_NOTE_CONTENT_ON_DELETE_TRIGGER =
        "CREATE TRIGGER update_note_content_on_delete " +
        " AFTER delete ON " + TABLE.DATA +
        " WHEN old." + DataColumns.MIME_TYPE + "='" + DataConstants.NOTE + "'" +
        " BEGIN" +
        "  UPDATE " + TABLE.NOTE +
        "   SET " + NoteColumns.SNIPPET + "=''" +
        "  WHERE " + NoteColumns.ID + "=old." + DataColumns.NOTE_ID + ";" +
        " END";

    /**
     * Delete datas belong to note which has been deleted
     */
    // 触发器（note 删除）：便签被物理删除时级联删除它的全部 data 行，避免孤儿数据。
    private static final String NOTE_DELETE_DATA_ON_DELETE_TRIGGER =
        "CREATE TRIGGER delete_data_on_delete " +
        " AFTER DELETE ON " + TABLE.NOTE +
        " BEGIN" +
        "  DELETE FROM " + TABLE.DATA +
        "   WHERE " + DataColumns.NOTE_ID + "=old." + NoteColumns.ID + ";" +
        " END";

    /**
     * Delete notes belong to folder which has been deleted
     */
    // 触发器（note 删除）：删除文件夹时级联删除其下所有子便签；
    // 子便签的 data 行再由上面的 delete_data_on_delete 继续级联。
    private static final String FOLDER_DELETE_NOTES_ON_DELETE_TRIGGER =
        "CREATE TRIGGER folder_delete_notes_on_delete " +
        " AFTER DELETE ON " + TABLE.NOTE +
        " BEGIN" +
        "  DELETE FROM " + TABLE.NOTE +
        "   WHERE " + NoteColumns.PARENT_ID + "=old." + NoteColumns.ID + ";" +
        " END";

    /**
     * Move notes belong to folder which has been moved to trash folder
     */
    // 触发器（note 更新）：文件夹被移入回收站时，把它下面的便签一并改为回收站，
    // 从而实现“删除文件夹等于软删除其中便签”的语义。
    private static final String FOLDER_MOVE_NOTES_ON_TRASH_TRIGGER =
        "CREATE TRIGGER folder_move_notes_on_trash " +
        " AFTER UPDATE ON " + TABLE.NOTE +
        " WHEN new." + NoteColumns.PARENT_ID + "=" + Notes.ID_TRASH_FOLER +
        " BEGIN" +
        "  UPDATE " + TABLE.NOTE +
        "   SET " + NoteColumns.PARENT_ID + "=" + Notes.ID_TRASH_FOLER +
        "  WHERE " + NoteColumns.PARENT_ID + "=old." + NoteColumns.ID + ";" +
        " END";

    /**
     * 构造数据库帮助类。
     *
     * @param context 用于定位数据库文件的上下文，内部只保留 ApplicationContext
     * 说明：构造时不会建库，首次 getReadableDatabase/getWritableDatabase 才真正打开。
     */
    public NotesDatabaseHelper(Context context) {
        // 第 3 个参数 CursorFactory 传 null 用系统默认实现；版本号决定是否走 onUpgrade。
        super(context, DB_NAME, null, DB_VERSION);
    }

    /**
     * 创建 note 表并完成初始化：建表 → 重建触发器 → 插入 4 个系统文件夹。
     *
     * @param db 已打开的数据库
     * 副作用：执行 DDL/DML；仅应在 onCreate 与破坏性升级时调用。
     */
    public void createNoteTable(SQLiteDatabase db) {
        // 建表后立即注册触发器，保证随后插入系统文件夹时计数逻辑已经生效。
        db.execSQL(CREATE_NOTE_TABLE_SQL);
        // 重建触发器采用 DROP IF EXISTS + CREATE，因此该流程可重复执行。
        reCreateNoteTableTriggers(db);
        // 插入 ID 为 0/-1/-2/-3 的系统文件夹，构成便签树的固定骨架。
        createSystemFolder(db);
        Log.d(TAG, "note table has been created");
    }

    /**
     * 先删除再重建 note 表相关的 7 个触发器。
     *
     * @param db 已打开的数据库
     * 说明：SQLite 不支持 CREATE OR REPLACE TRIGGER，只能先 DROP 再 CREATE；
     * 该流程可重复执行，升级脚本也复用它。
     */
    private void reCreateNoteTableTriggers(SQLiteDatabase db) {
        // 逐个 DROP IF EXISTS，兼容“首次创建”和“升级重建”两种场景。
        db.execSQL("DROP TRIGGER IF EXISTS increase_folder_count_on_update");
        db.execSQL("DROP TRIGGER IF EXISTS decrease_folder_count_on_update");
        db.execSQL("DROP TRIGGER IF EXISTS decrease_folder_count_on_delete");
        db.execSQL("DROP TRIGGER IF EXISTS delete_data_on_delete");
        db.execSQL("DROP TRIGGER IF EXISTS increase_folder_count_on_insert");
        db.execSQL("DROP TRIGGER IF EXISTS folder_delete_notes_on_delete");
        db.execSQL("DROP TRIGGER IF EXISTS folder_move_notes_on_trash");

        db.execSQL(NOTE_INCREASE_FOLDER_COUNT_ON_UPDATE_TRIGGER);
        db.execSQL(NOTE_DECREASE_FOLDER_COUNT_ON_UPDATE_TRIGGER);
        db.execSQL(NOTE_DECREASE_FOLDER_COUNT_ON_DELETE_TRIGGER);
        db.execSQL(NOTE_DELETE_DATA_ON_DELETE_TRIGGER);
        db.execSQL(NOTE_INCREASE_FOLDER_COUNT_ON_INSERT_TRIGGER);
        db.execSQL(FOLDER_DELETE_NOTES_ON_DELETE_TRIGGER);
        db.execSQL(FOLDER_MOVE_NOTES_ON_TRASH_TRIGGER);
    }

    /**
     * 插入 4 个系统文件夹记录：通话记录、根、临时、回收站。
     *
     * @param db 已打开的数据库
     * 说明：这些行的 _id 取 Notes.ID_* 负数常量、type 为 TYPE_SYSTEM，
     * 上层据此禁止重命名与删除。
     */
    private void createSystemFolder(SQLiteDatabase db) {
        // 复用同一个 ContentValues，每次 insert 前 clear，避免字段串到下一行。
        ContentValues values = new ContentValues();

        /**
         * call record foler for call notes
         */
        // 通话记录文件夹：存放 CallNote 类型的便签。
        values.put(NoteColumns.ID, Notes.ID_CALL_RECORD_FOLDER);
        values.put(NoteColumns.TYPE, Notes.TYPE_SYSTEM);
        db.insert(TABLE.NOTE, null, values);

        /**
         * root folder which is default folder
         */
        values.clear();
        // 根文件夹（ID 0）：默认文件夹，未指定父节点的新便签落在它下面。
        values.put(NoteColumns.ID, Notes.ID_ROOT_FOLDER);
        values.put(NoteColumns.TYPE, Notes.TYPE_SYSTEM);
        db.insert(TABLE.NOTE, null, values);

        /**
         * temporary folder which is used for moving note
         */
        values.clear();
        // 临时文件夹（ID -1）：移动便签先放这里，防止中途失败导致父子关系错乱。
        values.put(NoteColumns.ID, Notes.ID_TEMPARAY_FOLDER);
        values.put(NoteColumns.TYPE, Notes.TYPE_SYSTEM);
        db.insert(TABLE.NOTE, null, values);

        /**
         * create trash folder
         */
        values.clear();
        // 回收站（ID -3）：删除便签只是把 parent_id 改成它，因此可以恢复。
        values.put(NoteColumns.ID, Notes.ID_TRASH_FOLER);
        values.put(NoteColumns.TYPE, Notes.TYPE_SYSTEM);
        db.insert(TABLE.NOTE, null, values);
    }

    /**
     * 创建 data 表、重建其触发器并建立 note_id 索引。
     *
     * @param db 已打开的数据库
     * 副作用：执行 DDL 并重建 3 个正文同步触发器。
     */
    public void createDataTable(SQLiteDatabase db) {
        // 先建表，触发器依赖表结构；索引最后建，避免插入阶段反复维护索引。
        db.execSQL(CREATE_DATA_TABLE_SQL);
        reCreateDataTableTriggers(db);
        db.execSQL(CREATE_DATA_NOTE_ID_INDEX_SQL);
        Log.d(TAG, "data table has been created");
    }

    /**
     * 先删除再重建 data 表相关的 3 个触发器（正文插入/更新/删除时同步 snippet）。
     *
     * @param db 已打开的数据库
     */
    private void reCreateDataTableTriggers(SQLiteDatabase db) {
        db.execSQL("DROP TRIGGER IF EXISTS update_note_content_on_insert");
        db.execSQL("DROP TRIGGER IF EXISTS update_note_content_on_update");
        db.execSQL("DROP TRIGGER IF EXISTS update_note_content_on_delete");

        db.execSQL(DATA_UPDATE_NOTE_CONTENT_ON_INSERT_TRIGGER);
        db.execSQL(DATA_UPDATE_NOTE_CONTENT_ON_UPDATE_TRIGGER);
        db.execSQL(DATA_UPDATE_NOTE_CONTENT_ON_DELETE_TRIGGER);
    }

    /**
     * 获取进程内唯一的数据库帮助类实例。
     *
     * @param context 任意 Context，SQLiteOpenHelper 内部会转成 ApplicationContext
     * @return 全局共享的 NotesDatabaseHelper
     * 说明：方法级 synchronized，首次并发调用也只会创建一个实例。
     */
    static synchronized NotesDatabaseHelper getInstance(Context context) {
        // 整个方法加锁：实例创建频率极低，无需拆成双重检查锁。
        if (mInstance == null) {
            mInstance = new NotesDatabaseHelper(context);
        }
        return mInstance;
    }

    /**
     * 数据库首次创建时回调（DB 文件不存在）。
     *
     * @param db 新建的空数据库
     * 副作用：建两张表、注册 10 个触发器、插入 4 个系统文件夹。
     */
    @Override
    public void onCreate(SQLiteDatabase db) {
        createNoteTable(db);
        createDataTable(db);
    }

    /**
     * 版本升级回调，按 oldVersion 逐级迁移到 newVersion。
     *
     * @param db 待升级的数据库
     * @param oldVersion 设备上已安装的旧版本号
     * @param newVersion 当前代码中的 DB_VERSION
     * @throws IllegalStateException 迁移后版本仍不等于 newVersion 时抛出
     * 说明：v1→v2 重建表（丢数据），v2→v3 加 gtask_id 列与回收站，
     * v3→v4 加 version 列，v4→v5 加 is_pinned 列；只有 v2→v3 之后需要重建触发器。
     */
    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        // reCreateTriggers 标记本次升级是否需要重建触发器（v3 起才引入触发器体系）。
        boolean reCreateTriggers = false;

        if (oldVersion == 1) {
            // v2 是破坏性重建，且 createNoteTable 使用当前最新建表 SQL，
            // 重建后数据库已具备 v3/v4/v5 的全部列，不能再逐级执行 ALTER。
            upgradeToV2(db);
            oldVersion = newVersion;
        } else {
            // 逐级推进：每轮只处理一个版本，避免旧实现中 skipV2 导致后续分支被跳过。
            while (oldVersion < newVersion) {
                switch (oldVersion) {
                    case 2:
                        upgradeToV3(db);
                        reCreateTriggers = true;
                        break;
                    case 3:
                        upgradeToV4(db);
                        break;
                    case 4:
                        upgradeToV5(db);
                        break;
                    default:
                        throw new IllegalStateException("Unknown notes database version "
                                + oldVersion);
                }
                oldVersion++;
            }
        }

        // 触发器重建放在结构变更之后，确保触发器引用的列都已存在。
        if (reCreateTriggers) {
            reCreateNoteTableTriggers(db);
            reCreateDataTableTriggers(db);
        }

        // 版本号必须精确等于 newVersion；不等说明漏写了升级分支，抛异常尽早暴露。
        if (oldVersion != newVersion) {
            throw new IllegalStateException("Upgrade notes database to version " + newVersion
                    + "fails");
        }
    }

    /**
     * 升级到 v2：直接删表重建（该版本没有数据迁移逻辑）。
     *
     * @param db 待升级数据库
     * 注意：属于破坏性升级，会清空用户数据。
     */
    private void upgradeToV2(SQLiteDatabase db) {
        // DROP TABLE 会连带删除表上的触发器，因此重建后必须重新注册触发器。
        db.execSQL("DROP TABLE IF EXISTS " + TABLE.NOTE);
        db.execSQL("DROP TABLE IF EXISTS " + TABLE.DATA);
        createNoteTable(db);
        createDataTable(db);
    }

    /**
     * 升级到 v3：删除废弃触发器、新增 gtask_id 列、补建回收站文件夹。
     *
     * @param db 待升级数据库
     * 说明：SQLite 的 ALTER TABLE ADD COLUMN 不重写表数据，代价很低。
     */
    private void upgradeToV3(SQLiteDatabase db) {
        // 这三个修改时间触发器在 v3 起被 NotesProvider 的版本自增逻辑取代。
        // drop unused triggers
        db.execSQL("DROP TRIGGER IF EXISTS update_note_modified_date_on_insert");
        db.execSQL("DROP TRIGGER IF EXISTS update_note_modified_date_on_delete");
        db.execSQL("DROP TRIGGER IF EXISTS update_note_modified_date_on_update");
        // 新增列必须给默认值，否则已有行会违反 NOT NULL 约束。
        // add a column for gtask id
        db.execSQL("ALTER TABLE " + TABLE.NOTE + " ADD COLUMN " + NoteColumns.GTASK_ID
                + " TEXT NOT NULL DEFAULT ''");
        // 老库没有回收站文件夹，这里补一条，保证 ID_TRASH_FOLER 始终可引用。
        // add a trash system folder
        ContentValues values = new ContentValues();
        values.put(NoteColumns.ID, Notes.ID_TRASH_FOLER);
        values.put(NoteColumns.TYPE, Notes.TYPE_SYSTEM);
        db.insert(TABLE.NOTE, null, values);
    }

    /**
     * 升级到 v4：为 note 表增加 version 列，用于同步冲突检测。
     *
     * @param db 待升级数据库
     */
    private void upgradeToV4(SQLiteDatabase db) {
        // 默认 0 表示尚未产生版本；此后每次 update 由 NotesProvider 自增。
        db.execSQL("ALTER TABLE " + TABLE.NOTE + " ADD COLUMN " + NoteColumns.VERSION
                + " INTEGER NOT NULL DEFAULT 0");
    }

    /**
     * 升级到 v5：为 note 表增加置顶标记，用于文件夹内置顶排序。
     *
     * @param db 待升级数据库
     * 说明：旧数据默认 0（不置顶），不需要回填或重建触发器。
     */
    private void upgradeToV5(SQLiteDatabase db) {
        db.execSQL("ALTER TABLE " + TABLE.NOTE + " ADD COLUMN " + NoteColumns.IS_PINNED
                + " INTEGER NOT NULL DEFAULT 0");
    }
}
