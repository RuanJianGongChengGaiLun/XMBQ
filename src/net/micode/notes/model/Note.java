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
import android.content.ContentProviderOperation;
import android.content.ContentProviderResult;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.OperationApplicationException;
import android.net.Uri;
import android.os.RemoteException;
import android.util.Log;

import net.micode.notes.data.Notes;
import net.micode.notes.data.Notes.CallNote;
import net.micode.notes.data.Notes.DataColumns;
import net.micode.notes.data.Notes.NoteColumns;
import net.micode.notes.data.Notes.TextNote;

import java.util.ArrayList;


/**
 * 便签数据模型：以“增量缓存 + 延迟写库”的方式表示一条便签。
 * <p>职责：缓存 note 表与 data 表中被修改的列，在 syncNote 时统一提交给
 * ContentResolver，避免每次编辑都直接写数据库。</p>
 * <p>协作关系：WorkingNote 持有本类实例并负责界面层读写；本类通过
 * ContentResolver 操作 Notes.CONTENT_NOTE_URI 与 Notes.CONTENT_DATA_URI；
 * 内部类 NoteData 专门管理 data 表中的正文与通话记录。</p>
 */
public class Note {
    /**
     * note 表的增量列缓存：只保存本次被修改的列（如 ALERTED_DATE、BG_COLOR_ID），
     * 写库时作为一次 update 的 ContentValues 提交，提交后立即清空。
     */
    private ContentValues mNoteDiffValues;
    /** data 表数据的操作入口，封装正文（TEXT）与通话（CALL）两类记录。 */
    private NoteData mNoteData;
    /** 日志标签，统一用于 Log.e 输出，便于按类名过滤。 */
    private static final String TAG = "Note";
    /**
     * Create a new note id for adding a new note to databases
     * <p>中文说明：在 note 表中插入一条占位记录，并返回其自增主键。</p>
     *
     * @param context 用于获取 ContentResolver 的上下文
     * @param folderId 新便签所属文件夹的 note 表主键
     * <p>副作用：向 note 表插入一行，LOCAL_MODIFIED 置 1，等待后续同步。</p>
     *
     * @return 新便签在 note 表中的主键；解析失败时为 0
     * @throws IllegalStateException 当解析出的 noteId 等于 -1 时抛出
     * @throws NullPointerException 当 insert 返回 null（uri 为空）时可能抛出
     */
    public static synchronized long getNewNoteId(Context context, long folderId) {
        // Create a new note in the database
        ContentValues values = new ContentValues(); // 组装插入 note 表的初始列值
        long createdTime = System.currentTimeMillis(); // 创建与修改时间取同一时刻
        values.put(NoteColumns.CREATED_DATE, createdTime);
        values.put(NoteColumns.MODIFIED_DATE, createdTime);
        values.put(NoteColumns.TYPE, Notes.TYPE_NOTE);
        values.put(NoteColumns.LOCAL_MODIFIED, 1); // 标记本地已修改，等待后续同步写库
        values.put(NoteColumns.PARENT_ID, folderId);
        // 注意：insert 失败时 uri 可能为 null，后续取 pathSegments 会抛 NPE
        Uri uri = context.getContentResolver().insert(Notes.CONTENT_NOTE_URI, values);

        long noteId = 0; // 默认 0，表示尚未成功解析出主键
        try {
            // 主键位于 content://.../note/<id> 路径的第 2 段
            noteId = Long.valueOf(uri.getPathSegments().get(1));
        // 注意：只捕获数字格式异常，路径段缺失会抛 IndexOutOfBoundsException
        } catch (NumberFormatException e) {
            Log.e(TAG, "Get note id error :" + e.toString());
            noteId = 0; // 解析失败退化为 0，由调用方按“创建失败”处理
        }
        if (noteId == -1) { // 注意：noteId 初始为 0 且异常分支也置 0，此判断实际几乎不会命中
            // 防御性异常：insert 失败时应返回 -1，这里统一兜底
            throw new IllegalStateException("Wrong note id:" + noteId);
        }
        return noteId;
    }

    /**
     * 构造一条空的便签模型：初始化增量缓存与 data 表访问对象，不访问数据库。
     */
    public Note() {
        mNoteDiffValues = new ContentValues();
        mNoteData = new NoteData();
    }

    /**
     * 设置 note 表某一列的值，并同步把 LOCAL_MODIFIED 置 1、刷新 MODIFIED_DATE。
     *
     * @param key NoteColumns 中的列名
     * @param value 列值（统一以字符串写入，由 ContentValues 负责类型转换）
     * <p>副作用：只写入内存缓存 mNoteDiffValues，真正落库发生在 syncNote。</p>
     */
    public void setNoteValue(String key, String value) {
        mNoteDiffValues.put(key, value);
        // 任何字段变更都要标记本地已修改，否则同步时会被忽略
        mNoteDiffValues.put(NoteColumns.LOCAL_MODIFIED, 1);
        // 修改时间随每次写入刷新，用于冲突判断与列表排序
        mNoteDiffValues.put(NoteColumns.MODIFIED_DATE, System.currentTimeMillis());
    }

    /**
     * 设置 text 类型 data 记录的列值（如 CONTENT、MODE）。
     * 委托给 NoteData，同时会把 note 表标记为已修改。
     */
    public void setTextData(String key, String value) {
        mNoteData.setTextData(key, value);
    }

    /**
     * 记录 text 类型 data 记录在 data 表中的主键。
     *
     * @param id data 表主键，必须大于 0
     * @throws IllegalArgumentException 当 id <= 0 时抛出
     */
    public void setTextDataId(long id) {
        mNoteData.setTextDataId(id);
    }

    /**
     * 返回 text 类型 data 记录的主键；0 表示该便签尚未在 data 表建记录。
     *
     * @return data 表主键
     */
    public long getTextDataId() {
        return mNoteData.mTextDataId;
    }

    /**
     * 记录 call 类型 data 记录在 data 表中的主键。
     *
     * @param id data 表主键，必须大于 0
     * @throws IllegalArgumentException 当 id <= 0 时抛出
     */
    public void setCallDataId(long id) {
        mNoteData.setCallDataId(id);
    }

    /**
     * 设置 call 类型 data 记录的列值（拨打时间、电话号码）。
     * 委托给 NoteData，并把 note 表标记为已修改。
     */
    public void setCallData(String key, String value) {
        mNoteData.setCallData(key, value);
    }

    /**
     * 判断是否存在尚未写库的修改。
     * <p>判断依据：note 表增量缓存非空，或 NoteData 中 text/call 缓存非空。</p>
     *
     * @return true 表示有脏数据，需要调用 syncNote
     */
    public boolean isLocalModified() {
        // 两处缓存任一非空即视为脏数据
        return mNoteDiffValues.size() > 0 || mNoteData.isLocalModified();
    }

    /**
     * 把内存中的增量修改同步写入 ContentResolver：note 表走 update，
     * data 表由 NoteData.pushIntoContentResolver 处理。
     *
     * <p>副作用：更新 note 表、清空 mNoteDiffValues、可能批量更新 data 表。</p>
     * <p>设计说明：note 表更新失败只记录日志而不返回 false，因为 data 表
     * 中的用户内容更关键，继续写 data 可避免半途丢弃。</p>
     *
     * @param context 用于获取 ContentResolver
     * @param noteId 目标便签的 note 表主键，必须大于 0
     * @return true 表示同步成功（或无脏数据）；false 表示 data 表写入失败
     * @throws IllegalArgumentException 当 noteId <= 0 时抛出
     */
    public boolean syncNote(Context context, long noteId) {
        if (noteId <= 0) { // 主键非法直接失败，避免误更新整张表
            throw new IllegalArgumentException("Wrong note id:" + noteId);
        }

        if (!isLocalModified()) { // 没有脏数据时直接返回成功，减少一次数据库往返
            return true;
        }

        /**
         * In theory, once data changed, the note should be updated on {@link NoteColumns#LOCAL_MODIFIED} and
         * {@link NoteColumns#MODIFIED_DATE}. For data safety, though update note fails, we also update the
         * note data info
         * <p>中文补充：理论上 data 变更也应同步刷新 LOCAL_MODIFIED 与
         * MODIFIED_DATE；为保证数据安全，即使 note 表更新失败，也继续写 data。</p>
         */
        if (context.getContentResolver().update(
                ContentUris.withAppendedId(Notes.CONTENT_NOTE_URI, noteId), mNoteDiffValues, null,
                null) == 0) { // 受影响行数为 0：noteId 不存在或更新未生效
            Log.e(TAG, "Update note error, should not happen"); // 记录错误但不中断，继续写 data 表
            // Do not return, fall through
        }
        mNoteDiffValues.clear(); // 无论成功与否都清空缓存，避免失败时重复提交

        // data 表写入失败：返回 false 并保留缓存，便于调用方重试
        if (mNoteData.isLocalModified()
                && (mNoteData.pushIntoContentResolver(context, noteId) == null)) {
            return false;
        }

        return true;
    }

    /**
     * data 表数据管理器（内部类）：分别缓存一条便签的 text 记录与 call 记录。
     * <p>对应 data 表中的两行：MIME_TYPE=TextNote.CONTENT_ITEM_TYPE 的正文行，
     * 以及 MIME_TYPE=CallNote.CONTENT_ITEM_TYPE 的通话行；两行主键分别由
     * mTextDataId / mCallDataId 记录。</p>
     * <p>协作关系：由外层 Note 持有；写库时通过 ContentResolver 的 insert 或
     * applyBatch（批量 update）落到 Notes.CONTENT_DATA_URI。</p>
     */
    private class NoteData {
        /** text 类型 data 记录在 data 表中的主键；0 表示尚未插入。 */
        private long mTextDataId;

        /** text 记录的增量列缓存，提交后清空。 */
        private ContentValues mTextDataValues;

        /** call 类型 data 记录在 data 表中的主键；0 表示尚未插入。 */
        private long mCallDataId;

        /** call 记录的增量列缓存，提交后清空。 */
        private ContentValues mCallDataValues;

        /** 内部类日志标签。 */
        private static final String TAG = "NoteData";

        /**
         * 初始化两个增量缓存，主键置 0 表示尚未在 data 表建记录。
         */
        public NoteData() {
            mTextDataValues = new ContentValues();
            mCallDataValues = new ContentValues();
            mTextDataId = 0;
            mCallDataId = 0;
        }

        /**
         * 判断 text/call 缓存中是否有待写库的修改。
         *
         * @return true 表示存在脏数据
         */
        boolean isLocalModified() {
            return mTextDataValues.size() > 0 || mCallDataValues.size() > 0;
        }

        /**
         * 设置 text 记录主键（通常来自插入 data 表后返回的 uri）。
         *
         * @param id data 表主键，必须大于 0
         * @throws IllegalArgumentException 当 id <= 0 时抛出
         */
        void setTextDataId(long id) {
            if(id <= 0) { // 注意：源码此处 if 与括号间缺少空格，风格与下一方法不一致
                throw new IllegalArgumentException("Text data id should larger than 0");
            }
            mTextDataId = id;
        }

        /**
         * 设置 call 记录主键（通常来自插入 data 表后返回的 uri）。
         *
         * @param id data 表主键，必须大于 0
         * @throws IllegalArgumentException 当 id <= 0 时抛出
         */
        void setCallDataId(long id) {
            if (id <= 0) {
                throw new IllegalArgumentException("Call data id should larger than 0");
            }
            mCallDataId = id;
        }

        /**
         * 写入 call 记录的列值，并把外层 note 标记为本地已修改。
         *
         * @param key CallNote 中的列名
         * @param value 列值
         */
        void setCallData(String key, String value) {
            mCallDataValues.put(key, value);
            // 交叉更新外层 Note 的增量缓存，保证 note 表也被同步
            mNoteDiffValues.put(NoteColumns.LOCAL_MODIFIED, 1);
            // 刷新修改时间，供同步与排序使用
            mNoteDiffValues.put(NoteColumns.MODIFIED_DATE, System.currentTimeMillis());
        }

        /**
         * 写入 text 记录的列值，并把外层 note 标记为本地已修改。
         *
         * @param key TextNote/DataColumns 中的列名
         * @param value 列值
         */
        void setTextData(String key, String value) {
            mTextDataValues.put(key, value);
            // 交叉更新外层 Note 的增量缓存，保证 note 表也被同步
            mNoteDiffValues.put(NoteColumns.LOCAL_MODIFIED, 1);
            // 刷新修改时间，供同步与排序使用
            mNoteDiffValues.put(NoteColumns.MODIFIED_DATE, System.currentTimeMillis());
        }

        /**
         * 把 data 表的增量修改提交到 ContentResolver。
         * <p>差异策略：主键为 0（记录尚不存在）时直接 insert 并回填主键；
         * 主键已存在时构造 ContentProviderOperation.newUpdate 放入列表，
         * 最后用 applyBatch 一次性批量提交，减少跨进程调用次数。</p>
         *
         * <p>副作用：插入或更新 data 表、回填主键、清空对应缓存。</p>
         *
         * @param context 用于获取 ContentResolver
         * @param noteId 所属便签的 note 表主键，必须大于 0
         * @return 成功时返回该便签的 note uri；写入失败或本次没有任何 data 变更时返回 null
         * @throws IllegalArgumentException 当 noteId <= 0 时抛出
         */
        Uri pushIntoContentResolver(Context context, long noteId) {
            /**
             * Check for safety
             */
            if (noteId <= 0) { // 防御性校验，避免把 data 写到 noteId 非法的记录上
                throw new IllegalArgumentException("Wrong note id:" + noteId);
            }

            // 只收集 update 操作，insert 走同步调用
            ArrayList<ContentProviderOperation> operationList = new ArrayList<ContentProviderOperation>();
            ContentProviderOperation.Builder builder = null;
            // 记录本次是否已成功插入过 data 行：只有 insert 时也应返回成功
            boolean inserted = false;

            if(mTextDataValues.size() > 0) { // 有 text 增量才处理，避免无谓的数据库操作
                mTextDataValues.put(DataColumns.NOTE_ID, noteId); // data 表用 NOTE_ID 关联所属便签
                if (mTextDataId == 0) { // 主键为 0：该便签还没有 text 记录，需要新增
                    // MIME_TYPE 决定这一行是正文还是通话记录
                    mTextDataValues.put(DataColumns.MIME_TYPE, TextNote.CONTENT_ITEM_TYPE);
                    Uri uri = context.getContentResolver().insert(Notes.CONTENT_DATA_URI,
                            mTextDataValues); // 直接 insert，新增记录必须立即拿到主键
                    if (uri == null) { // Provider 返回 null 表示插入失败，不能继续解析主键
                        Log.e(TAG, "Insert new text data fail with noteId" + noteId);
                        mTextDataValues.clear(); // 插入失败则清空缓存，避免脏数据残留
                        return null;
                    }
                    try {
                        // 从返回 uri 解析新主键，路径第 2 段为 data 表 id
                        setTextDataId(Long.valueOf(uri.getPathSegments().get(1)));
                    } catch (NumberFormatException e) {
                        Log.e(TAG, "Insert new text data fail with noteId" + noteId);
                        mTextDataValues.clear(); // 插入失败则清空缓存，避免脏数据残留
                        return null;
                    }
                    inserted = true; // 该行已落库，即使没有 update 操作也算写入成功
                } else { // 已有主键：走 update，多个 update 汇总后批量提交
                    builder = ContentProviderOperation.newUpdate(ContentUris.withAppendedId(
                            Notes.CONTENT_DATA_URI, mTextDataId));
                    builder.withValues(mTextDataValues); // 绑定待更新的列值
                    operationList.add(builder.build()); // 加入批量操作列表
                }
                mTextDataValues.clear(); // 提交后清空 text 缓存
            }

            if(mCallDataValues.size() > 0) { // 有 call 增量才处理
                mCallDataValues.put(DataColumns.NOTE_ID, noteId); // 同样用 NOTE_ID 关联所属便签
                if (mCallDataId == 0) {
                    // 通话行的 MIME_TYPE
                    mCallDataValues.put(DataColumns.MIME_TYPE, CallNote.CONTENT_ITEM_TYPE);
                    Uri uri = context.getContentResolver().insert(Notes.CONTENT_DATA_URI,
                            mCallDataValues);
                    if (uri == null) { // Provider 返回 null 表示插入失败，不能继续解析主键
                        Log.e(TAG, "Insert new call data fail with noteId" + noteId);
                        mCallDataValues.clear(); // 插入失败同样清空缓存并返回失败
                        return null;
                    }
                    try {
                        // 新插入的通话记录回填主键
                        setCallDataId(Long.valueOf(uri.getPathSegments().get(1)));
                    } catch (NumberFormatException e) {
                        Log.e(TAG, "Insert new call data fail with noteId" + noteId);
                        mCallDataValues.clear(); // 解析失败同样清空缓存并返回失败
                        return null;
                    }
                    inserted = true; // 该行已落库，即使没有 update 操作也算写入成功
                } else {
                    // 已有主键：构造 update 操作
                    builder = ContentProviderOperation.newUpdate(ContentUris.withAppendedId(
                            Notes.CONTENT_DATA_URI, mCallDataId));
                    builder.withValues(mCallDataValues);
                    operationList.add(builder.build());
                }
                mCallDataValues.clear(); // 提交后清空 call 缓存
            }

            if (operationList.size() > 0) { // 存在 update 操作才调用 applyBatch
                try { // 批量提交可能抛两种异常，这里统一转成 null 表示失败
                    // 一次跨进程批量提交，任一失败会抛 OperationApplicationException
                    ContentProviderResult[] results = context.getContentResolver().applyBatch(
                            Notes.AUTHORITY, operationList);
                    return (results == null || results.length == 0 || results[0] == null) ? null
                            : ContentUris.withAppendedId(Notes.CONTENT_NOTE_URI, noteId);
                } catch (RemoteException e) { // 跨进程调用失败：记录日志并返回 null
                    Log.e(TAG, String.format("%s: %s", e.toString(), e.getMessage()));
                    return null;
                } catch (OperationApplicationException e) {
                    Log.e(TAG, String.format("%s: %s", e.toString(), e.getMessage()));
                    return null;
                }
            }
            // 只有 insert 时 operationList 为空，此时 data 已经落库，同样返回成功
            return inserted ? ContentUris.withAppendedId(Notes.CONTENT_NOTE_URI, noteId) : null;
        }
    }
}
