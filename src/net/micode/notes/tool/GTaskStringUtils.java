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

// 集中定义旧版 Google Tasks 请求、响应以及应用自己写入的便签元数据键名。
// 调试同步日志或测试数据时，可在这里把序列化字段对应到代码。
public class GTaskStringUtils {

    public final static String GTASK_JSON_ACTION_ID = "action_id";

    public final static String GTASK_JSON_ACTION_LIST = "action_list";

    public final static String GTASK_JSON_ACTION_TYPE = "action_type";

    public final static String GTASK_JSON_ACTION_TYPE_CREATE = "create";

    public final static String GTASK_JSON_ACTION_TYPE_GETALL = "get_all";

    public final static String GTASK_JSON_ACTION_TYPE_MOVE = "move";

    public final static String GTASK_JSON_ACTION_TYPE_UPDATE = "update";

    public final static String GTASK_JSON_CREATOR_ID = "creator_id";

    public final static String GTASK_JSON_CHILD_ENTITY = "child_entity";

    public final static String GTASK_JSON_CLIENT_VERSION = "client_version";

    public final static String GTASK_JSON_COMPLETED = "completed";

    public final static String GTASK_JSON_CURRENT_LIST_ID = "current_list_id";

    public final static String GTASK_JSON_DEFAULT_LIST_ID = "default_list_id";

    public final static String GTASK_JSON_DELETED = "deleted";

    public final static String GTASK_JSON_DEST_LIST = "dest_list";

    public final static String GTASK_JSON_DEST_PARENT = "dest_parent";

    public final static String GTASK_JSON_DEST_PARENT_TYPE = "dest_parent_type";

    public final static String GTASK_JSON_ENTITY_DELTA = "entity_delta";

    public final static String GTASK_JSON_ENTITY_TYPE = "entity_type";

    public final static String GTASK_JSON_GET_DELETED = "get_deleted";

    public final static String GTASK_JSON_ID = "id";

    public final static String GTASK_JSON_INDEX = "index";

    public final static String GTASK_JSON_LAST_MODIFIED = "last_modified";

    public final static String GTASK_JSON_LATEST_SYNC_POINT = "latest_sync_point";

    public final static String GTASK_JSON_LIST_ID = "list_id";

    public final static String GTASK_JSON_LISTS = "lists";

    public final static String GTASK_JSON_NAME = "name";

    // 创建响应中的 new_id 会写回实体 gid，后续更新通过 id 引用该实体。
    public final static String GTASK_JSON_NEW_ID = "new_id";

    public final static String GTASK_JSON_NOTES = "notes";

    public final static String GTASK_JSON_PARENT_ID = "parent_id";

    public final static String GTASK_JSON_PRIOR_SIBLING_ID = "prior_sibling_id";

    public final static String GTASK_JSON_RESULTS = "results";

    public final static String GTASK_JSON_SOURCE_LIST = "source_list";

    public final static String GTASK_JSON_TASKS = "tasks";

    public final static String GTASK_JSON_TYPE = "type";

    public final static String GTASK_JSON_TYPE_GROUP = "GROUP";

    public final static String GTASK_JSON_TYPE_TASK = "TASK";

    public final static String GTASK_JSON_USER = "user";

    // 同步器用此前缀识别便签管理的远端列表，并单独处理默认、通话和元数据列表。
    public final static String MIUI_FOLDER_PREFFIX = "[MIUI_Notes]";

    public final static String FOLDER_DEFAULT = "Default";

    public final static String FOLDER_CALL_NOTE = "Call_Note";

    public final static String FOLDER_META = "METADATA";

    // meta_gid 将元数据任务指回原任务。meta_note 保存便签级字段，meta_data 保存关联数据行。
    public final static String META_HEAD_GTASK_ID = "meta_gid";

    public final static String META_HEAD_NOTE = "meta_note";

    public final static String META_HEAD_DATA = "meta_data";

    public final static String META_NOTE_NAME = "[META INFO] DON'T UPDATE AND DELETE";

}
