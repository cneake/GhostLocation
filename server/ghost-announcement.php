<?php
/**
 * Plugin Name: GhostLocation 公告管理
 * Description: 位置精灵（GhostLocation）App 系统公告：WordPress 后台发布，REST API 下发。提供 ghost/v1/announcements/current（兼容旧 App 弹窗）与 ghost/v1/announcements（公告列表）两个只读接口。
 * Version: 1.1.0
 * Author: GhostLocation
 */

if (!defined('ABSPATH')) {
    exit;
}

// ─────────────────────────── 存储 ───────────────────────────

define('GHOST_ANN_OPTION', 'ghost_announcements');

/**
 * 读取全部公告（数组）
 */
function ghost_ann_get_all() {
    $data = get_option(GHOST_ANN_OPTION, array());
    return is_array($data) ? $data : array();
}

/**
 * 保存全部公告
 */
function ghost_ann_save_all($list) {
    update_option(GHOST_ANN_OPTION, array_values($list), false);
}

/**
 * 单条公告字段清洗
 */
function ghost_ann_sanitize($item) {
    $defaults = array(
        'id'         => 0,
        'title'      => '',
        'content'    => '',
        'level'      => 'info',
        'audience'   => 'all',
        'start_date' => '',
        'end_date'   => '',
        'enabled'    => true,
        'updated_at' => '',
    );
    $item = wp_parse_args($item, $defaults);

    $item['title']      = sanitize_text_field($item['title']);
    $item['content']    = wp_kses_post($item['content']);
    $item['level']      = in_array($item['level'], array('info', 'success', 'warning', 'error'), true) ? $item['level'] : 'info';
    $item['audience']   = in_array($item['audience'], array('all', 'apk_user', 'free_user', 'paid_user', 'detected_user'), true) ? $item['audience'] : 'all';
    $item['start_date'] = preg_match('/^\d{4}-\d{2}-\d{2}$/', $item['start_date']) ? $item['start_date'] : '';
    $item['end_date']   = preg_match('/^\d{4}-\d{2}-\d{2}$/', $item['end_date']) ? $item['end_date'] : '';
    $item['enabled']    = (bool) $item['enabled'];
    $item['updated_at'] = current_time('mysql');
    return $item;
}

/**
 * 公告是否在有效期内
 */
function ghost_ann_is_active($ann) {
    if (empty($ann['enabled'])) {
        return false;
    }
    $today = current_time('Y-m-d');
    if (!empty($ann['start_date']) && $today < $ann['start_date']) {
        return false;
    }
    if (!empty($ann['end_date']) && $today > $ann['end_date']) {
        return false;
    }
    return true;
}

/**
 * 受众是否匹配：all 对所有人可见；其他受众仅精确匹配
 */
function ghost_ann_audience_match($ann, $audience) {
    $audience = ($audience && in_array($audience, array('apk_user', 'free_user', 'paid_user', 'detected_user'), true)) ? $audience : 'all';
    if ($ann['audience'] === 'all' || $ann['audience'] === $audience) {
        return true;
    }
    return false;
}

// ─────────────────────────── REST 接口 ───────────────────────────

/**
 * 公共字段输出（与 App AnnouncementManager 字段对齐）
 */
function ghost_ann_to_api($ann) {
    return array(
        'id'         => (int) $ann['id'],
        'title'      => $ann['title'],
        'content'    => $ann['content'],
        'level'      => $ann['level'],
        'audience'   => $ann['audience'],
        'categories' => array(),
        'start_date' => $ann['start_date'],
        'end_date'   => $ann['end_date'],
        'updated_at' => $ann['updated_at'],
    );
}

/**
 * GET /wp-json/ghost/v1/announcements/current?audience=xxx
 * 返回第一条匹配且生效的公告；无则 enabled:false（兼容旧 App）
 */
function ghost_ann_rest_current($request) {
    $audience = $request->get_param('audience');
    $list = ghost_ann_get_all();
    // 优先返回最新编辑的：按 updated_at 倒序
    usort($list, function ($a, $b) {
        return strcmp($b['updated_at'], $a['updated_at']);
    });
    foreach ($list as $ann) {
        if (ghost_ann_is_active($ann) && ghost_ann_audience_match($ann, $audience)) {
            $out = ghost_ann_to_api($ann);
            $out['enabled'] = true;
            return new WP_REST_Response($out, 200);
        }
    }
    return new WP_REST_Response(array(
        'enabled'  => false,
        'id'       => 0,
        'title'    => '',
        'content'  => '',
        'audience' => 'all',
    ), 200);
}

/**
 * GET /wp-json/ghost/v1/announcements?audience=xxx
 * 返回全部生效且匹配受众的公告（新的系统公告列表接口）
 */
function ghost_ann_rest_list($request) {
    $audience = $request->get_param('audience');
    $list = ghost_ann_get_all();
    usort($list, function ($a, $b) {
        return strcmp($b['updated_at'], $a['updated_at']);
    });
    $out = array();
    foreach ($list as $ann) {
        if (ghost_ann_is_active($ann) && ghost_ann_audience_match($ann, $audience)) {
            $out[] = ghost_ann_to_api($ann);
        }
    }
    return new WP_REST_Response($out, 200);
}

function ghost_ann_register_routes() {
    register_rest_route('ghost/v1', '/announcements/current', array(
        'methods'             => 'GET',
        'callback'            => 'ghost_ann_rest_current',
        'permission_callback' => '__return_true',
    ));
    register_rest_route('ghost/v1', '/announcements', array(
        'methods'             => 'GET',
        'callback'            => 'ghost_ann_rest_list',
        'permission_callback' => '__return_true',
    ));
}
add_action('rest_api_init', 'ghost_ann_register_routes');

// ─────────────────────────── 后台管理页 ───────────────────────────

function ghost_ann_admin_menu() {
    add_menu_page(
        '位置精灵公告',
        '位置精灵公告',
        'manage_options',
        'ghost-announcements',
        'ghost_ann_admin_page',
        'dashicons-megaphone',
        58
    );
}
add_action('admin_menu', 'ghost_ann_admin_menu');

function ghost_ann_handle_post() {
    if (!isset($_POST['ghost_ann_action'])) {
        return;
    }
    if (!current_user_can('manage_options')) {
        wp_die('无权限');
    }
    check_admin_referer('ghost_ann_admin');

    $action = sanitize_text_field($_POST['ghost_ann_action']);
    $list = ghost_ann_get_all();

    if ($action === 'save') {
        $id = isset($_POST['ann_id']) ? (int) $_POST['ann_id'] : 0;
        $item = array(
            'id'         => $id,
            'title'      => isset($_POST['ann_title']) ? wp_unslash($_POST['ann_title']) : '',
            'content'    => isset($_POST['ann_content']) ? wp_unslash($_POST['ann_content']) : '',
            'level'      => isset($_POST['ann_level']) ? sanitize_text_field($_POST['ann_level']) : 'info',
            'audience'   => isset($_POST['ann_audience']) ? sanitize_text_field($_POST['ann_audience']) : 'all',
            'start_date' => isset($_POST['ann_start']) ? sanitize_text_field($_POST['ann_start']) : '',
            'end_date'   => isset($_POST['ann_end']) ? sanitize_text_field($_POST['ann_end']) : '',
            'enabled'    => isset($_POST['ann_enabled']) && $_POST['ann_enabled'] === '1',
        );
        $item = ghost_ann_sanitize($item);

        if ($id > 0) {
            $found = false;
            foreach ($list as $i => $ann) {
                if ((int) $ann['id'] === $id) {
                    $item['id'] = $id;
                    // 编辑保留原 updated_at? 直接刷新即可
                    $list[$i] = $item;
                    $found = true;
                    break;
                }
            }
            if (!$found) {
                $list[] = $item;
            }
        } else {
            // 新增：id 取现有最大值+1
            $max = 0;
            foreach ($list as $ann) {
                if ((int) $ann['id'] > $max) {
                    $max = (int) $ann['id'];
                }
            }
            $item['id'] = $max + 1;
            $list[] = $item;
        }
        ghost_ann_save_all($list);
        add_settings_error('ghost_ann', 'saved', '公告已保存', 'updated');
    }

    if ($action === 'delete') {
        $id = isset($_POST['ann_id']) ? (int) $_POST['ann_id'] : 0;
        $new = array();
        foreach ($list as $ann) {
            if ((int) $ann['id'] !== $id) {
                $new[] = $ann;
            }
        }
        ghost_ann_save_all($new);
        add_settings_error('ghost_ann', 'deleted', '公告已删除', 'updated');
    }

    if ($action === 'toggle') {
        $id = isset($_POST['ann_id']) ? (int) $_POST['ann_id'] : 0;
        foreach ($list as $i => $ann) {
            if ((int) $ann['id'] === $id) {
                $list[$i]['enabled'] = empty($ann['enabled']);
                $list[$i]['updated_at'] = current_time('mysql');
                break;
            }
        }
        ghost_ann_save_all($list);
        add_settings_error('ghost_ann', 'toggled', '已切换启用状态', 'updated');
    }
}
add_action('admin_init', 'ghost_ann_handle_post');

function ghost_ann_admin_page() {
    if (!current_user_can('manage_options')) {
        wp_die('无权限');
    }
    $list = ghost_ann_get_all();
    usort($list, function ($a, $b) {
        return strcmp($b['updated_at'], $a['updated_at']);
    });

    // 编辑态
    $editing = null;
    if (isset($_GET['edit'])) {
        $edit_id = (int) $_GET['edit'];
        foreach ($list as $ann) {
            if ((int) $ann['id'] === $edit_id) {
                $editing = $ann;
                break;
            }
        }
    }

    $levels = array(
        'info'    => 'info（普通·蓝色）',
        'success' => 'success（成功·绿色）',
        'warning' => 'warning（警告·橙色）',
        'error'   => 'error（严重·红色）',
    );
    $audiences = array(
        'all'           => 'all（所有人）',
        'apk_user'      => 'apk_user（APK 安装用户）',
        'free_user'     => 'free_user（免费用户）',
        'paid_user'     => 'paid_user（付费会员）',
        'detected_user' => 'detected_user（已使用模拟者）',
    );

    settings_errors('ghost_ann');
    ?>
    <div class="wrap">
        <h1>位置精灵 · 系统公告</h1>
        <p class="description">
            这里发布的公告通过 <code>/wp-json/ghost/v1/announcements</code> 实时下发到 App：
            「系统公告」菜单展示列表；最新一条同时用于 App 启动弹窗（旧接口 <code>current</code>）。
            受众为 all 的公告所有人可见，其他受众仅对应用户可见。
        </p>

        <h2><?php echo $editing ? '编辑公告 #' . (int) $editing['id'] : '新增公告'; ?></h2>
        <form method="post" action="">
            <?php wp_nonce_field('ghost_ann_admin'); ?>
            <input type="hidden" name="ghost_ann_action" value="save">
            <input type="hidden" name="ann_id" value="<?php echo esc_attr($editing ? (int) $editing['id'] : 0); ?>">

            <table class="form-table">
                <tr>
                    <th>标题</th>
                    <td><input type="text" name="ann_title" class="regular-text" required
                               value="<?php echo esc_attr($editing ? $editing['title'] : ''); ?>"
                               placeholder="如：【公告】服务说明"></td>
                </tr>
                <tr>
                    <th>内容</th>
                    <td><textarea name="ann_content" rows="6" class="large-text" required
                                  placeholder="公告正文，支持换行"><?php echo esc_textarea($editing ? $editing['content'] : ''); ?></textarea>
                        <p class="description">纯文本即可；换行会保留。也允许简单 HTML（b/em/a 等）。</p></td>
                </tr>
                <tr>
                    <th>级别</th>
                    <td><select name="ann_level">
                        <?php foreach ($levels as $k => $v) : ?>
                            <option value="<?php echo esc_attr($k); ?>" <?php selected($editing ? $editing['level'] : 'info', $k); ?>><?php echo esc_html($v); ?></option>
                        <?php endforeach; ?>
                    </select></td>
                </tr>
                <tr>
                    <th>受众</th>
                    <td><select name="ann_audience">
                        <?php foreach ($audiences as $k => $v) : ?>
                            <option value="<?php echo esc_attr($k); ?>" <?php selected($editing ? $editing['audience'] : 'all', $k); ?>><?php echo esc_html($v); ?></option>
                        <?php endforeach; ?>
                    </select></td>
                </tr>
                <tr>
                    <th>有效期</th>
                    <td>
                        <label>开始 <input type="date" name="ann_start" value="<?php echo esc_attr($editing ? $editing['start_date'] : ''); ?>"></label>
                        &nbsp;&nbsp;
                        <label>结束 <input type="date" name="ann_end" value="<?php echo esc_attr($editing ? $editing['end_date'] : ''); ?>"></label>
                        <p class="description">留空 = 立即生效 / 永久有效</p>
                    </td>
                </tr>
                <tr>
                    <th>启用</th>
                    <td><label><input type="checkbox" name="ann_enabled" value="1" <?php checked($editing ? (bool) $editing['enabled'] : true); ?>> 启用后 App 端可见</label></td>
                </tr>
            </table>
            <?php submit_button($editing ? '保存修改' : '发布公告'); ?>
            <?php if ($editing) : ?>
                <a href="<?php echo esc_url(admin_url('admin.php?page=ghost-announcements')); ?>" class="button">取消编辑</a>
            <?php endif; ?>
        </form>

        <h2>已发布公告（<?php echo count($list); ?> 条）</h2>
        <?php if (empty($list)) : ?>
            <p>暂无公告。</p>
        <?php else : ?>
            <table class="widefat striped">
                <thead>
                <tr>
                    <th style="width:50px;">ID</th>
                    <th>标题</th>
                    <th style="width:80px;">级别</th>
                    <th style="width:110px;">受众</th>
                    <th style="width:180px;">有效期</th>
                    <th style="width:90px;">状态</th>
                    <th style="width:170px;">操作</th>
                </tr>
                </thead>
                <tbody>
                <?php foreach ($list as $ann) : ?>
                    <tr>
                        <td><?php echo (int) $ann['id']; ?></td>
                        <td><strong><?php echo esc_html($ann['title']); ?></strong></td>
                        <td><?php echo esc_html($ann['level']); ?></td>
                        <td><?php echo esc_html($ann['audience']); ?></td>
                        <td><?php echo esc_html(($ann['start_date'] ?: '立即') . ' ~ ' . ($ann['end_date'] ?: '永久')); ?></td>
                        <td><?php
                            if (!ghost_ann_is_active($ann)) {
                                echo '<span style="color:#888;">未生效</span>';
                            } elseif ($ann['enabled']) {
                                echo '<span style="color:#00a32a;">● 生效中</span>';
                            } else {
                                echo '<span style="color:#d63638;">已停用</span>';
                            }
                        ?></td>
                        <td>
                            <form method="post" action="" style="display:inline;">
                                <?php wp_nonce_field('ghost_ann_admin'); ?>
                                <input type="hidden" name="ghost_ann_action" value="toggle">
                                <input type="hidden" name="ann_id" value="<?php echo (int) $ann['id']; ?>">
                                <button class="button button-small"><?php echo $ann['enabled'] ? '停用' : '启用'; ?></button>
                            </form>
                            <a class="button button-small"
                               href="<?php echo esc_url(admin_url('admin.php?page=ghost-announcements&edit=' . (int) $ann['id'])); ?>">编辑</a>
                            <form method="post" action="" style="display:inline;"
                                  onsubmit="return confirm('确定删除这条公告？');">
                                <?php wp_nonce_field('ghost_ann_admin'); ?>
                                <input type="hidden" name="ghost_ann_action" value="delete">
                                <input type="hidden" name="ann_id" value="<?php echo (int) $ann['id']; ?>">
                                <button class="button button-small button-link-delete">删除</button>
                            </form>
                        </td>
                    </tr>
                <?php endforeach; ?>
                </tbody>
            </table>
        <?php endif; ?>
    </div>
    <?php
}
