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

import android.content.Context;
import android.database.Cursor;
import android.provider.ContactsContract.CommonDataKinds.Phone;
import android.provider.ContactsContract.Data;
import android.telephony.PhoneNumberUtils;
import android.util.Log;

import java.util.HashMap;

/**
 * Contact 负责“电话号码 → 联系人姓名”的解析，供通话记录便签显示对方姓名。
 *
 * 架构位置：属于 data 层的轻量工具类，不持有 Context；
 * 由通话记录相关界面在渲染每条记录时调用。
 *
 * 协作关系：借助系统 ContactsContract 的 Data 表与 phone_lookup 索引查询，
 * 结果写入静态缓存 HashMap，避免列表滚动时反复跨进程查询联系人库。
 */
public class Contact {
    /** 号码→姓名的进程内缓存；懒初始化，不设上限，条目数受通话号码数量约束。 */
    private static HashMap<String, String> sContactCache;
    /** 日志标签。 */
    private static final String TAG = "Contact";

    /**
     * 联系人查询条件模板。逐项含义：
     * PHONE_NUMBERS_EQUAL 做号码等价比较，忽略国家码、空格、连字符等格式差异；
     * mime_type 限定为电话类型，排除邮箱等其他 Data 行；
     * raw_contact_id 限定在 phone_lookup 的规范化前缀索引里命中，借系统索引加速。
     * 末尾的 min_match = '+' 表示前缀为占位符，查询前替换成号码的最小匹配串。
     */
    private static final String CALLER_ID_SELECTION = "PHONE_NUMBERS_EQUAL(" + Phone.NUMBER
    + ",?) AND " + Data.MIMETYPE + "='" + Phone.CONTENT_ITEM_TYPE + "'"
    + " AND " + Data.RAW_CONTACT_ID + " IN "
            + "(SELECT raw_contact_id "
            + " FROM phone_lookup"
            + " WHERE min_match = '+')";

    /**
     * 查询号码对应的联系人显示名。
     *
     * @param context 用于获取 ContentResolver 的上下文，不可为 null
     * @param phoneNumber 待解析的原始号码，可为带 +86、空格等形式
     * @return 联系人姓名；未匹配到或读取失败时返回 null，由调用方回退显示号码
     * 副作用：首次查询会访问系统联系人库并写入静态缓存；Cursor 在 finally 中关闭。
     */
    public static String getContact(Context context, String phoneNumber) {
        // 懒初始化缓存：首次调用才分配，避免类加载时就占内存。
        if(sContactCache == null) {
            sContactCache = new HashMap<String, String>();
        }

        // 命中缓存直接返回，未命中才走跨进程查询。
        if(sContactCache.containsKey(phoneNumber)) {
            return sContactCache.get(phoneNumber);
        }

        // 用号码的最小匹配前缀（如后 7 位）替换模板里的 '+' 占位符，缩小比对范围。
        String selection = CALLER_ID_SELECTION.replace("+",
                PhoneNumberUtils.toCallerIDMinMatch(phoneNumber));
        // 查 ContactsContract.Data 表，只取显示名；原号码作为 selectionArgs 参与比较。
        Cursor cursor = context.getContentResolver().query(
                Data.CONTENT_URI,
                new String [] { Phone.DISPLAY_NAME },
                selection,
                new String[] { phoneNumber },
                null);

        // 查不到联系人属正常情况：记一条 debug 日志并返回 null。
        if (cursor != null && cursor.moveToFirst()) {
            try {
                // 读到姓名后写入缓存，同一号码后续不再查库。
                String name = cursor.getString(0);
                sContactCache.put(phoneNumber, name);
                return name;
            } catch (IndexOutOfBoundsException e) {
                // 防御性处理：列下标异常时不应让通话记录界面崩溃。
                Log.e(TAG, " Cursor get string error " + e.toString());
                return null;
            } finally {
                // 保证 Cursor 关闭，避免 SQLite 游标泄漏；即使 getString 抛异常也会执行。
                cursor.close();
            }
        } else {
            Log.d(TAG, "No contact matched with number:" + phoneNumber);
            return null;
        }
    }
}
