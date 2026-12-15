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

package net.micode.notes.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.appwidget.AppWidgetManager;
import android.content.AsyncQueryHandler;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.os.AsyncTask;
import android.os.Bundle;
import android.preference.PreferenceManager;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.Log;
import android.view.ActionMode;
import android.view.ContextMenu;
import android.view.ContextMenu.ContextMenuInfo;
import android.view.Display;
import android.view.HapticFeedbackConstants;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuItem;
import android.view.MenuItem.OnMenuItemClickListener;
import android.view.MotionEvent;
import android.view.View;
import android.view.View.OnClickListener;
import android.view.View.OnCreateContextMenuListener;
import android.view.View.OnTouchListener;
import android.view.inputmethod.InputMethodManager;
import android.widget.AdapterView;
import android.widget.AdapterView.OnItemClickListener;
import android.widget.AdapterView.OnItemLongClickListener;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.PopupMenu;
import android.widget.TextView;
import android.widget.Toast;

import net.micode.notes.R;
import net.micode.notes.data.Notes;
import net.micode.notes.data.Notes.NoteColumns;
import net.micode.notes.gtask.remote.GTaskSyncService;
import net.micode.notes.model.WorkingNote;
import net.micode.notes.tool.BackupUtils;
import net.micode.notes.tool.DataUtils;
import net.micode.notes.tool.ResourceParser;
import net.micode.notes.ui.NotesListAdapter.AppWidgetAttribute;
import net.micode.notes.widget.NoteWidgetProvider_2x;
import net.micode.notes.widget.NoteWidgetProvider_4x;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.HashSet;

/**
 * 便签主列表界面：负责文件夹/便签列表查询、导航以及批量操作的入口。
 * 查询通过 NotesProvider 异步完成，写操作委托给 DataUtils，编辑页则通过 Intent 打开。
 */
public class NotesListActivity extends Activity implements OnClickListener, OnItemLongClickListener {
    private static final int FOLDER_NOTE_LIST_QUERY_TOKEN = 0;

    private static final int FOLDER_LIST_QUERY_TOKEN      = 1;

    private static final int MENU_FOLDER_DELETE = 0;

    private static final int MENU_FOLDER_VIEW = 1;

    private static final int MENU_FOLDER_CHANGE_NAME = 2;

    private static final String PREFERENCE_ADD_INTRODUCTION = "net.micode.notes.introduction";

    private enum ListEditState {
        NOTE_LIST, SUB_FOLDER, CALL_RECORD_FOLDER, TRASH_FOLDER
    };

    private ListEditState mState;

    private BackgroundQueryHandler mBackgroundQueryHandler;

    private NotesListAdapter mNotesListAdapter;

    private ListView mNotesListView;

    private Button mAddNewNote;

    private boolean mDispatch;

    private int mOriginY;

    private int mDispatchY;

    private TextView mTitleBar;

    private long mCurrentFolderId;

    private ContentResolver mContentResolver;

    private ModeCallback mModeCallBack;

    private static final String TAG = "NotesListActivity";

    public static final int NOTES_LISTVIEW_SCROLL_RATE = 30;

    private NoteItemData mFocusNoteDataItem;

    /** 长按进入多选后，部分输入设备还会补发一次点击，用它吞掉这次点击。 */
    private boolean mSuppressClickAfterLongPress;

    private static final String NORMAL_SELECTION = NoteColumns.PARENT_ID + "=?";

    private static final String ROOT_FOLDER_SELECTION = "(" + NoteColumns.TYPE + "<>"
            + Notes.TYPE_SYSTEM + " AND " + NoteColumns.PARENT_ID + "=?)" + " OR ("
            + NoteColumns.ID + "=" + Notes.ID_CALL_RECORD_FOLDER + " AND "
            + NoteColumns.NOTES_COUNT + ">0)" + " OR ("
            + NoteColumns.ID + "=" + Notes.ID_TRASH_FOLER + " AND "
            + NoteColumns.NOTES_COUNT + ">0)";

    private final static int REQUEST_CODE_OPEN_NODE = 102;
    private final static int REQUEST_CODE_NEW_NODE  = 103;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.note_list);
        initResources();

        /**
         * Insert an introduction when user firstly use this application
         */
        setAppInfoFromRawRes();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (resultCode == RESULT_OK
                && (requestCode == REQUEST_CODE_OPEN_NODE || requestCode == REQUEST_CODE_NEW_NODE)) {
            mNotesListAdapter.changeCursor(null);
        } else {
            super.onActivityResult(requestCode, resultCode, data);
        }
    }

    private void setAppInfoFromRawRes() {
        SharedPreferences sp = PreferenceManager.getDefaultSharedPreferences(this);
        if (!sp.getBoolean(PREFERENCE_ADD_INTRODUCTION, false)) {
            StringBuilder sb = new StringBuilder();
            InputStream in = null;
            try {
                 in = getResources().openRawResource(R.raw.introduction);
                if (in != null) {
                    InputStreamReader isr = new InputStreamReader(in);
                    BufferedReader br = new BufferedReader(isr);
                    char [] buf = new char[1024];
                    int len = 0;
                    while ((len = br.read(buf)) > 0) {
                        sb.append(buf, 0, len);
                    }
                } else {
                    Log.e(TAG, "Read introduction file error");
                    return;
                }
            } catch (IOException e) {
                e.printStackTrace();
                return;
            } finally {
                if(in != null) {
                    try {
                        in.close();
                    } catch (IOException e) {
                        // TODO Auto-generated catch block
                        e.printStackTrace();
                    }
                }
            }

            WorkingNote note = WorkingNote.createEmptyNote(this, Notes.ID_ROOT_FOLDER,
                    AppWidgetManager.INVALID_APPWIDGET_ID, Notes.TYPE_WIDGET_INVALIDE,
                    ResourceParser.RED);
            note.setWorkingText(sb.toString());
            if (note.saveNote()) {
                sp.edit().putBoolean(PREFERENCE_ADD_INTRODUCTION, true).commit();
            } else {
                Log.e(TAG, "Save introduction note error");
                return;
            }
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        startAsyncNotesListQuery();
    }

    private void initResources() {
        mContentResolver = this.getContentResolver();
        mBackgroundQueryHandler = new BackgroundQueryHandler(this.getContentResolver());
        mCurrentFolderId = Notes.ID_ROOT_FOLDER;
        mNotesListView = (ListView) findViewById(R.id.notes_list);
        mNotesListView.addFooterView(LayoutInflater.from(this).inflate(R.layout.note_list_footer, null),
                null, false);
        mNotesListView.setOnItemClickListener(new OnListItemClickListener());
        mNotesListView.setOnItemLongClickListener(this);
        mNotesListAdapter = new NotesListAdapter(this);
        mNotesListView.setAdapter(mNotesListAdapter);
        mAddNewNote = (Button) findViewById(R.id.btn_new_note);
        mAddNewNote.setOnClickListener(this);
        mAddNewNote.setOnTouchListener(new NewNoteOnTouchListener());
        mDispatch = false;
        mDispatchY = 0;
        mOriginY = 0;
        mTitleBar = (TextView) findViewById(R.id.tv_title_bar);
        mState = ListEditState.NOTE_LIST;
        mModeCallBack = new ModeCallback();
    }

    private class ModeCallback implements ListView.MultiChoiceModeListener, OnMenuItemClickListener {
        private DropdownMenu mDropDownMenu;
        private ActionMode mActionMode;
        private MenuItem mMoveMenu;

        public boolean onCreateActionMode(ActionMode mode, Menu menu) {
            boolean inTrash = mState == ListEditState.TRASH_FOLDER;
            if (inTrash) {
                getMenuInflater().inflate(R.menu.note_list_trash_options, menu);
                menu.findItem(R.id.restore).setOnMenuItemClickListener(this);
                menu.findItem(R.id.delete_forever).setOnMenuItemClickListener(this);
                mMoveMenu = null;
            } else {
                getMenuInflater().inflate(R.menu.note_list_options, menu);
                menu.findItem(R.id.delete).setOnMenuItemClickListener(this);
                MenuItem pinMenu = menu.findItem(R.id.pin);
                if (pinMenu != null) {
                    pinMenu.setTitle(isFocusedNotePinned() ? R.string.menu_unpin
                            : R.string.menu_pin);
                    pinMenu.setOnMenuItemClickListener(this);
                }
                mMoveMenu = menu.findItem(R.id.move);
                if (mFocusNoteDataItem.getParentId() == Notes.ID_CALL_RECORD_FOLDER
                        || DataUtils.getUserFolderCount(mContentResolver) == 0) {
                    mMoveMenu.setVisible(false);
                } else {
                    mMoveMenu.setVisible(true);
                    mMoveMenu.setOnMenuItemClickListener(this);
                }
            }
            mActionMode = mode;
            mNotesListAdapter.setChoiceMode(true);
            setSplitActionBarVisibility(View.VISIBLE);
            mNotesListView.setLongClickable(false);
            mAddNewNote.setVisibility(View.GONE);

            View customView = LayoutInflater.from(NotesListActivity.this).inflate(
                    R.layout.note_list_dropdown_menu, null);
            mode.setCustomView(customView);
            mDropDownMenu = new DropdownMenu(NotesListActivity.this,
                    (Button) customView.findViewById(R.id.selection_menu),
                    R.menu.note_list_dropdown);
            mDropDownMenu.setOnDropdownMenuItemClickListener(new PopupMenu.OnMenuItemClickListener(){
                public boolean onMenuItemClick(MenuItem item) {
                    mNotesListAdapter.selectAll(!mNotesListAdapter.isAllSelected());
                    updateMenu();
                    return true;
                }

            });
            // API 36 上 startActionMode 的 onCreateActionMode 可能在 onItemLongClick
            // 返回后才执行，届时 setChoiceMode 会清空选择；这里按 id 重新选中长按项。
            selectFocusedNote();
            updateMenu();
            return true;
        }

        private void selectFocusedNote() {
            if (mFocusNoteDataItem == null) {
                return;
            }
            long focusId = mFocusNoteDataItem.getId();
            for (int i = 0; i < mNotesListAdapter.getCount(); i++) {
                if (mNotesListAdapter.getItemId(i) == focusId) {
                    mNotesListAdapter.setCheckedItem(i, true);
                    return;
                }
            }
        }

        private void updateMenu() {
            int selectedCount = mNotesListAdapter.getSelectedCount();
            // Update dropdown menu
            String format = getResources().getString(R.string.menu_select_title, selectedCount);
            mDropDownMenu.setTitle(format);
            MenuItem item = mDropDownMenu.findItem(R.id.action_select_all);
            if (item != null) {
                if (mNotesListAdapter.isAllSelected()) {
                    item.setChecked(true);
                    item.setTitle(R.string.menu_deselect_all);
                } else {
                    item.setChecked(false);
                    item.setTitle(R.string.menu_select_all);
                }
            }
        }

        public boolean onPrepareActionMode(ActionMode mode, Menu menu) {
            // TODO Auto-generated method stub
            return false;
        }

        public boolean onActionItemClicked(ActionMode mode, MenuItem item) {
            // TODO Auto-generated method stub
            return false;
        }

        public void onDestroyActionMode(ActionMode mode) {
            mNotesListAdapter.setChoiceMode(false);
            mNotesListView.setLongClickable(true);
            mActionMode = null;
            // 回收站内不显示“新建便签”，退出多选时保持隐藏。
            mAddNewNote.setVisibility(mState == ListEditState.TRASH_FOLDER
                    ? View.GONE : View.VISIBLE);
            invalidateOptionsMenu();
            // 部分 Android 版本在结束 ActionMode 后仍保留底部分屏操作栏，
            // 延迟隐藏一次；下一次进入多选时系统会重新显示。
            mNotesListView.postDelayed(new Runnable() {
                public void run() {
                    setSplitActionBarVisibility(View.GONE);
                }
            }, 100);
        }

        public void finishActionMode() {
            if (mActionMode != null) {
                mActionMode.finish();
                mActionMode = null;
            }
        }

        public void onItemCheckedStateChanged(ActionMode mode, int position, long id,
                boolean checked) {
            mNotesListAdapter.setCheckedItem(position, checked);
            updateMenu();
        }

        public boolean onMenuItemClick(MenuItem item) {
            if (mNotesListAdapter.getSelectedCount() == 0) {
                Toast.makeText(NotesListActivity.this, getString(R.string.menu_select_none),
                        Toast.LENGTH_SHORT).show();
                return true;
            }

            int itemId = item.getItemId();
            if (itemId == R.id.delete) {
                deleteSelectedNotes();
            } else if (itemId == R.id.pin) {
                pinSelectedNotes();
            } else if (itemId == R.id.restore) {
                restoreSelectedNotes();
            } else if (itemId == R.id.delete_forever) {
                permanentlyDeleteSelectedNotes();
            } else if (itemId == R.id.move) {
                startQueryDestinationFolders();
            } else {
                return false;
            }
            return true;
        }
    }

    private class NewNoteOnTouchListener implements OnTouchListener {

        public boolean onTouch(View v, MotionEvent event) {
            switch (event.getAction()) {
                case MotionEvent.ACTION_DOWN: {
                    Display display = getWindowManager().getDefaultDisplay();
                    int screenHeight = display.getHeight();
                    int newNoteViewHeight = mAddNewNote.getHeight();
                    int start = screenHeight - newNoteViewHeight;
                    int eventY = start + (int) event.getY();
                    /**
                     * Minus TitleBar's height
                     */
                    if (mState == ListEditState.SUB_FOLDER) {
                        eventY -= mTitleBar.getHeight();
                        start -= mTitleBar.getHeight();
                    }
                    /**
                     * HACKME:When click the transparent part of "New Note" button, dispatch
                     * the event to the list view behind this button. The transparent part of
                     * "New Note" button could be expressed by formula y=-0.12x+94（Unit:pixel）
                     * and the line top of the button. The coordinate based on left of the "New
                     * Note" button. The 94 represents maximum height of the transparent part.
                     * Notice that, if the background of the button changes, the formula should
                     * also change. This is very bad, just for the UI designer's strong requirement.
                     */
                    if (event.getY() < (event.getX() * (-0.12) + 94)) {
                        View view = mNotesListView.getChildAt(mNotesListView.getChildCount() - 1
                                - mNotesListView.getFooterViewsCount());
                        if (view != null && view.getBottom() > start
                                && (view.getTop() < (start + 94))) {
                            mOriginY = (int) event.getY();
                            mDispatchY = eventY;
                            event.setLocation(event.getX(), mDispatchY);
                            mDispatch = true;
                            return mNotesListView.dispatchTouchEvent(event);
                        }
                    }
                    break;
                }
                case MotionEvent.ACTION_MOVE: {
                    if (mDispatch) {
                        mDispatchY += (int) event.getY() - mOriginY;
                        event.setLocation(event.getX(), mDispatchY);
                        return mNotesListView.dispatchTouchEvent(event);
                    }
                    break;
                }
                default: {
                    if (mDispatch) {
                        event.setLocation(event.getX(), mDispatchY);
                        mDispatch = false;
                        return mNotesListView.dispatchTouchEvent(event);
                    }
                    break;
                }
            }
            return false;
        }

    };

    private void startAsyncNotesListQuery() {
        String selection = (mCurrentFolderId == Notes.ID_ROOT_FOLDER) ? ROOT_FOLDER_SELECTION
                : NORMAL_SELECTION;
        mBackgroundQueryHandler.startQuery(FOLDER_NOTE_LIST_QUERY_TOKEN, null,
                Notes.CONTENT_NOTE_URI, NoteItemData.PROJECTION, selection, new String[] {
                    String.valueOf(mCurrentFolderId)
                }, NoteColumns.TYPE + " DESC," + NoteColumns.IS_PINNED + " DESC,"
                        + NoteColumns.MODIFIED_DATE + " DESC");
    }

    private final class BackgroundQueryHandler extends AsyncQueryHandler {
        public BackgroundQueryHandler(ContentResolver contentResolver) {
            super(contentResolver);
        }

        @Override
        protected void onQueryComplete(int token, Object cookie, Cursor cursor) {
            switch (token) {
                case FOLDER_NOTE_LIST_QUERY_TOKEN:
                    mNotesListAdapter.changeCursor(cursor);
                    break;
                case FOLDER_LIST_QUERY_TOKEN:
                    if (cursor != null && cursor.getCount() > 0) {
                        showFolderListMenu(cursor);
                    } else {
                        Log.e(TAG, "Query folder failed");
                    }
                    break;
                default:
                    return;
            }
        }
    }

    private void showFolderListMenu(Cursor cursor) {
        AlertDialog.Builder builder = new AlertDialog.Builder(NotesListActivity.this);
        builder.setTitle(R.string.menu_title_select_folder);
        final FoldersListAdapter adapter = new FoldersListAdapter(this, cursor);
        builder.setAdapter(adapter, new DialogInterface.OnClickListener() {

            public void onClick(DialogInterface dialog, int which) {
                DataUtils.batchMoveToFolder(mContentResolver,
                        mNotesListAdapter.getSelectedItemIds(), adapter.getItemId(which));
                Toast.makeText(
                        NotesListActivity.this,
                        getString(R.string.format_move_notes_to_folder,
                                mNotesListAdapter.getSelectedCount(),
                                adapter.getFolderName(NotesListActivity.this, which)),
                        Toast.LENGTH_SHORT).show();
                mModeCallBack.finishActionMode();
            }
        });
        builder.show();
    }

    private void createNewNote() {
        Intent intent = new Intent(this, NoteEditActivity.class);
        intent.setAction(Intent.ACTION_INSERT_OR_EDIT);
        intent.putExtra(Notes.INTENT_EXTRA_FOLDER_ID, mCurrentFolderId);
        this.startActivityForResult(intent, REQUEST_CODE_NEW_NODE);
    }

    /**
     * 批量删除：统一改为移入回收站，不再区分同步/非同步模式。
     * 真正的物理删除只发生在回收站内的“彻底删除”或“清空回收站”。
     *
     * <p>先结束多选再弹确认框：在 ActionMode 存活期间启动对话框，
     * 部分系统会残留底部分屏操作栏。</p>
     */
    private void deleteSelectedNotes() {
        final HashSet<Long> ids = mNotesListAdapter.getSelectedItemIds();
        final int count = ids.size();
        final boolean[] confirmed = new boolean[] { false };

        AlertDialog.Builder builder = new AlertDialog.Builder(NotesListActivity.this);
        builder.setTitle(getString(R.string.alert_title_delete));
        builder.setIcon(android.R.drawable.ic_dialog_alert);
        builder.setMessage(getString(R.string.alert_message_delete_notes, count));
        builder.setPositiveButton(android.R.string.ok, new DialogInterface.OnClickListener() {
            public void onClick(DialogInterface dialog, int which) {
                confirmed[0] = true;
            }
        });
        builder.setNegativeButton(android.R.string.cancel, null);
        // 对话框关闭后再结束多选：在 ActionMode 存活时弹窗，部分系统会在
        // 对话框消失后重新显示底部分屏操作栏。
        builder.setOnDismissListener(new DialogInterface.OnDismissListener() {
            public void onDismiss(DialogInterface dialog) {
                // 等对话框窗口完全移除后再结束多选，避免系统恢复残留的 ActionMode 栏。
                mNotesListView.postDelayed(new Runnable() {
                    public void run() {
                        finishActionModeIfNeeded();
                        if (confirmed[0]) {
                            moveNotesToTrash(ids, count);
                        }
                    }
                }, 150);
            }
        });
        builder.show();
    }

    private void moveNotesToTrash(final HashSet<Long> ids, final int count) {
        new AsyncTask<Void, Void, Boolean>() {
            protected Boolean doInBackground(Void... unused) {
                return DataUtils.moveNotesToTrash(mContentResolver, ids);
            }

            @Override
            protected void onPostExecute(Boolean moved) {
                if (Boolean.TRUE.equals(moved)) {
                    Toast.makeText(NotesListActivity.this,
                            getString(R.string.info_notes_moved_to_trash, count),
                            Toast.LENGTH_SHORT).show();
                } else {
                    Toast.makeText(NotesListActivity.this,
                            R.string.error_operation_failed, Toast.LENGTH_SHORT).show();
                }
                startAsyncNotesListQuery();
            }
        }.execute();
    }

    /**
     * 回收站内批量恢复：回到各自的原文件夹（不可用时回根目录）。
     */
    private void restoreSelectedNotes() {
        final HashSet<Long> ids = mNotesListAdapter.getSelectedItemIds();
        finishActionModeIfNeeded();
        restoreNotes(ids);
    }

    private boolean isFocusedNotePinned() {
        return mFocusNoteDataItem != null && mFocusNoteDataItem.isPinned();
    }

    /**
     * 长按多选后批量置顶/取消置顶。目标状态取长按项的当前状态取反，
     * 与编辑页原有的“再点一次即取消”语义保持一致。
     */
    private void pinSelectedNotes() {
        final HashSet<Long> ids = mNotesListAdapter.getSelectedItemIds();
        final boolean pinned = !isFocusedNotePinned();
        finishActionModeIfNeeded();
        new AsyncTask<Void, Void, Boolean>() {
            protected Boolean doInBackground(Void... unused) {
                return DataUtils.setNotesPinned(mContentResolver, ids, pinned);
            }

            @Override
            protected void onPostExecute(Boolean done) {
                if (Boolean.TRUE.equals(done)) {
                    Toast.makeText(NotesListActivity.this,
                            pinned ? R.string.note_pinned : R.string.note_unpinned,
                            Toast.LENGTH_SHORT).show();
                } else {
                    Toast.makeText(NotesListActivity.this,
                            R.string.error_operation_failed, Toast.LENGTH_SHORT).show();
                }
                startAsyncNotesListQuery();
            }
        }.execute();
    }

    private void restoreNotes(final HashSet<Long> ids) {
        final int count = ids.size();
        new AsyncTask<Void, Void, Boolean>() {
            protected Boolean doInBackground(Void... unused) {
                return DataUtils.restoreNotesFromTrash(mContentResolver, ids);
            }

            @Override
            protected void onPostExecute(Boolean restored) {
                if (Boolean.TRUE.equals(restored)) {
                    Toast.makeText(NotesListActivity.this,
                            getString(R.string.info_notes_restored, count),
                            Toast.LENGTH_SHORT).show();
                } else {
                    Toast.makeText(NotesListActivity.this,
                            R.string.error_operation_failed, Toast.LENGTH_SHORT).show();
                }
                startAsyncNotesListQuery();
            }
        }.execute();
    }

    /**
     * 回收站内批量彻底删除：物理删除并刷新关联的桌面小部件。
     */
    private void permanentlyDeleteSelectedNotes() {
        final HashSet<Long> ids = mNotesListAdapter.getSelectedItemIds();
        final HashSet<AppWidgetAttribute> widgets = mNotesListAdapter.getSelectedWidget();
        final int count = ids.size();
        final boolean[] confirmed = new boolean[] { false };

        AlertDialog.Builder builder = new AlertDialog.Builder(NotesListActivity.this);
        builder.setTitle(getString(R.string.alert_title_delete_forever));
        builder.setIcon(android.R.drawable.ic_dialog_alert);
        builder.setMessage(getString(R.string.alert_message_delete_forever, count));
        builder.setPositiveButton(android.R.string.ok, new DialogInterface.OnClickListener() {
            public void onClick(DialogInterface dialog, int which) {
                confirmed[0] = true;
            }
        });
        builder.setNegativeButton(android.R.string.cancel, null);
        builder.setOnDismissListener(new DialogInterface.OnDismissListener() {
            public void onDismiss(DialogInterface dialog) {
                mNotesListView.postDelayed(new Runnable() {
                    public void run() {
                        finishActionModeIfNeeded();
                        if (confirmed[0]) {
                            permanentlyDeleteNotes(ids, widgets, count);
                        }
                    }
                }, 150);
            }
        });
        builder.show();
    }

    private void permanentlyDeleteNotes(final HashSet<Long> ids,
            final HashSet<AppWidgetAttribute> widgets, final int count) {
        new AsyncTask<Void, Void, Boolean>() {
            protected Boolean doInBackground(Void... unused) {
                return DataUtils.batchDeleteNotes(mContentResolver, ids);
            }

            @Override
            protected void onPostExecute(Boolean deleted) {
                if (Boolean.TRUE.equals(deleted)) {
                    updateWidgets(widgets);
                    Toast.makeText(NotesListActivity.this,
                            getString(R.string.info_notes_deleted, count),
                            Toast.LENGTH_SHORT).show();
                } else {
                    Toast.makeText(NotesListActivity.this,
                            R.string.error_operation_failed, Toast.LENGTH_SHORT).show();
                }
                startAsyncNotesListQuery();
            }
        }.execute();
    }

    /**
     * 清空回收站：先确认，再批量物理删除；删除完成后回到回收站空列表。
     */
    private void emptyTrash() {
        final int count = mNotesListAdapter.getCount();
        if (count <= 0) {
            Toast.makeText(this, R.string.info_trash_already_empty, Toast.LENGTH_SHORT).show();
            return;
        }
        AlertDialog.Builder builder = new AlertDialog.Builder(this);
        builder.setTitle(getString(R.string.alert_title_empty_trash));
        builder.setIcon(android.R.drawable.ic_dialog_alert);
        builder.setMessage(getString(R.string.alert_message_empty_trash, count));
        builder.setPositiveButton(android.R.string.ok, new DialogInterface.OnClickListener() {
            public void onClick(DialogInterface dialog, int which) {
                emptyTrashConfirmed();
            }
        });
        builder.setNegativeButton(android.R.string.cancel, null);
        builder.show();
    }

    private void emptyTrashConfirmed() {
        new AsyncTask<Void, Void, Boolean>() {
            private HashSet<Long> mIds;
            private HashSet<AppWidgetAttribute> mWidgets;
            private int mCount;

            protected Boolean doInBackground(Void... unused) {
                mIds = DataUtils.getTrashedNoteIds(mContentResolver);
                mWidgets = DataUtils.getFolderNoteWidget(mContentResolver, Notes.ID_TRASH_FOLER);
                mCount = mIds.size();
                if (mIds.isEmpty()) {
                    return true;
                }
                return DataUtils.batchDeleteNotes(mContentResolver, mIds);
            }

            @Override
            protected void onPostExecute(Boolean deleted) {
                if (Boolean.TRUE.equals(deleted)) {
                    updateWidgets(mWidgets);
                    Toast.makeText(NotesListActivity.this,
                            getString(R.string.info_trash_emptied, mCount),
                            Toast.LENGTH_SHORT).show();
                } else {
                    Toast.makeText(NotesListActivity.this,
                            R.string.error_operation_failed, Toast.LENGTH_SHORT).show();
                }
                startAsyncNotesListQuery();
            }
        }.execute();
    }

    /**
     * 回收站内单击便签：弹出“恢复/彻底删除”二选一，避免误编辑回收站内容。
     */
    private void showTrashNoteDialog(final NoteItemData data) {
        AlertDialog.Builder builder = new AlertDialog.Builder(this);
        builder.setTitle(DataUtils.getFormattedSnippet(data.getSnippet()));
        builder.setItems(new String[] {
                getString(R.string.menu_restore), getString(R.string.menu_delete_forever)
        }, new DialogInterface.OnClickListener() {
            public void onClick(DialogInterface dialog, int which) {
                HashSet<Long> ids = new HashSet<Long>();
                ids.add(data.getId());
                if (which == 0) {
                    restoreNotes(ids);
                } else {
                    AlertDialog.Builder confirm = new AlertDialog.Builder(NotesListActivity.this);
                    confirm.setTitle(getString(R.string.alert_title_delete_forever));
                    confirm.setIcon(android.R.drawable.ic_dialog_alert);
                    confirm.setMessage(getString(R.string.alert_message_delete_forever, 1));
                    confirm.setPositiveButton(android.R.string.ok,
                            new DialogInterface.OnClickListener() {
                                public void onClick(DialogInterface dialog, int which) {
                                    HashSet<Long> idSet = new HashSet<Long>();
                                    idSet.add(data.getId());
                                    permanentlyDeleteNotes(idSet, getWidgetsOf(data), 1);
                                }
                            });
                    confirm.setNegativeButton(android.R.string.cancel, null);
                    confirm.show();
                }
            }
        });
        builder.show();
    }

    private HashSet<AppWidgetAttribute> getWidgetsOf(NoteItemData data) {
        HashSet<AppWidgetAttribute> widgets = new HashSet<AppWidgetAttribute>();
        if (data.getWidgetId() != AppWidgetManager.INVALID_APPWIDGET_ID
                && data.getWidgetType() != Notes.TYPE_WIDGET_INVALIDE) {
            AppWidgetAttribute widget = new AppWidgetAttribute();
            widget.widgetId = data.getWidgetId();
            widget.widgetType = data.getWidgetType();
            widgets.add(widget);
        }
        return widgets;
    }

    private void updateWidgets(HashSet<AppWidgetAttribute> widgets) {
        if (widgets == null) {
            return;
        }
        for (AppWidgetAttribute widget : widgets) {
            if (widget.widgetId != AppWidgetManager.INVALID_APPWIDGET_ID
                    && widget.widgetType != Notes.TYPE_WIDGET_INVALIDE) {
                updateWidget(widget.widgetId, widget.widgetType);
            }
        }
    }

    private void finishActionModeIfNeeded() {
        // 不能只依赖 isInChoiceMode：API 36 上可能已经回调过 onDestroyActionMode，
        // 但分屏 ActionBar 仍残留；只要 ActionMode 实例还在就显式结束一次。
        mModeCallBack.finishActionMode();
    }

    /**
     * 兼容性处理：显式控制系统分屏操作栏的可见性。
     *
     * <p>Android 16 的 emulator 上，结束多选后 {@code split_action_bar} 偶尔
     * 仍然可见并显示一个失效的删除按钮；这里通过系统资源 id 找到该容器并隐藏。
     * 若系统没有该 id（不同 OEM 可能不同），方法直接返回，不影响正常流程。</p>
     */
    private void setSplitActionBarVisibility(int visibility) {
        int id = getResources().getIdentifier("split_action_bar", "id", "android");
        if (id == 0) {
            return;
        }
        View bar = getWindow().getDecorView().findViewById(id);
        if (bar != null) {
            bar.setVisibility(visibility);
        }
    }

    private void deleteFolder(long folderId) {
        if (folderId == Notes.ID_ROOT_FOLDER) {
            Log.e(TAG, "Wrong folder id, should not happen " + folderId);
            return;
        }

        HashSet<Long> ids = new HashSet<Long>();
        ids.add(folderId);
        HashSet<AppWidgetAttribute> widgets = DataUtils.getFolderNoteWidget(mContentResolver,
                folderId);
        // 文件夹删除保持原有语义：连同其下便签一起物理删除，不做回收站。
        DataUtils.batchDeleteNotes(mContentResolver, ids);
        updateWidgets(widgets);
    }

    private void openNode(NoteItemData data) {
        Intent intent = new Intent(this, NoteEditActivity.class);
        intent.setAction(Intent.ACTION_VIEW);
        intent.putExtra(Intent.EXTRA_UID, data.getId());
        this.startActivityForResult(intent, REQUEST_CODE_OPEN_NODE);
    }

    private void openFolder(NoteItemData data) {
        mCurrentFolderId = data.getId();
        startAsyncNotesListQuery();
        if (data.getId() == Notes.ID_CALL_RECORD_FOLDER) {
            mState = ListEditState.CALL_RECORD_FOLDER;
            mAddNewNote.setVisibility(View.GONE);
            mTitleBar.setText(R.string.call_record_folder_name);
        } else if (data.getId() == Notes.ID_TRASH_FOLER) {
            mState = ListEditState.TRASH_FOLDER;
            mAddNewNote.setVisibility(View.GONE);
            mTitleBar.setText(R.string.trash_folder_name);
        } else {
            mState = ListEditState.SUB_FOLDER;
            mTitleBar.setText(data.getSnippet());
        }
        mTitleBar.setVisibility(View.VISIBLE);
        // 新版系统会缓存选项菜单，切换文件夹后必须主动失效，否则仍显示根目录菜单。
        invalidateOptionsMenu();
    }

    public void onClick(View v) {
        if (v.getId() == R.id.btn_new_note) {
            createNewNote();
        }
    }

    private void showSoftInput() {
        InputMethodManager inputMethodManager = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (inputMethodManager != null) {
            inputMethodManager.toggleSoftInput(InputMethodManager.SHOW_FORCED, 0);
        }
    }

    private void hideSoftInput(View view) {
        InputMethodManager inputMethodManager = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        inputMethodManager.hideSoftInputFromWindow(view.getWindowToken(), 0);
    }

    private void showCreateOrModifyFolderDialog(final boolean create) {
        final AlertDialog.Builder builder = new AlertDialog.Builder(this);
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_edit_text, null);
        final EditText etName = (EditText) view.findViewById(R.id.et_foler_name);
        showSoftInput();
        if (!create) {
            if (mFocusNoteDataItem != null) {
                etName.setText(mFocusNoteDataItem.getSnippet());
                builder.setTitle(getString(R.string.menu_folder_change_name));
            } else {
                Log.e(TAG, "The long click data item is null");
                return;
            }
        } else {
            etName.setText("");
            builder.setTitle(this.getString(R.string.menu_create_folder));
        }

        builder.setPositiveButton(android.R.string.ok, null);
        builder.setNegativeButton(android.R.string.cancel, new DialogInterface.OnClickListener() {
            public void onClick(DialogInterface dialog, int which) {
                hideSoftInput(etName);
            }
        });

        final Dialog dialog = builder.setView(view).show();
        final Button positive = (Button)dialog.findViewById(android.R.id.button1);
        positive.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                hideSoftInput(etName);
                String name = etName.getText().toString();
                if (DataUtils.checkVisibleFolderName(mContentResolver, name)) {
                    Toast.makeText(NotesListActivity.this, getString(R.string.folder_exist, name),
                            Toast.LENGTH_LONG).show();
                    etName.setSelection(0, etName.length());
                    return;
                }
                if (!create) {
                    if (!TextUtils.isEmpty(name)) {
                        ContentValues values = new ContentValues();
                        values.put(NoteColumns.SNIPPET, name);
                        values.put(NoteColumns.TYPE, Notes.TYPE_FOLDER);
                        values.put(NoteColumns.LOCAL_MODIFIED, 1);
                        mContentResolver.update(Notes.CONTENT_NOTE_URI, values, NoteColumns.ID
                                + "=?", new String[] {
                            String.valueOf(mFocusNoteDataItem.getId())
                        });
                    }
                } else if (!TextUtils.isEmpty(name)) {
                    ContentValues values = new ContentValues();
                    values.put(NoteColumns.SNIPPET, name);
                    values.put(NoteColumns.TYPE, Notes.TYPE_FOLDER);
                    mContentResolver.insert(Notes.CONTENT_NOTE_URI, values);
                }
                dialog.dismiss();
            }
        });

        if (TextUtils.isEmpty(etName.getText())) {
            positive.setEnabled(false);
        }
        /**
         * When the name edit text is null, disable the positive button
         */
        etName.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
                // TODO Auto-generated method stub

            }

            public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (TextUtils.isEmpty(etName.getText())) {
                    positive.setEnabled(false);
                } else {
                    positive.setEnabled(true);
                }
            }

            public void afterTextChanged(Editable s) {
                // TODO Auto-generated method stub

            }
        });
    }

    @Override
    public void onBackPressed() {
        switch (mState) {
            case SUB_FOLDER:
                mCurrentFolderId = Notes.ID_ROOT_FOLDER;
                mState = ListEditState.NOTE_LIST;
                startAsyncNotesListQuery();
                mTitleBar.setVisibility(View.GONE);
                invalidateOptionsMenu();
                break;
            case CALL_RECORD_FOLDER:
            case TRASH_FOLDER:
                mCurrentFolderId = Notes.ID_ROOT_FOLDER;
                mState = ListEditState.NOTE_LIST;
                mAddNewNote.setVisibility(View.VISIBLE);
                mTitleBar.setVisibility(View.GONE);
                startAsyncNotesListQuery();
                invalidateOptionsMenu();
                break;
            case NOTE_LIST:
                super.onBackPressed();
                break;
            default:
                break;
        }
    }

    private void updateWidget(int appWidgetId, int appWidgetType) {
        Intent intent = new Intent(AppWidgetManager.ACTION_APPWIDGET_UPDATE);
        if (appWidgetType == Notes.TYPE_WIDGET_2X) {
            intent.setClass(this, NoteWidgetProvider_2x.class);
        } else if (appWidgetType == Notes.TYPE_WIDGET_4X) {
            intent.setClass(this, NoteWidgetProvider_4x.class);
        } else {
            Log.e(TAG, "Unspported widget type");
            return;
        }

        intent.putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, new int[] {
            appWidgetId
        });

        sendBroadcast(intent);
        setResult(RESULT_OK, intent);
    }

    private final OnCreateContextMenuListener mFolderOnCreateContextMenuListener = new OnCreateContextMenuListener() {
        public void onCreateContextMenu(ContextMenu menu, View v, ContextMenuInfo menuInfo) {
            if (mFocusNoteDataItem != null) {
                menu.setHeaderTitle(mFocusNoteDataItem.getSnippet());
                menu.add(0, MENU_FOLDER_VIEW, 0, R.string.menu_folder_view);
                menu.add(0, MENU_FOLDER_DELETE, 0, R.string.menu_folder_delete);
                menu.add(0, MENU_FOLDER_CHANGE_NAME, 0, R.string.menu_folder_change_name);
            }
        }
    };

    @Override
    public void onContextMenuClosed(Menu menu) {
        if (mNotesListView != null) {
            mNotesListView.setOnCreateContextMenuListener(null);
        }
        super.onContextMenuClosed(menu);
    }

    @Override
    public boolean onContextItemSelected(MenuItem item) {
        if (mFocusNoteDataItem == null) {
            Log.e(TAG, "The long click data item is null");
            return false;
        }
        switch (item.getItemId()) {
            case MENU_FOLDER_VIEW:
                openFolder(mFocusNoteDataItem);
                break;
            case MENU_FOLDER_DELETE:
                AlertDialog.Builder builder = new AlertDialog.Builder(this);
                builder.setTitle(getString(R.string.alert_title_delete));
                builder.setIcon(android.R.drawable.ic_dialog_alert);
                builder.setMessage(getString(R.string.alert_message_delete_folder));
                builder.setPositiveButton(android.R.string.ok,
                        new DialogInterface.OnClickListener() {
                            public void onClick(DialogInterface dialog, int which) {
                                deleteFolder(mFocusNoteDataItem.getId());
                            }
                        });
                builder.setNegativeButton(android.R.string.cancel, null);
                builder.show();
                break;
            case MENU_FOLDER_CHANGE_NAME:
                showCreateOrModifyFolderDialog(false);
                break;
            default:
                break;
        }

        return true;
    }

    @Override
    public boolean onPrepareOptionsMenu(Menu menu) {
        menu.clear();
        if (mState == ListEditState.NOTE_LIST) {
            getMenuInflater().inflate(R.menu.note_list, menu);
            // set sync or sync_cancel
            menu.findItem(R.id.menu_sync).setTitle(
                    GTaskSyncService.isSyncing() ? R.string.menu_sync_cancel : R.string.menu_sync);
        } else if (mState == ListEditState.SUB_FOLDER) {
            getMenuInflater().inflate(R.menu.sub_folder, menu);
        } else if (mState == ListEditState.CALL_RECORD_FOLDER) {
            getMenuInflater().inflate(R.menu.call_record_folder, menu);
        } else if (mState == ListEditState.TRASH_FOLDER) {
            getMenuInflater().inflate(R.menu.trash_folder, menu);
        } else {
            Log.e(TAG, "Wrong state:" + mState);
        }
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        int itemId = item.getItemId();
        if (itemId == R.id.menu_new_folder) {
            showCreateOrModifyFolderDialog(true);
        } else if (itemId == R.id.menu_export_text) {
            exportNoteToText();
        } else if (itemId == R.id.menu_sync) {
            if (isSyncMode()) {
                if (TextUtils.equals(item.getTitle(), getString(R.string.menu_sync))) {
                    GTaskSyncService.startSync(this);
                } else {
                    GTaskSyncService.cancelSync(this);
                }
            } else {
                startPreferenceActivity();
            }
        } else if (itemId == R.id.menu_setting) {
            startPreferenceActivity();
        } else if (itemId == R.id.menu_new_note) {
            createNewNote();
        } else if (itemId == R.id.menu_search) {
            onSearchRequested();
        } else if (itemId == R.id.menu_empty_trash) {
            emptyTrash();
        }
        return true;
    }

    @Override
    public boolean onSearchRequested() {
        startSearch(null, false, null /* appData */, false);
        return true;
    }

    private void exportNoteToText() {
        final BackupUtils backup = BackupUtils.getInstance(NotesListActivity.this);
        new AsyncTask<Void, Void, Integer>() {

            @Override
            protected Integer doInBackground(Void... unused) {
                return backup.exportToText();
            }

            @Override
            protected void onPostExecute(Integer result) {
                if (result == BackupUtils.STATE_SD_CARD_UNMOUONTED) {
                    AlertDialog.Builder builder = new AlertDialog.Builder(NotesListActivity.this);
                    builder.setTitle(NotesListActivity.this
                            .getString(R.string.failed_sdcard_export));
                    builder.setMessage(NotesListActivity.this
                            .getString(R.string.error_sdcard_unmounted));
                    builder.setPositiveButton(android.R.string.ok, null);
                    builder.show();
                } else if (result == BackupUtils.STATE_SUCCESS) {
                    AlertDialog.Builder builder = new AlertDialog.Builder(NotesListActivity.this);
                    builder.setTitle(NotesListActivity.this
                            .getString(R.string.success_sdcard_export));
                    builder.setMessage(NotesListActivity.this.getString(
                            R.string.format_exported_file_location, backup
                                    .getExportedTextFileName(), backup.getExportedTextFileDir()));
                    builder.setPositiveButton(android.R.string.ok, null);
                    builder.show();
                } else if (result == BackupUtils.STATE_SYSTEM_ERROR) {
                    AlertDialog.Builder builder = new AlertDialog.Builder(NotesListActivity.this);
                    builder.setTitle(NotesListActivity.this
                            .getString(R.string.failed_sdcard_export));
                    builder.setMessage(NotesListActivity.this
                            .getString(R.string.error_sdcard_export));
                    builder.setPositiveButton(android.R.string.ok, null);
                    builder.show();
                }
            }

        }.execute();
    }

    private boolean isSyncMode() {
        return NotesPreferenceActivity.getSyncAccountName(this).trim().length() > 0;
    }

    private void startPreferenceActivity() {
        Activity from = getParent() != null ? getParent() : this;
        Intent intent = new Intent(from, NotesPreferenceActivity.class);
        from.startActivityIfNeeded(intent, -1);
    }

    private class OnListItemClickListener implements OnItemClickListener {

        public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
            if (mSuppressClickAfterLongPress) {
                mSuppressClickAfterLongPress = false;
                return;
            }
            if (view instanceof NotesListItem) {
                NoteItemData item = ((NotesListItem) view).getItemData();
                if (mNotesListAdapter.isInChoiceMode()) {
                    if (item.getType() == Notes.TYPE_NOTE) {
                        position = position - mNotesListView.getHeaderViewsCount();
                        mModeCallBack.onItemCheckedStateChanged(null, position, id,
                                !mNotesListAdapter.isSelectedItem(position));
                    }
                    return;
                }

                switch (mState) {
                    case NOTE_LIST:
                        if (item.getType() == Notes.TYPE_FOLDER
                                || item.getType() == Notes.TYPE_SYSTEM) {
                            openFolder(item);
                        } else if (item.getType() == Notes.TYPE_NOTE) {
                            openNode(item);
                        } else {
                            Log.e(TAG, "Wrong note type in NOTE_LIST");
                        }
                        break;
                    case SUB_FOLDER:
                    case CALL_RECORD_FOLDER:
                        if (item.getType() == Notes.TYPE_NOTE) {
                            openNode(item);
                        } else {
                            Log.e(TAG, "Wrong note type in SUB_FOLDER");
                        }
                        break;
                    case TRASH_FOLDER:
                        if (item.getType() == Notes.TYPE_NOTE) {
                            showTrashNoteDialog(item);
                        }
                        break;
                    default:
                        break;
                }
            }
        }

    }

    private void startQueryDestinationFolders() {
        String selection = NoteColumns.TYPE + "=? AND " + NoteColumns.PARENT_ID + "<>? AND " + NoteColumns.ID + "<>?";
        selection = (mState == ListEditState.NOTE_LIST) ? selection:
            "(" + selection + ") OR (" + NoteColumns.ID + "=" + Notes.ID_ROOT_FOLDER + ")";

        mBackgroundQueryHandler.startQuery(FOLDER_LIST_QUERY_TOKEN,
                null,
                Notes.CONTENT_NOTE_URI,
                FoldersListAdapter.PROJECTION,
                selection,
                new String[] {
                        String.valueOf(Notes.TYPE_FOLDER),
                        String.valueOf(Notes.ID_TRASH_FOLER),
                        String.valueOf(mCurrentFolderId)
                },
                NoteColumns.MODIFIED_DATE + " DESC");
    }

    public boolean onItemLongClick(AdapterView<?> parent, View view, int position, long id) {
        if (view instanceof NotesListItem) {
            mFocusNoteDataItem = ((NotesListItem) view).getItemData();
            if (mFocusNoteDataItem.getType() == Notes.TYPE_NOTE && !mNotesListAdapter.isInChoiceMode()) {
                if (mNotesListView.startActionMode(mModeCallBack) != null) {
                    // 部分系统版本会异步回调 onCreateActionMode，而它内部的
                    // setChoiceMode(true) 会清空选择，因此把首次选中延后到布局之后。
                    final int adapterPosition = position - mNotesListView.getHeaderViewsCount();
                    final long itemId = id;
                    mSuppressClickAfterLongPress = true;
                    mNotesListView.postDelayed(new Runnable() {
                        public void run() {
                            mSuppressClickAfterLongPress = false;
                        }
                    }, 700);
                    mNotesListView.post(new Runnable() {
                        public void run() {
                            if (mNotesListAdapter.isInChoiceMode()) {
                                mModeCallBack.onItemCheckedStateChanged(null, adapterPosition,
                                        itemId, true);
                            }
                        }
                    });
                    mNotesListView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                } else {
                    Log.e(TAG, "startActionMode fails");
                }
            } else if (mFocusNoteDataItem.getType() == Notes.TYPE_FOLDER) {
                mNotesListView.setOnCreateContextMenuListener(mFolderOnCreateContextMenuListener);
            }
        }
        return false;
    }
}
