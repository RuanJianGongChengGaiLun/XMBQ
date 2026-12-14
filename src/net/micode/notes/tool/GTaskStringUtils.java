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

/**
 * 与 Google Tasks（GTask）同步协议相关的字符串常量集合。
 * 包含 JSON 字段名、动作类型、便签文件夹名前缀与元信息节点名。
 * 被 net.micode.notes.gtask.remote 与 net.micode.notes.gtask.data 包调用。
 */
public class GTaskStringUtils {

    // 以下为 GTask JSON 协议字段名，客户端与服务端必须保持一致，不可随意改名
    public final static String GTASK_JSON_ACTION_ID = "action_id"; // 动作序号

    public final static String GTASK_JSON_ACTION_LIST = "action_list"; // 动作数组

    public final static String GTASK_JSON_ACTION_TYPE = "action_type"; // 动作类型

    public final static String GTASK_JSON_ACTION_TYPE_CREATE = "create"; // 创建

    public final static String GTASK_JSON_ACTION_TYPE_GETALL = "get_all"; // 拉取全部

    public final static String GTASK_JSON_ACTION_TYPE_MOVE = "move"; // 移动

    public final static String GTASK_JSON_ACTION_TYPE_UPDATE = "update"; // 更新

    public final static String GTASK_JSON_CREATOR_ID = "creator_id"; // 创建者 id

    public final static String GTASK_JSON_CHILD_ENTITY = "child_entity"; // 子实体

    public final static String GTASK_JSON_CLIENT_VERSION = "client_version"; // 客户端版本

    public final static String GTASK_JSON_COMPLETED = "completed"; // 是否完成

    public final static String GTASK_JSON_CURRENT_LIST_ID = "current_list_id"; // 当前列表 id

    public final static String GTASK_JSON_DEFAULT_LIST_ID = "default_list_id"; // 默认列表 id

    public final static String GTASK_JSON_DELETED = "deleted"; // 是否已删除

    public final static String GTASK_JSON_DEST_LIST = "dest_list"; // 目标列表

    public final static String GTASK_JSON_DEST_PARENT = "dest_parent"; // 目标父节点

    public final static String GTASK_JSON_DEST_PARENT_TYPE = "dest_parent_type"; // 目标父节点类型

    public final static String GTASK_JSON_ENTITY_DELTA = "entity_delta"; // 实体增量

    public final static String GTASK_JSON_ENTITY_TYPE = "entity_type"; // 实体类型

    public final static String GTASK_JSON_GET_DELETED = "get_deleted"; // 是否取回已删除

    public final static String GTASK_JSON_ID = "id"; // 实体 id

    public final static String GTASK_JSON_INDEX = "index"; // 排序下标

    public final static String GTASK_JSON_LAST_MODIFIED = "last_modified"; // 最后修改

    public final static String GTASK_JSON_LATEST_SYNC_POINT = "latest_sync_point"; // 最近同步点

    public final static String GTASK_JSON_LIST_ID = "list_id"; // 所属列表 id

    public final static String GTASK_JSON_LISTS = "lists"; // 列表数组

    public final static String GTASK_JSON_NAME = "name"; // 名称

    public final static String GTASK_JSON_NEW_ID = "new_id"; // 新 id

    public final static String GTASK_JSON_NOTES = "notes"; // 备注

    public final static String GTASK_JSON_PARENT_ID = "parent_id"; // 父节点 id

    public final static String GTASK_JSON_PRIOR_SIBLING_ID = "prior_sibling_id"; // 前一兄弟 id

    public final static String GTASK_JSON_RESULTS = "results"; // 结果数组

    public final static String GTASK_JSON_SOURCE_LIST = "source_list"; // 源列表

    public final static String GTASK_JSON_TASKS = "tasks"; // 任务数组

    public final static String GTASK_JSON_TYPE = "type"; // 类型字段

    public final static String GTASK_JSON_TYPE_GROUP = "GROUP"; // 分组

    public final static String GTASK_JSON_TYPE_TASK = "TASK"; // 任务

    public final static String GTASK_JSON_USER = "user"; // 用户信息

    // 注意：常量名中的 PREFFIX 为拼写错误（应为 PREFIX），为兼容调用方未改名。
    public final static String MIUI_FOLDER_PREFFIX = "[MIUI_Notes]"; // 便签文件夹名前缀

    // 三类特殊文件夹名：默认列表、通话记录、元信息列表
    public final static String FOLDER_DEFAULT = "Default"; // 默认文件夹名

    public final static String FOLDER_CALL_NOTE = "Call_Note"; // 通话记录文件夹

    public final static String FOLDER_META = "METADATA"; // 元信息文件夹

    // 元信息便签中的段落标记键，用于在正文里定位 gid / note / data 段
    public final static String META_HEAD_GTASK_ID = "meta_gid"; // 元信息 gid 键

    public final static String META_HEAD_NOTE = "meta_note"; // 元信息便签段

    public final static String META_HEAD_DATA = "meta_data"; // 元信息数据段

    // 注意：该字符串是写进便签正文的哨兵值，改名后旧数据将无法识别
    public final static String META_NOTE_NAME = "[META INFO] DON'T UPDATE AND DELETE";

}
