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

package net.micode.notes.model;

import android.appwidget.AppWidgetManager;
import android.content.ContentUris;
import android.content.Context;
import android.database.Cursor;
import android.text.TextUtils;
import android.util.Log;

import net.micode.notes.data.Notes;
import net.micode.notes.data.Notes.CallNote;
import net.micode.notes.data.Notes.DataColumns;
import net.micode.notes.data.Notes.DataConstants;
import net.micode.notes.data.Notes.NoteColumns;
import net.micode.notes.data.Notes.TextNote;
import net.micode.notes.tool.ResourceParser.NoteBgResources;


/**
 * 便签业务模型：把一条便签的界面状态与数据库记录关联起来。
 * <p>职责：加载 note/data 两张表的数据到内存字段，提供修改入口（提醒、背景色、
 * 清单模式、正文、小部件等），并在 saveNote 时统一写库。</p>
 * <p>协作关系：内部持有一个 {@link Note} 负责增量写库；通过 ContentResolver
 * 查询 Notes.CONTENT_NOTE_URI 与 Notes.CONTENT_DATA_URI；通过
 * NoteSettingChangedListener 通知界面与小部件刷新。</p>
 */
public class WorkingNote {
    // Note for the working note
    private Note mNote; // 负责增量缓存与写库的 Note 实例
    // Note Id
    private long mNoteId; // note 表主键，0 表示尚未入库的新便签
    // Note content
    private String mContent; // 正文缓存，对应 data 表 CONTENT 列
    // Note mode
    private int mMode; // 清单模式（普通/清单），对应 data 表 MODE 列

    private long mAlertDate; // 提醒时间戳（毫秒），0 表示无提醒

    private long mModifiedDate; // 最后修改时间，来自 note 表 MODIFIED_DATE

    private int mBgColorId; // 背景色 id，经 NoteBgResources 映射为具体资源

    private int mWidgetId; // 桌面小部件 id，INVALID_APPWIDGET_ID 表示未绑定

    private int mWidgetType; // 小部件类型，TYPE_WIDGET_INVALIDE 表示无效

    private long mFolderId; // 所属文件夹的 note 表主键

    private Context mContext; // 上下文，用于获取 ContentResolver 与资源

    private static final String TAG = "WorkingNote"; // 日志标签

    private boolean mIsDeleted; // 删除标记：true 时 saveNote 直接放弃保存

    private boolean mPinned; // 置顶标记，对应 note 表 IS_PINNED 列

    // 设置变更回调，可为 null（无界面监听时）
    private NoteSettingChangedListener mNoteSettingStatusListener;

    /**
     * data 表查询投影。数组顺序必须与下方 DATA_*_COLUMN 索引常量严格一致，
     * 否则 cursor.getXxx(索引) 会取错列。
     */
    public static final String[] DATA_PROJECTION = new String[] {
            DataColumns.ID,
            DataColumns.CONTENT,
            DataColumns.MIME_TYPE,
            DataColumns.DATA1,
            DataColumns.DATA2,
            DataColumns.DATA3,
            DataColumns.DATA4,
    };

    /**
     * note 表查询投影，顺序与下方 NOTE_*_COLUMN 索引常量一一对应。
     */
    public static final String[] NOTE_PROJECTION = new String[] {
            NoteColumns.PARENT_ID,
            NoteColumns.ALERTED_DATE,
            NoteColumns.BG_COLOR_ID,
            NoteColumns.WIDGET_ID,
            NoteColumns.WIDGET_TYPE,
            NoteColumns.MODIFIED_DATE,
            NoteColumns.IS_PINNED
    };

    // 以下索引对应 DATA_PROJECTION 的下标：0=ID，1=CONTENT，2=MIME_TYPE，
    // 3=DATA1（清单模式 MODE）；投影顺序一旦调整，这里的常量必须同步修改。
    private static final int DATA_ID_COLUMN = 0; // data 表主键

    private static final int DATA_CONTENT_COLUMN = 1; // 正文内容

    private static final int DATA_MIME_TYPE_COLUMN = 2; // 记录类型（正文/通话）

    /** 清单模式列，对应投影第 4 项 DataColumns.DATA1。 */
    private static final int DATA_MODE_COLUMN = 3;

    // 以下索引对应 NOTE_PROJECTION 的下标，顺序与投影数组保持一致。
    private static final int NOTE_PARENT_ID_COLUMN = 0; // 所属文件夹 id

    private static final int NOTE_ALERTED_DATE_COLUMN = 1; // 提醒时间

    private static final int NOTE_BG_COLOR_ID_COLUMN = 2; // 背景色 id

    private static final int NOTE_WIDGET_ID_COLUMN = 3; // 小部件 id

    private static final int NOTE_WIDGET_TYPE_COLUMN = 4; // 小部件类型

    private static final int NOTE_MODIFIED_DATE_COLUMN = 5; // 修改时间

    private static final int NOTE_PINNED_COLUMN = 6; // 是否置顶

    // New note construct
    /**
     * 构造尚未入库的新便签：noteId 置 0，初始化默认字段，不查询数据库。
     *
     * @param context 上下文
     * @param folderId 所属文件夹主键
     */
    private WorkingNote(Context context, long folderId) {
        mContext = context;
        mAlertDate = 0;
        mModifiedDate = System.currentTimeMillis(); // 新便签以当前时间作为初始修改时间
        mFolderId = folderId;
        mNote = new Note();
        mNoteId = 0;
        mIsDeleted = false;
        mMode = 0;
        mWidgetType = Notes.TYPE_WIDGET_INVALIDE;
    }

    // Existing note construct
    /**
     * 构造已存在的便签：保存主键与文件夹后立即 loadNote 读取数据库。
     *
     * @param context 上下文
     * @param noteId note 表主键
     * @param folderId 所属文件夹主键（loadNote 会以数据库中的值为准覆盖）
     * @throws IllegalArgumentException 当 note 或 data 记录不存在时抛出
     */
    private WorkingNote(Context context, long noteId, long folderId) {
        mContext = context;
        mNoteId = noteId;
        mFolderId = folderId;
        mIsDeleted = false;
        mNote = new Note();
        loadNote();
    }

    /**
     * 按主键加载 note 表的一行，填充文件夹、背景色、小部件、提醒与修改时间，
     * 然后继续加载 data 表内容。
     *
     * <p>注意：记录不存在时 cursor 非 null 但 moveToFirst 为 false，
     * 此时各字段保持默认值，不会报错。</p>
     *
     * @throws IllegalArgumentException 游标为 null（查询失败）时抛出
     */
    private void loadNote() {
        Cursor cursor = mContext.getContentResolver().query(
                ContentUris.withAppendedId(Notes.CONTENT_NOTE_URI, mNoteId), NOTE_PROJECTION, null,
                null, null); // 按主键查询单条 note 记录

        if (cursor != null) { // 注意：这里把 cursor == null 当作“便签不存在”
            if (cursor.moveToFirst()) {
                mFolderId = cursor.getLong(NOTE_PARENT_ID_COLUMN);
                mBgColorId = cursor.getInt(NOTE_BG_COLOR_ID_COLUMN);
                mWidgetId = cursor.getInt(NOTE_WIDGET_ID_COLUMN);
                mWidgetType = cursor.getInt(NOTE_WIDGET_TYPE_COLUMN);
                mAlertDate = cursor.getLong(NOTE_ALERTED_DATE_COLUMN);
                mModifiedDate = cursor.getLong(NOTE_MODIFIED_DATE_COLUMN);
                mPinned = cursor.getInt(NOTE_PINNED_COLUMN) > 0;
            }
            cursor.close(); // 无论是否读到数据都要关闭游标，防止泄漏
        } else { // 查询失败（uri 非法或 Provider 异常）才进入此分支
            Log.e(TAG, "No note with id:" + mNoteId);
            // 抛出运行时异常，由上层捕获后按错误处理
            throw new IllegalArgumentException("Unable to find note with id " + mNoteId);
        }
        loadNoteData(); // note 行读取完成后再读 data 表
    }

    /**
     * 查询 data 表中属于当前便签的所有记录，按 MIME_TYPE 分派处理：
     * 正文行填充 mContent/mMode 并记录 text 主键，通话行只记录 call 主键。
     *
     * @throws IllegalArgumentException 游标为 null 时抛出
     */
    private void loadNoteData() {
        // 用 NOTE_ID 过滤出该便签的所有 data 行
        Cursor cursor = mContext.getContentResolver().query(Notes.CONTENT_DATA_URI, DATA_PROJECTION,
                DataColumns.NOTE_ID + "=?", new String[] {
                    String.valueOf(mNoteId)
                }, null);

        if (cursor != null) { // 注意：与 loadNote 相同，cursor 为 null 即视为数据缺失
            if (cursor.moveToFirst()) {
                do {
                    // MIME_TYPE 区分正文行与通话行
                    String type = cursor.getString(DATA_MIME_TYPE_COLUMN);
                    if (DataConstants.NOTE.equals(type)) {
                        mContent = cursor.getString(DATA_CONTENT_COLUMN);
                        mMode = cursor.getInt(DATA_MODE_COLUMN);
                        // 回填 text 主键，后续更新走 update 而非 insert
                        mNote.setTextDataId(cursor.getLong(DATA_ID_COLUMN));
                    } else if (DataConstants.CALL_NOTE.equals(type)) {
                        // 通话记录只需要主键，后续同样走 update
                        mNote.setCallDataId(cursor.getLong(DATA_ID_COLUMN));
                    } else {
                        // 未知类型只记录日志，不影响其他行
                        Log.d(TAG, "Wrong note type with type:" + type);
                    }
                } while (cursor.moveToNext()); // 一条便签可能同时有正文行和通话行，需要遍历完
            }
            cursor.close(); // 遍历结束关闭游标
        } else {
            Log.e(TAG, "No data with id:" + mNoteId);
            // 数据缺失视为异常，交由调用方处理
            throw new IllegalArgumentException("Unable to find note's data with id " + mNoteId);
        }
    }

    /**
     * 创建一条未入库的空便签，并应用默认背景色与小部件信息。
     *
     * @param context 上下文
     * @param folderId 所属文件夹主键
     * @param widgetId 小部件 id，无小部件时传 INVALID_APPWIDGET_ID
     * @param widgetType 小部件类型
     * @param defaultBgColorId 默认背景色 id
     * @return 新便签对象，此时尚未写库
     */
    public static WorkingNote createEmptyNote(Context context, long folderId, int widgetId,
            int widgetType, int defaultBgColorId) {
        WorkingNote note = new WorkingNote(context, folderId);
        note.setBgColorId(defaultBgColorId);
        note.setWidgetId(widgetId);
        note.setWidgetType(widgetType);
        return note;
    }

    /**
     * 按主键加载已存在的便签。
     *
     * @param context 上下文
     * @param id note 表主键
     * @return 已填充数据库内容的便签对象
     */
    public static WorkingNote load(Context context, long id) {
        return new WorkingNote(context, id, 0);
    }

    /**
     * 保存便签：新便签先分配主键，再把增量写入 note/data 表，最后通知小部件刷新。
     *
     * <p>副作用：写数据库、更新 mNoteId、触发 onWidgetChanged 回调。</p>
     * <p>注意：syncNote 的返回值被忽略，data 写失败时本方法仍可能返回 true。</p>
     *
     * @return true 表示保存成功；false 表示创建失败或无需保存
     */
    public synchronized boolean saveNote() {
        if (isWorthSaving()) { // 先判断是否值得保存，避免无谓写库
            if (!existInDatabase()) { // 新便签（noteId 为 0）需要先插入 note 表拿到主键
                // 注意：getNewNoteId 返回 0 表示创建失败
                if ((mNoteId = Note.getNewNoteId(mContext, mFolderId)) == 0) {
                    Log.e(TAG, "Create new note fail with id:" + mNoteId);
                    return false;
                }
            }

            mNote.syncNote(mContext, mNoteId); // 同步 note/data 增量；注意此处未检查返回值

            /**
             * Update widget content if there exist any widget of this note
             * <p>中文补充：仅当便签已绑定有效小部件且存在监听者时才回调。</p>
             */
            // 需同时满足：已绑定有效小部件、类型有效、存在监听者
            if (mWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID
                    && mWidgetType != Notes.TYPE_WIDGET_INVALIDE
                    && mNoteSettingStatusListener != null) {
                // 回调由界面层实现，用于刷新桌面小部件
                mNoteSettingStatusListener.onWidgetChanged();
            }
            return true; // 保存成功
        } else {
            return false; // isWorthSaving 判定无需保存
        }
    }

    /**
     * 判断便签是否已写入数据库。
     *
     * @return true 表示 mNoteId > 0
     */
    public boolean existInDatabase() {
        return mNoteId > 0;
    }

    /**
     * 判断当前状态是否值得写库。
     * <p>三种情况返回 false：已标记删除、新便签且正文为空、
     * 已入库且没有任何本地修改。</p>
     *
     * @return true 表示需要保存
     */
    private boolean isWorthSaving() {
        // 已删除，或新便签正文为空
        if (mIsDeleted || (!existInDatabase() && TextUtils.isEmpty(mContent))
                || (existInDatabase() && !mNote.isLocalModified())) { // 已入库但没有任何本地修改
            return false;
        } else {
            return true;
        }
    }

    /**
     * 注册设置变更监听器（背景色、提醒、小部件、清单模式）。
     *
     * @param l 监听器，可为 null
     */
    public void setOnSettingStatusChangedListener(NoteSettingChangedListener l) {
        mNoteSettingStatusListener = l;
    }

    /**
     * 设置提醒时间；值变化时写入 Note 增量缓存，并回调监听器。
     *
     * <p>注意：即使 date 未变化，也会触发 onClockAlertChanged。</p>
     *
     * @param date 提醒时间戳（毫秒）
     * @param set true 表示设置提醒，false 表示取消
     */
    public void setAlertDate(long date, boolean set) {
        if (date != mAlertDate) { // 只有时间真正变化才写增量缓存
            mAlertDate = date;
            mNote.setNoteValue(NoteColumns.ALERTED_DATE, String.valueOf(mAlertDate));
        }
        if (mNoteSettingStatusListener != null) {
            // 界面回调放在缓存更新之后，保证回调读到新值
            mNoteSettingStatusListener.onClockAlertChanged(date, set);
        }
    }

    /**
     * 标记便签是否已删除；若绑定了小部件则通知刷新。
     *
     * @param mark true 表示删除
     */
    public void markDeleted(boolean mark) {
        mIsDeleted = mark; // 只改内存标记，真正删除由调用方完成
        if (mWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID
                && mWidgetType != Notes.TYPE_WIDGET_INVALIDE && mNoteSettingStatusListener != null) {
                mNoteSettingStatusListener.onWidgetChanged(); // 已绑定小部件时同步刷新显示
        }
    }

    /**
     * 设置背景色；值变化时更新增量缓存并回调。
     *
     * @param id 背景色 id
     */
    public void setBgColorId(int id) {
        if (id != mBgColorId) { // 仅在颜色变化时写库
            mBgColorId = id;
            if (mNoteSettingStatusListener != null) {
                mNoteSettingStatusListener.onBackgroundColorChanged(); // 先回调界面刷新背景
            }
            mNote.setNoteValue(NoteColumns.BG_COLOR_ID, String.valueOf(id)); // 写入 note 表增量缓存
        }
    }

    /**
     * 切换清单模式（普通/清单）。
     *
     * <p>副作用：写 data 表 MODE 列，并回调 onCheckListModeChanged(old, new)。</p>
     *
     * @param mode 新模式
     */
    public void setCheckListMode(int mode) {
        if (mMode != mode) { // 模式确实变化才处理
            if (mNoteSettingStatusListener != null) {
                // 回调携带新旧模式，便于界面做过渡动画
                mNoteSettingStatusListener.onCheckListModeChanged(mMode, mode);
            }
            mMode = mode;
            // 模式属于 data 表字段，走 setTextData
            mNote.setTextData(TextNote.MODE, String.valueOf(mMode));
        }
    }

    /**
     * 设置小部件类型；变化时写入增量缓存。
     *
     * @param type 小部件类型
     */
    public void setWidgetType(int type) {
        if (type != mWidgetType) {
            mWidgetType = type;
            mNote.setNoteValue(NoteColumns.WIDGET_TYPE, String.valueOf(mWidgetType));
        }
    }

    /**
     * 绑定小部件 id；变化时写入增量缓存。
     *
     * @param id 小部件 id
     */
    public void setWidgetId(int id) {
        if (id != mWidgetId) {
            mWidgetId = id;
            mNote.setNoteValue(NoteColumns.WIDGET_ID, String.valueOf(mWidgetId));
        }
    }

    /**
     * 设置置顶状态；变化时写入 note 表增量缓存，退出编辑页时统一落库。
     *
     * @param pinned true 表示置顶
     */
    public void setPinned(boolean pinned) {
        if (pinned != mPinned) {
            mPinned = pinned;
            mNote.setNoteValue(NoteColumns.IS_PINNED, pinned ? "1" : "0");
        }
    }

    /**
     * 是否置顶。
     *
     * @return true 表示该便签在所属文件夹内排在最前
     */
    public boolean isPinned() {
        return mPinned;
    }

    /**
     * 设置正文内容；内容变化时写入 data 表增量缓存。
     *
     * @param text 新正文
     * <p>注意：正文不落 note 表，而是 data 表的 CONTENT 列。</p>
     */
    public void setWorkingText(String text) {
        if (!TextUtils.equals(mContent, text)) { // 文本相同则不产生脏数据
            mContent = text;
            // 只更新 data 缓存，note 表的脏标记由 NoteData 负责
            mNote.setTextData(DataColumns.CONTENT, mContent);
        }
    }

    /**
     * 把当前便签转换为通话记录：写入通话时间与号码，并移动到通话记录文件夹。
     *
     * @param phoneNumber 电话号码
     * @param callDate 通话时间戳（毫秒）
     */
    public void convertToCallNote(String phoneNumber, long callDate) {
        mNote.setCallData(CallNote.CALL_DATE, String.valueOf(callDate));
        mNote.setCallData(CallNote.PHONE_NUMBER, phoneNumber);
        // 移动到“通话记录”文件夹，父目录变化会触发列表刷新
        mNote.setNoteValue(NoteColumns.PARENT_ID, String.valueOf(Notes.ID_CALL_RECORD_FOLDER));
    }

    /**
     * 判断便签是否设置了提醒。
     *
     * @return true 表示 mAlertDate > 0
     */
    public boolean hasClockAlert() {
        return (mAlertDate > 0 ? true : false);
    }

    /**
     * 获取正文内容。
     *
     * @return 正文缓存，可能为 null
     */
    public String getContent() {
        return mContent;
    }

    /**
     * 获取提醒时间戳。
     *
     * @return 提醒时间（毫秒），0 表示无提醒
     */
    public long getAlertDate() {
        return mAlertDate;
    }

    /**
     * 获取最后修改时间。
     *
     * @return 毫秒时间戳
     */
    public long getModifiedDate() {
        return mModifiedDate;
    }

    /**
     * 把背景色 id 映射为便签背景资源。
     *
     * @return 背景 drawable 资源 id
     */
    public int getBgColorResId() {
        return NoteBgResources.getNoteBgResource(mBgColorId);
    }

    /**
     * 获取背景色 id。
     *
     * @return 背景色 id
     */
    public int getBgColorId() {
        return mBgColorId;
    }

    /**
     * 把背景色 id 映射为标题栏背景资源。
     *
     * @return 标题背景 drawable 资源 id
     */
    public int getTitleBgResId() {
        return NoteBgResources.getNoteTitleBgResource(mBgColorId);
    }

    /**
     * 获取清单模式。
     *
     * @return 模式值，对应 data 表 DATA1 列
     */
    public int getCheckListMode() {
        return mMode;
    }

    /**
     * 获取便签主键。
     *
     * @return note 表主键，0 表示尚未入库
     */
    public long getNoteId() {
        return mNoteId;
    }

    /**
     * 获取所属文件夹主键。
     *
     * @return 文件夹的 note 表主键
     */
    public long getFolderId() {
        return mFolderId;
    }

    /**
     * 获取绑定的小部件 id。
     *
     * @return 小部件 id，INVALID_APPWIDGET_ID 表示未绑定
     */
    public int getWidgetId() {
        return mWidgetId;
    }

    /**
     * 获取小部件类型。
     *
     * @return 小部件类型，TYPE_WIDGET_INVALIDE 表示无效
     */
    public int getWidgetType() {
        return mWidgetType;
    }

    /**
     * 便签设置变更回调接口：由界面层实现，用于在数据变化后刷新 UI 与小部件。
     */
    public interface NoteSettingChangedListener {
        /**
         * Called when the background color of current note has just changed
         * <p>中文说明：背景色变更后刷新便签背景。</p>
         */
        void onBackgroundColorChanged();

        /**
         * Called when user set clock
         * <p>中文说明：设置或取消提醒后刷新闹钟。</p>
         */
        void onClockAlertChanged(long date, boolean set);

        /**
         * Call when user create note from widget
         * <p>中文说明：小部件内容变化后触发更新。</p>
         */
        void onWidgetChanged();

        /**
         * Call when switch between check list mode and normal mode
         * @param oldMode is previous mode before change
         * @param newMode is new mode
         * <p>中文说明：清单模式切换后刷新列表样式。</p>
         */
        void onCheckListModeChanged(int oldMode, int newMode);
    }
}
