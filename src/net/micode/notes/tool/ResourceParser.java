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
import android.preference.PreferenceManager;

import net.micode.notes.R;
import net.micode.notes.ui.NotesPreferenceActivity;

/**
 * 资源解析器：把“颜色索引 / 字号索引”映射为具体的 drawable 与 style 资源 id，
 * 供便签列表、编辑界面与桌面小部件统一取用，避免各处硬编码资源常量。
 * 被 net.micode.notes.ui、net.micode.notes.widget 等包调用。
 */
public class ResourceParser {

    // 颜色索引常量：数值同时用作背景资源数组下标，顺序不能随意调整
    public static final int YELLOW           = 0; // 黄色
    public static final int BLUE             = 1; // 蓝色
    public static final int WHITE            = 2; // 白色
    public static final int GREEN            = 3; // 绿色
    public static final int RED              = 4; // 红色

    // 默认背景色：未开启“随机背景”时新建便签使用黄色
    public static final int BG_DEFAULT_COLOR = YELLOW;

    // 字号索引常量：同时用作 TEXTAPPEARANCE_RESOURCES 数组下标
    public static final int TEXT_SMALL       = 0; // 小号
    public static final int TEXT_MEDIUM      = 1; // 中号
    public static final int TEXT_LARGE       = 2; // 大号
    public static final int TEXT_SUPER       = 3; // 超大

    // 默认字号：中号
    public static final int BG_DEFAULT_FONT_SIZE = TEXT_MEDIUM;

    /**
     * 编辑界面背景资源表：按颜色索引取编辑区与标题栏的 drawable。
     */
    public static class NoteBgResources {
        // 下标即颜色索引（YELLOW=0 … RED=4），必须与上方常量顺序一致
        private final static int [] BG_EDIT_RESOURCES = new int [] {
            R.drawable.edit_yellow,
            R.drawable.edit_blue,
            R.drawable.edit_white,
            R.drawable.edit_green,
            R.drawable.edit_red
        };

        // 标题栏背景，与编辑区背景一一对应
        private final static int [] BG_EDIT_TITLE_RESOURCES = new int [] {
            R.drawable.edit_title_yellow,
            R.drawable.edit_title_blue,
            R.drawable.edit_title_white,
            R.drawable.edit_title_green,
            R.drawable.edit_title_red
        };

        /**
         * 取编辑区背景图资源 id。
         * @param id 颜色索引，取值 0..4
         * 注意：未做越界检查，传入非法索引会抛 ArrayIndexOutOfBoundsException。
         */
        public static int getNoteBgResource(int id) {
            return BG_EDIT_RESOURCES[id];
        }

        /**
         * 取编辑区标题栏背景图资源 id，索引含义与 getNoteBgResource 相同。
         */
        public static int getNoteTitleBgResource(int id) {
            return BG_EDIT_TITLE_RESOURCES[id];
        }
    }

    /**
     * 取新建便签的默认背景色索引。
     * @return 开启“随机背景色”偏好时返回 0..4 的随机值，否则返回 BG_DEFAULT_COLOR
     * 副作用：读取默认 SharedPreferences。
     */
    public static int getDefaultBgId(Context context) {
        if (PreferenceManager.getDefaultSharedPreferences(context).getBoolean(
                NotesPreferenceActivity.PREFERENCE_SET_BG_COLOR_KEY, false)) {
            // Math.random() 返回 [0,1)，乘数组长度再取整，结果恰好落在合法下标内
            return (int) (Math.random() * NoteBgResources.BG_EDIT_RESOURCES.length);
        // 未开启随机背景时使用固定默认色
        } else {
            return BG_DEFAULT_COLOR;
        }
    }

    /**
     * 列表项背景资源表：按位置分为首项 / 中间项 / 末项 / 单项四种圆角形态。
     */
    public static class NoteItemBgResources {
        // 首项：上圆角
        private final static int [] BG_FIRST_RESOURCES = new int [] {
            R.drawable.list_yellow_up,
            R.drawable.list_blue_up,
            R.drawable.list_white_up,
            R.drawable.list_green_up,
            R.drawable.list_red_up
        };

        // 中间项：上下均为直边
        private final static int [] BG_NORMAL_RESOURCES = new int [] {
            R.drawable.list_yellow_middle,
            R.drawable.list_blue_middle,
            R.drawable.list_white_middle,
            R.drawable.list_green_middle,
            R.drawable.list_red_middle
        };

        // 末项：下圆角
        private final static int [] BG_LAST_RESOURCES = new int [] {
            R.drawable.list_yellow_down,
            R.drawable.list_blue_down,
            R.drawable.list_white_down,
            R.drawable.list_green_down,
            R.drawable.list_red_down,
        };

        // 单项：上下都圆角，列表只有一条记录时使用
        private final static int [] BG_SINGLE_RESOURCES = new int [] {
            R.drawable.list_yellow_single,
            R.drawable.list_blue_single,
            R.drawable.list_white_single,
            R.drawable.list_green_single,
            R.drawable.list_red_single
        };

        /** 取首项背景资源 id，下标为颜色索引。 */
        public static int getNoteBgFirstRes(int id) {
            return BG_FIRST_RESOURCES[id];
        }

        /** 取末项背景资源 id，下标为颜色索引。 */
        public static int getNoteBgLastRes(int id) {
            return BG_LAST_RESOURCES[id];
        }

        /** 取单项背景资源 id，下标为颜色索引。 */
        public static int getNoteBgSingleRes(int id) {
            return BG_SINGLE_RESOURCES[id];
        }

        /** 取中间项背景资源 id，下标为颜色索引。 */
        public static int getNoteBgNormalRes(int id) {
            return BG_NORMAL_RESOURCES[id];
        }

        /** 取文件夹图标背景资源 id，与颜色无关。 */
        public static int getFolderBgRes() {
            return R.drawable.list_folder;
        }
    }

    /**
     * 桌面小部件背景资源表：2x 与 4x 两种尺寸，各自按颜色索引取图。
     */
    public static class WidgetBgResources {
        // 2x 小部件背景，下标为颜色索引
        private final static int [] BG_2X_RESOURCES = new int [] {
            R.drawable.widget_2x_yellow,
            R.drawable.widget_2x_blue,
            R.drawable.widget_2x_white,
            R.drawable.widget_2x_green,
            R.drawable.widget_2x_red,
        };

        /** 取 2x 小部件背景资源 id，下标为颜色索引。 */
        public static int getWidget2xBgResource(int id) {
            return BG_2X_RESOURCES[id];
        }

        // 4x 小部件背景，顺序与 2x 保持一致
        private final static int [] BG_4X_RESOURCES = new int [] {
            R.drawable.widget_4x_yellow,
            R.drawable.widget_4x_blue,
            R.drawable.widget_4x_white,
            R.drawable.widget_4x_green,
            R.drawable.widget_4x_red
        };

        /** 取 4x 小部件背景资源 id，下标为颜色索引。 */
        public static int getWidget4xBgResource(int id) {
            return BG_4X_RESOURCES[id];
        }
    }

    /**
     * 正文字号资源表：把字号索引映射为 R.style.TextAppearance* 样式。
     */
    public static class TextAppearanceResources {
        // 下标即字号索引（TEXT_SMALL=0 … TEXT_SUPER=3），顺序必须与常量一致
        private final static int [] TEXTAPPEARANCE_RESOURCES = new int [] {
            R.style.TextAppearanceNormal,
            R.style.TextAppearanceMedium,
            R.style.TextAppearanceLarge,
            R.style.TextAppearanceSuper
        };

        /**
         * 取正文字号对应的 style 资源 id。
         * @param id 字号索引，取值 0..3
         * @return 合法索引返回对应样式，越界时回退到 BG_DEFAULT_FONT_SIZE
         */
        public static int getTexAppearanceResource(int id) {
            /**
             * HACKME: Fix bug of store the resource id in shared preference.
             * The id may larger than the length of resources, in this case,
             * return the {@link ResourceParser#BG_DEFAULT_FONT_SIZE}
             */
            // 共享偏好中可能残留超出数组长度的历史字号 id，
            // 越界时回退到默认字号，避免数组下标越界崩溃。
            // 注意：只判断了上界，负数下标仍会抛 ArrayIndexOutOfBoundsException
            if (id >= TEXTAPPEARANCE_RESOURCES.length) {
                return BG_DEFAULT_FONT_SIZE;
            }
            return TEXTAPPEARANCE_RESOURCES[id];
        }

        /** @return 可选字号数量，供偏好设置界面生成选项。 */
        public static int getResourcesSize() {
            return TEXTAPPEARANCE_RESOURCES.length;
        }
    }
}
