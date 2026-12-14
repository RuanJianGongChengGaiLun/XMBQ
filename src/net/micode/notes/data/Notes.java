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

import android.net.Uri;
/**
 * Notes 是 data 层的“协议契约”类，集中定义便签库的 schema 常量与 ContentProvider 入口。
 *
 * 架构位置：上层 UI（便签列表、编辑页、桌面 widget）不直接拼 SQL，而是通过这里的
 * 列常量、Uri 与 MIME 类型，经 NotesProvider 访问底层 SQLite。
 *
 * 协作关系：NotesProvider 用 AUTHORITY 与 UriMatcher 做路由，并引用两类列常量；
 * NotesDatabaseHelper 用 NoteColumns / DataColumns 建表并注册触发器。
 *
 * 注意：这里所有字符串列名就是数据库真实列名，改动会破坏已安装用户的数据库兼容性。
 */
public class Notes {
    /** ContentProvider 的 authority，须与 AndroidManifest 中 provider 注册值一致。 */
    public static final String AUTHORITY = "micode_notes";
    /** Logcat 统一标签，便于用 "Notes" 过滤 data 层日志。 */
    public static final String TAG = "Notes";
    /** 记录类型：普通便签，对应 note 表 type 列的取值。 */
    public static final int TYPE_NOTE     = 0;
    /** 记录类型：用户自建文件夹。 */
    public static final int TYPE_FOLDER   = 1;
    /** 记录类型：系统内置文件夹（根/临时/通话记录/回收站），不允许删除。 */
    public static final int TYPE_SYSTEM   = 2;

    /**
     * Following IDs are system folders' identifiers
     * {@link Notes#ID_ROOT_FOLDER } is default folder
     * {@link Notes#ID_TEMPARAY_FOLDER } is for notes belonging no folder
     * {@link Notes#ID_CALL_RECORD_FOLDER} is to store call records
     *
     * 这四个 ID 为系统文件夹的保留值：0 根目录、-1 临时、-2 通话记录、-3 回收站。
     */
    /** 根文件夹 ID（0）：默认文件夹，新便签未指定父节点时落在这里。 */
    public static final int ID_ROOT_FOLDER = 0;
    /** 临时文件夹 ID（-1，拼写保留原样 TEMPARAY）：移动便签时作中转，防止半途失败。 */
    public static final int ID_TEMPARAY_FOLDER = -1;
    /** 通话记录文件夹 ID（-2）：CallNote 类型的便签统一挂在该文件夹下。 */
    public static final int ID_CALL_RECORD_FOLDER = -2;
    /** 回收站文件夹 ID（-3）：删除便签只是改 parent_id 指向它，可恢复。 */
    public static final int ID_TRASH_FOLER = -3;

    /** Intent 附加数据：闹钟提醒时间（毫秒时间戳）。 */
    public static final String INTENT_EXTRA_ALERT_DATE = "net.micode.notes.alert_date";
    /** Intent 附加数据：便签背景色资源 id。 */
    public static final String INTENT_EXTRA_BACKGROUND_ID = "net.micode.notes.background_color_id";
    /** Intent 附加数据：桌面 widget 的 id。 */
    public static final String INTENT_EXTRA_WIDGET_ID = "net.micode.notes.widget_id";
    /** Intent 附加数据：widget 尺寸类型（TYPE_WIDGET_2X / TYPE_WIDGET_4X）。 */
    public static final String INTENT_EXTRA_WIDGET_TYPE = "net.micode.notes.widget_type";
    /** Intent 附加数据：便签所属文件夹 id。 */
    public static final String INTENT_EXTRA_FOLDER_ID = "net.micode.notes.folder_id";
    /** Intent 附加数据：通话记录对应的通话时刻。 */
    public static final String INTENT_EXTRA_CALL_DATE = "net.micode.notes.call_date";

    /** widget 类型非法值：表示该便签未绑定任何 widget，是默认状态。 */
    public static final int TYPE_WIDGET_INVALIDE      = -1;
    /** 2x2 尺寸的桌面 widget。 */
    public static final int TYPE_WIDGET_2X            = 0;
    /** 4x4 尺寸的桌面 widget。 */
    public static final int TYPE_WIDGET_4X            = 1;

    /**
     * 便签数据类型常量集合：区分文本便签与通话记录便签。
     * 值取自 TextNote / CallNote 的 CONTENT_ITEM_TYPE，写入 data 表的 mime_type 列。
     */
    public static class DataConstants {
        /** 文本便签的 MIME 类型，作为 data.mime_type 的取值。 */
        public static final String NOTE = TextNote.CONTENT_ITEM_TYPE;
        /** 通话记录便签的 MIME 类型。 */
        public static final String CALL_NOTE = CallNote.CONTENT_ITEM_TYPE;
    }

    /**
     * Uri to query all notes and folders
     *
     * 便签/文件夹入口：content://micode_notes/note，查询映射到 note 表。
     */
    public static final Uri CONTENT_NOTE_URI = Uri.parse("content://" + AUTHORITY + "/note");

    /**
     * Uri to query data
     *
     * 便签明细入口：content://micode_notes/data，查询映射到 data 表。
     */
    public static final Uri CONTENT_DATA_URI = Uri.parse("content://" + AUTHORITY + "/data");

    /**
     * note 表的列定义。每行既可能是便签也可能是文件夹，由 type 列区分：
     * 文件夹用 notes_count 维护子便签数量，便签用 snippet 存正文摘要。
     */
    public interface NoteColumns {
        /**
         * The unique ID for a row
         * <P> Type: INTEGER (long) </P>
         *
         * 主键 _id，INTEGER PRIMARY KEY；系统文件夹使用负数固定值。
         */
        public static final String ID = "_id";

        /**
         * The parent's id for note or folder
         * <P> Type: INTEGER (long) </P>
         *
         * 父节点 id：文件夹或系统文件夹的 _id；默认 0 表示根文件夹。
         */
        public static final String PARENT_ID = "parent_id";

        /**
         * Created data for note or folder
         * <P> Type: INTEGER (long) </P>
         *
         * 创建时间，毫秒时间戳，建表时默认 strftime('%s','now')*1000（精度到秒）。
         */
        public static final String CREATED_DATE = "created_date";

        /**
         * Latest modified date
         * <P> Type: INTEGER (long) </P>
         *
         * 最后修改时间，毫秒时间戳，由上层在更新时显式写入。
         */
        public static final String MODIFIED_DATE = "modified_date";


        /**
         * Alert date
         * <P> Type: INTEGER (long) </P>
         *
         * 闹钟提醒时间，毫秒时间戳；默认 0 表示未设置提醒。
         */
        public static final String ALERTED_DATE = "alert_date";

        /**
         * Folder's name or text content of note
         * <P> Type: TEXT </P>
         *
         * 文件夹存标题，便签存正文摘要（正文首段），供列表页直接展示。
         */
        public static final String SNIPPET = "snippet";

        /**
         * Note's widget id
         * <P> Type: INTEGER (long) </P>
         *
         * 绑定的桌面 widget id；默认 0 表示未绑定。
         */
        public static final String WIDGET_ID = "widget_id";

        /**
         * Note's widget type
         * <P> Type: INTEGER (long) </P>
         *
         * widget 尺寸类型，取值见 TYPE_WIDGET_*；默认 -1 表示无 widget。
         */
        public static final String WIDGET_TYPE = "widget_type";

        /**
         * Note's background color's id
         * <P> Type: INTEGER (long) </P>
         *
         * 背景色资源 id；默认 0 表示跟随主题默认色。
         */
        public static final String BG_COLOR_ID = "bg_color_id";

        /**
         * For text note, it doesn't has attachment, for multi-media
         * note, it has at least one attachment
         * <P> Type: INTEGER </P>
         *
         * 是否有附件：0 为纯文本便签，1 为多媒体便签；由应用层维护，无触发器。
         */
        public static final String HAS_ATTACHMENT = "has_attachment";

        /**
         * Folder's count of notes
         * <P> Type: INTEGER (long) </P>
         *
         * 文件夹内便签数量；由 4 条 note 触发器自动加减，业务代码不要手工改。
         */
        public static final String NOTES_COUNT = "notes_count";

        /**
         * The file type: folder or note
         * <P> Type: INTEGER </P>
         *
         * 记录类型：TYPE_NOTE / TYPE_FOLDER / TYPE_SYSTEM，默认 0。
         */
        public static final String TYPE = "type";

        /**
         * The last sync id
         * <P> Type: INTEGER (long) </P>
         *
         * 服务端同步 id，本地新建为 0；与 gtask 同步时用于去重。
         */
        public static final String SYNC_ID = "sync_id";

        /**
         * Sign to indicate local modified or not
         * <P> Type: INTEGER </P>
         *
         * 本地修改标记：1 表示有未同步改动，同步成功后清零。
         */
        public static final String LOCAL_MODIFIED = "local_modified";

        /**
         * Original parent id before moving into temporary folder
         * <P> Type : INTEGER </P>
         *
         * 移入临时文件夹前的原父 id，用于撤销移动或从回收站恢复。
         */
        public static final String ORIGIN_PARENT_ID = "origin_parent_id";

        /**
         * The gtask id
         * <P> Type : TEXT </P>
         *
         * Google Tasks 侧的任务 id；空串表示未关联。
         */
        public static final String GTASK_ID = "gtask_id";

        /**
         * Whether the note is pinned to the top of its folder
         * <P> Type : INTEGER (0/1) </P>
         *
         * 置顶标记：1 表示在所属文件夹内排在最前，0 表示普通排序；
         * 仅对 TYPE_NOTE 生效，文件夹忽略该列。默认 0，由 v5 升级新增。
         */
        public static final String IS_PINNED = "is_pinned";

        /**
         * The version code
         * <P> Type : INTEGER (long) </P>
         *
         * 记录版本号：每次 update 自增，供同步冲突检测使用，默认 0。
         */
        public static final String VERSION = "version";
    }

    /**
     * data 表的列定义。一张便签的正文与附件拆成多条 data 行，
     * 通过 note_id 关联 note 表；data1~data5 的语义由 mime_type 决定。
     */
    public interface DataColumns {
        /**
         * The unique ID for a row
         * <P> Type: INTEGER (long) </P>
         *
         * 主键 _id。
         */
        public static final String ID = "_id";

        /**
         * The MIME type of the item represented by this row.
         * <P> Type: Text </P>
         *
         * 数据类型 MIME，取值如 DataConstants.NOTE / CALL_NOTE。
         */
        public static final String MIME_TYPE = "mime_type";

        /**
         * The reference id to note that this data belongs to
         * <P> Type: INTEGER (long) </P>
         *
         * 所属便签 id，指向 note._id；删除便签时由触发器级联删除。
         */
        public static final String NOTE_ID = "note_id";

        /**
         * Created data for note or folder
         * <P> Type: INTEGER (long) </P>
         *
         * 创建时间，毫秒时间戳。
         */
        public static final String CREATED_DATE = "created_date";

        /**
         * Latest modified date
         * <P> Type: INTEGER (long) </P>
         *
         * 最后修改时间，毫秒时间戳。
         */
        public static final String MODIFIED_DATE = "modified_date";

        /**
         * Data's content
         * <P> Type: TEXT </P>
         *
         * 数据正文：文本便签即为便签内容，其他类型可为空串。
         */
        public static final String CONTENT = "content";


        /**
         * Generic data column, the meaning is {@link #MIMETYPE} specific, used for
         * integer data type
         * <P> Type: INTEGER </P>
         *
         * 通用整型列 1：文本便签存编辑模式 MODE，通话便签存 CALL_DATE。
         */
        public static final String DATA1 = "data1";

        /**
         * Generic data column, the meaning is {@link #MIMETYPE} specific, used for
         * integer data type
         * <P> Type: INTEGER </P>
         *
         * 通用整型列 2：当前版本未使用，按 mime_type 预留。
         */
        public static final String DATA2 = "data2";

        /**
         * Generic data column, the meaning is {@link #MIMETYPE} specific, used for
         * TEXT data type
         * <P> Type: TEXT </P>
         *
         * 通用文本列 3：通话便签存 PHONE_NUMBER。
         */
        public static final String DATA3 = "data3";

        /**
         * Generic data column, the meaning is {@link #MIMETYPE} specific, used for
         * TEXT data type
         * <P> Type: TEXT </P>
         *
         * 通用文本列 4：预留，语义由 mime_type 解释。
         */
        public static final String DATA4 = "data4";

        /**
         * Generic data column, the meaning is {@link #MIMETYPE} specific, used for
         * TEXT data type
         * <P> Type: TEXT </P>
         *
         * 通用文本列 5：预留，语义由 mime_type 解释。
         */
        public static final String DATA5 = "data5";
    }

    /** 文本便签的 data 行投影：复用 data1 存编辑模式，并提供专属 MIME 与 Uri。 */
    public static final class TextNote implements DataColumns {
        /**
         * Mode to indicate the text in check list mode or not
         * <P> Type: Integer 1:check list mode 0: normal mode </P>
         *
         * 编辑模式：1 为清单模式，0 为普通文本模式；映射到 data1 列。
         */
        public static final String MODE = DATA1;

        /** MODE 的取值：清单（待办）模式。 */
        public static final int MODE_CHECK_LIST = 1;

        /** 文本便签集合的 MIME（dir 表示多条）。 */
        public static final String CONTENT_TYPE = "vnd.android.cursor.dir/text_note";

        /** 单条文本便签的 MIME（item 表示单条）。 */
        public static final String CONTENT_ITEM_TYPE = "vnd.android.cursor.item/text_note";

        /** 文本便签集合 Uri，便于按 MIME 直接查询该类数据。 */
        public static final Uri CONTENT_URI = Uri.parse("content://" + AUTHORITY + "/text_note");
    }

    /** 通话记录便签的 data 行投影：data1 存通话时间，data3 存电话号。 */
    public static final class CallNote implements DataColumns {
        /**
         * Call date for this record
         * <P> Type: INTEGER (long) </P>
         *
         * 通话时间，毫秒时间戳；映射到 data1 列。
         */
        public static final String CALL_DATE = DATA1;

        /**
         * Phone number for this record
         * <P> Type: TEXT </P>
         *
         * 对方电话号码，映射到 data3 列。
         */
        public static final String PHONE_NUMBER = DATA3;

        /** 通话便签集合的 MIME 类型。 */
        public static final String CONTENT_TYPE = "vnd.android.cursor.dir/call_note";

        /** 单条通话便签的 MIME 类型。 */
        public static final String CONTENT_ITEM_TYPE = "vnd.android.cursor.item/call_note";

        /** 通话便签集合 Uri。 */
        public static final Uri CONTENT_URI = Uri.parse("content://" + AUTHORITY + "/call_note");
    }
}
