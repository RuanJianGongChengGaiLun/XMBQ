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

import android.content.Context;
import android.database.Cursor;
import android.os.Environment;
import android.text.TextUtils;
import android.text.format.DateFormat;
import android.util.Log;

import net.micode.notes.R;
import net.micode.notes.data.Notes;
import net.micode.notes.data.Notes.DataColumns;
import net.micode.notes.data.Notes.DataConstants;
import net.micode.notes.data.Notes.NoteColumns;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.PrintStream;


/**
 * 备份与恢复工具：当前实现“导出为文本”功能，把便签按
 * “文件夹 → 便签 → 数据行”的层次写成用户可读的 txt，存放到外部存储。
 * 采用懒加载单例，主要由 net.micode.notes.ui.NotesListActivity 调用。
 */
public class BackupUtils {
    // 日志标签，统一使用类名
    private static final String TAG = "BackupUtils";
    // Singleton stuff
    // 单例引用；构造方法私有，只能通过 getInstance 获取
    private static BackupUtils sInstance;

    /**
     * 获取 BackupUtils 单例，首次调用时创建。
     * @param context 用于取得 ContentResolver 与字符串资源
     * 注意：synchronized 修饰整个方法，保证首次创建线程安全，但每次调用都有锁开销。
     */
    public static synchronized BackupUtils getInstance(Context context) {
        // 整方法加锁的简单写法，保证多线程下只创建一个实例
        if (sInstance == null) {
            sInstance = new BackupUtils(context);
        }
        return sInstance;
    }

    /**
     * Following states are signs to represents backup or restore
     * status
     */
    // 以下常量是备份/恢复的返回状态码，exportToText 直接返回这些值，
    // UI 层据此提示“SD 卡未挂载 / 备份文件不存在 / 数据损坏 / 系统错误 / 成功”。
    // Currently, the sdcard is not mounted
    // 注意：常量名 UNMOUONTED 为历史拼写错误（应为 UNMOUNTED），为兼容调用方未改名。
    public static final int STATE_SD_CARD_UNMOUONTED           = 0; // SD 卡未挂载
    // The backup file not exist
    public static final int STATE_BACKUP_FILE_NOT_EXIST        = 1; // 备份文件不存在
    // The data is not well formated, may be changed by other programs
    public static final int STATE_DATA_DESTROIED               = 2; // 数据被破坏
    // Some run-time exception which causes restore or backup fails
    public static final int STATE_SYSTEM_ERROR                 = 3; // 系统错误
    // Backup or restore success
    public static final int STATE_SUCCESS                      = 4; // 成功

    // 真正的导出逻辑委托给内部类 TextExport，延迟创建可避免构造期读取资源
    private TextExport mTextExport;

    // 私有构造：仅初始化文本导出器
    private BackupUtils(Context context) {
        mTextExport = new TextExport(context);
    }

    /**
     * 判断外部存储是否处于已挂载（MEDIA_MOUNTED）状态。
     * @return 可写返回 true；未挂载或只读返回 false
     * 注意：未单独处理 MEDIA_MOUNTED_READ_ONLY，只读时后续写文件仍会失败。
     */
    private static boolean externalStorageAvailable() {
        return Environment.MEDIA_MOUNTED.equals(Environment.getExternalStorageState());
    }

    /**
     * 对外入口：把全部便签导出为文本文件。
     * @return STATE_* 状态码，成功时为 STATE_SUCCESS
     */
    public int exportToText() {
        return mTextExport.exportToText();
    }

    /**
     * @return 最近一次导出的文件名（带日期后缀），尚未导出时为空串
     */
    public String getExportedTextFileName() {
        return mTextExport.mFileName;
    }

    /**
     * @return 最近一次导出文件所在的目录绝对路径，尚未导出时为空串
     */
    public String getExportedTextFileDir() {
        return mTextExport.mFileDirectory;
    }

    /**
     * 文本导出器：负责游标遍历与格式化输出，层次为“文件夹 → 便签 → 数据行”。
     * 只写 PrintStream，不负责创建文件（文件由 generateFileMountedOnSDcard 生成）。
     */
    private static class TextExport {
        // 查询 note 表的列投影，顺序必须与下面的列下标常量一致
        private static final String[] NOTE_PROJECTION = {
                NoteColumns.ID,
                NoteColumns.MODIFIED_DATE,
                NoteColumns.SNIPPET,
                NoteColumns.TYPE
        };

        // 列下标常量：与 NOTE_PROJECTION 的顺序严格对应，改投影时必须同步修改
        private static final int NOTE_COLUMN_ID = 0; // 便签 id

        private static final int NOTE_COLUMN_MODIFIED_DATE = 1; // 修改时间戳

        private static final int NOTE_COLUMN_SNIPPET = 2; // 摘要/标题

        // 查询 data 表的列投影，下标含义见下方 DATA_COLUMN_* 常量
        private static final String[] DATA_PROJECTION = {
                DataColumns.CONTENT,
                DataColumns.MIME_TYPE,
                DataColumns.DATA1,
                DataColumns.DATA2,
                DataColumns.DATA3,
                DataColumns.DATA4,
        };

        // data 表列下标：必须与 DATA_PROJECTION 的顺序一致
        private static final int DATA_COLUMN_CONTENT = 0; // 内容

        private static final int DATA_COLUMN_MIME_TYPE = 1; // 数据类型

        // 注意：下标 3（DATA3）没有定义常量，取号码时直接写了 4，属硬编码偏移
        private static final int DATA_COLUMN_CALL_DATE = 2; // 通话时间

        private static final int DATA_COLUMN_PHONE_NUMBER = 4; // 电话号码

        // 导出格式串数组，来自 R.array.format_for_exported_note：文件夹名 / 日期 / 内容
        private final String [] TEXT_FORMAT;
        private static final int FORMAT_FOLDER_NAME          = 0; // 文件夹名格式
        private static final int FORMAT_NOTE_DATE            = 1; // 便签日期格式
        private static final int FORMAT_NOTE_CONTENT         = 2; // 内容行格式

        // 最近一次导出的结果，导出成功后由 getExportToTextPrintStream 写入
        private Context mContext;
        private String mFileName;
        private String mFileDirectory;

        /**
         * 读取导出格式串并初始化文件名、目录等状态字段。
         */
        public TextExport(Context context) {
            TEXT_FORMAT = context.getResources().getStringArray(R.array.format_for_exported_note);
            mContext = context;
            mFileName = "";
            mFileDirectory = "";
        }

        /** 按下标取格式串，避免调用处直接操作数组。 */
        private String getFormat(int id) {
            return TEXT_FORMAT[id];
        }

        /**
         * Export the folder identified by folder id to text
         */
        // 导出该文件夹下的全部便签：先打印修改时间，再逐条导出其数据行。
        private void exportFolderToText(String folderId, PrintStream ps) {
            // Query notes belong to this folder
            // 以 PARENT_ID 过滤，只取直接挂在该文件夹下的子节点
            Cursor notesCursor = mContext.getContentResolver().query(Notes.CONTENT_NOTE_URI,
                    NOTE_PROJECTION, NoteColumns.PARENT_ID + "=?", new String[] {
                        folderId
                    }, null);

            // 游标为 null 表示查询失败，跳过该文件夹继续导出其它内容
            if (notesCursor != null) {
                // 空文件夹只打印文件夹名，不进入便签循环
                if (notesCursor.moveToFirst()) {
                    do {
                        // Print note's last modified date
                        // 先输出便签的最后修改时间，再输出内容，形成层次
                        ps.println(String.format(getFormat(FORMAT_NOTE_DATE), DateFormat.format(
                                mContext.getString(R.string.format_datetime_mdhm),
                                notesCursor.getLong(NOTE_COLUMN_MODIFIED_DATE))));
                        // Query data belong to this note
                        // 再用便签 id 查询 data 表，取出该便签的全部数据行
                        String noteId = notesCursor.getString(NOTE_COLUMN_ID);
                        exportNoteToText(noteId, ps);
                    } while (notesCursor.moveToNext());
                }
                // 与 note 查询不同，这里的 close 在 if 之外，空结果集也会关闭
                notesCursor.close();
            }
        }

        /**
         * Export note identified by id to a print stream
         */
        // 按 mime 类型分别输出通话记录与普通文本，最后补一个便签间分隔符。
        private void exportNoteToText(String noteId, PrintStream ps) {
            // 通过 NOTE_ID 关联查询该便签的所有数据行
            Cursor dataCursor = mContext.getContentResolver().query(Notes.CONTENT_DATA_URI,
                    DATA_PROJECTION, DataColumns.NOTE_ID + "=?", new String[] {
                        noteId
                    }, null);

            if (dataCursor != null) {
                if (dataCursor.moveToFirst()) {
                    do {
                        // 同一条便签可能有多行数据，按 mime 类型逐行分发
                        String mimeType = dataCursor.getString(DATA_COLUMN_MIME_TYPE);
                        if (DataConstants.CALL_NOTE.equals(mimeType)) {
                            // Print phone number
                            // DATA1 存号码、DATA2 存通话时间、CONTENT 存归属地
                            String phoneNumber = dataCursor.getString(DATA_COLUMN_PHONE_NUMBER);
                            long callDate = dataCursor.getLong(DATA_COLUMN_CALL_DATE);
                            String location = dataCursor.getString(DATA_COLUMN_CONTENT);

                            // 号码为空时跳过，避免输出空行
                            if (!TextUtils.isEmpty(phoneNumber)) {
                                ps.println(String.format(getFormat(FORMAT_NOTE_CONTENT),
                                        phoneNumber));
                            }
                            // Print call date
                            // 再输出通话时间，格式与便签日期一致
                            ps.println(String.format(getFormat(FORMAT_NOTE_CONTENT), DateFormat
                                    .format(mContext.getString(R.string.format_datetime_mdhm),
                                            callDate)));
                            // Print call attachment location
                            // 归属地非空才输出
                            if (!TextUtils.isEmpty(location)) {
                                ps.println(String.format(getFormat(FORMAT_NOTE_CONTENT),
                                        location));
                            }
                        // 普通文本便签，直接输出 CONTENT 内容
                        } else if (DataConstants.NOTE.equals(mimeType)) {
                            String content = dataCursor.getString(DATA_COLUMN_CONTENT);
                            if (!TextUtils.isEmpty(content)) {
                                ps.println(String.format(getFormat(FORMAT_NOTE_CONTENT),
                                        content));
                            }
                        }
                    } while (dataCursor.moveToNext());
                }
                dataCursor.close();
            }
            // print a line separator between note
            // 便签之间写入 LINE_SEPARATOR + LETTER_NUMBER 两个字符，供导入时切分
            try {
                ps.write(new byte[] {
                        Character.LINE_SEPARATOR, Character.LETTER_NUMBER
                });
            // 写分隔符失败只记录日志，已输出的内容不受影响
            } catch (IOException e) {
                Log.e(TAG, e.toString());
            }
        }

        /**
         * Note will be exported as text which is user readable
         */
        // 导出分三步——检查外部存储、创建输出流、遍历文件夹与根目录便签。
        public int exportToText() {
            // 外部存储不可用时直接返回状态码，不创建文件
            if (!externalStorageAvailable()) {
                Log.d(TAG, "Media was not mounted");
                return STATE_SD_CARD_UNMOUONTED;
            }

            // 创建 PrintStream；失败时返回 null，下面转换成系统错误状态码
            PrintStream ps = getExportToTextPrintStream();
            if (ps == null) {
                Log.e(TAG, "get print stream error");
                return STATE_SYSTEM_ERROR;
            }
            // 第一次遍历：所有文件夹（排除回收站）以及通话记录文件夹
            // First export folder and its notes
            Cursor folderCursor = mContext.getContentResolver().query(
                    Notes.CONTENT_NOTE_URI,
                    NOTE_PROJECTION,
                    "(" + NoteColumns.TYPE + "=" + Notes.TYPE_FOLDER + " AND "
                            + NoteColumns.PARENT_ID + "<>" + Notes.ID_TRASH_FOLER + ") OR "
                            + NoteColumns.ID + "=" + Notes.ID_CALL_RECORD_FOLDER, null, null);

            // 逐行打印文件夹名，并导出该文件夹下的便签
            if (folderCursor != null) {
                if (folderCursor.moveToFirst()) {
                    do {
                        // Print folder's name
                        String folderName = "";
                        // 通话记录文件夹名取自字符串资源，其余文件夹取 SNIPPET 列
                        if(folderCursor.getLong(NOTE_COLUMN_ID) == Notes.ID_CALL_RECORD_FOLDER) {
                            folderName = mContext.getString(R.string.call_record_folder_name);
                        } else {
                            folderName = folderCursor.getString(NOTE_COLUMN_SNIPPET);
                        }
                        // 名称为空则不打印，避免出现空标题行
                        if (!TextUtils.isEmpty(folderName)) {
                            ps.println(String.format(getFormat(FORMAT_FOLDER_NAME), folderName));
                        }
                        String folderId = folderCursor.getString(NOTE_COLUMN_ID);
                        exportFolderToText(folderId, ps);
                    } while (folderCursor.moveToNext());
                }
                folderCursor.close();
            }

            // 第二次遍历：直接挂在根目录（PARENT_ID = 0）下的便签
            // Export notes in root's folder
            Cursor noteCursor = mContext.getContentResolver().query(
                    Notes.CONTENT_NOTE_URI,
                    NOTE_PROJECTION,
                    // 注意：表达式中的“+ +”是单目正号，编译通过但写法冗余，属历史遗留
                    NoteColumns.TYPE + "=" + +Notes.TYPE_NOTE + " AND " + NoteColumns.PARENT_ID
                            + "=0", null, null);

            // 与文件夹内便签相同的输出格式：先日期后内容
            if (noteCursor != null) {
                if (noteCursor.moveToFirst()) {
                    do {
                        ps.println(String.format(getFormat(FORMAT_NOTE_DATE), DateFormat.format(
                                mContext.getString(R.string.format_datetime_mdhm),
                                noteCursor.getLong(NOTE_COLUMN_MODIFIED_DATE))));
                        // Query data belong to this note
                        String noteId = noteCursor.getString(NOTE_COLUMN_ID);
                        exportNoteToText(noteId, ps);
                    } while (noteCursor.moveToNext());
                }
                noteCursor.close();
            }
            // 所有游标处理完后关闭输出流，close 会顺带 flush，避免数据滞留缓冲区
            ps.close();

            // 全部导出成功
            return STATE_SUCCESS;
        }

        /**
         * Get a print stream pointed to the file {@generateExportedTextFile}
         */
        // 生成 SD 卡上的目标文件并包装成 PrintStream，同时记录文件名与目录。
        private PrintStream getExportToTextPrintStream() {
            File file = generateFileMountedOnSDcard(mContext, R.string.file_path,
                    R.string.file_name_txt_format);
            // 文件创建失败（无权限或 IO 异常）时返回 null
            if (file == null) {
                Log.e(TAG, "create file to exported failed");
                return null;
            }
            // 记住文件名与目录，供上层展示导出结果
            mFileName = file.getName();
            mFileDirectory = mContext.getString(R.string.file_path);
            PrintStream ps = null;
            // 注意：fos 未单独关闭，依赖 ps.close() 间接关闭，异常路径上会泄漏
            try {
                FileOutputStream fos = new FileOutputStream(file);
                ps = new PrintStream(fos);
            // 目标文件不可写时抛出
            } catch (FileNotFoundException e) {
                e.printStackTrace();
                return null;
            // 捕获 NPE 属兜底写法，用于防止上层传入空 context 导致崩溃
            } catch (NullPointerException e) {
                e.printStackTrace();
                return null;
            }
            return ps;
        }
    }

    /**
     * Generate the text file to store imported data
     */
    // 拼接“外部存储根目录 + 资源中的相对路径 + 带日期后缀的文件名”，
    // 并保证目录与文件都存在，返回可写的 File；任一步失败返回 null。
    private static File generateFileMountedOnSDcard(Context context, int filePathResId, int fileNameFormatResId) {
        // StringBuilder 依次拼接：外部存储根目录
        StringBuilder sb = new StringBuilder();
        sb.append(Environment.getExternalStorageDirectory());
        // R.string.file_path 是相对路径，拼在根目录之后得到目录全路径
        sb.append(context.getString(filePathResId));
        // 目录对象只用于创建目录
        File filedir = new File(sb.toString());
        // 再拼接文件名，日期由 format_date_ymd 格式化当前时间得到
        sb.append(context.getString(
                fileNameFormatResId,
                DateFormat.format(context.getString(R.string.format_date_ymd),
                        System.currentTimeMillis())));
        File file = new File(sb.toString());

        try {
            // 目录不存在才创建；注意 mkdir() 只建一级目录，父目录缺失会失败
            if (!filedir.exists()) {
                filedir.mkdir();
            }
            // 文件不存在才创建，避免覆盖同名的已有导出文件
            if (!file.exists()) {
                file.createNewFile();
            }
            return file;
        // 无外部存储写权限时抛 SecurityException
        } catch (SecurityException e) {
            e.printStackTrace();
        // 创建文件失败（如空间不足）时抛 IOException
        } catch (IOException e) {
            e.printStackTrace();
        }

        // 创建失败统一返回 null，由调用方转换成错误状态码
        return null;
    }
}


