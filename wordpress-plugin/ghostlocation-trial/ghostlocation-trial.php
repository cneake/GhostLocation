<?php
/**
 * Plugin Name:       GhostLocation 试用计数管理
 * Plugin URI:        https://github.com/ghostlocation/ghostlocation
 * Description:        为 GhostLocation App 提供「按设备 ANDROID_ID 计数」的免费试用后端。管理员可在 WP 后台查看 / 修改每台设备的试用次数与上限；对外 REST 接口带 HMAC-SHA256 校验，抗卸载重装白嫖。
 * Version:           1.2.0
 * Author:            GhostLocation
 * License:           GPL-2.0+
 * Text Domain:       ghostlocation-trial
 */

if (!defined('ABSPATH')) {
    exit;
}

define('GL_TRIAL_VERSION', '1.2.0');

/**
 * 设备表名（带 WP 前缀）。
 */
function gl_trial_table()
{
    global $wpdb;
    return $wpdb->prefix . 'gl_trials';
}

/* ───────────────── 激活：建表 + 默认选项 ───────────────── */

register_activation_hook(__FILE__, 'gl_trial_activate');
function gl_trial_activate()
{
    global $wpdb;
    $table = gl_trial_table();
    $charset = $wpdb->get_charset_collate();

    $sql = "CREATE TABLE $table (
        id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
        android_id VARCHAR(64) NOT NULL,
        free_used INT NOT NULL DEFAULT 0,
        bonus_used INT NOT NULL DEFAULT 0,
        bonus_given TINYINT(1) NOT NULL DEFAULT 0,
        blocked TINYINT(1) NOT NULL DEFAULT 0,
        blocked_message VARCHAR(255) NULL DEFAULT NULL,
        last_seen DATETIME NULL DEFAULT NULL,
        created_at DATETIME NOT NULL,
        updated_at DATETIME NOT NULL,
        PRIMARY KEY  (id),
        UNIQUE KEY uk_android (android_id)
    ) $charset;";

    require_once ABSPATH . 'wp-admin/includes/upgrade.php';
    dbDelta($sql);

    if (false === get_option('gl_trial_hmac_secret')) {
        update_option('gl_trial_hmac_secret', '7BTFQw3KQ4IXFQoPFZi_nxvlKSVTszo6KxEXFW6-D74iXZYvf34GchIIz3fgptqW');
    }
    if (false === get_option('gl_trial_free_limit')) {
        update_option('gl_trial_free_limit', 5);
    }
    if (false === get_option('gl_trial_bonus_limit')) {
        update_option('gl_trial_bonus_limit', 5);
    }
    if (false === get_option('gl_trial_blocked_message')) {
        update_option('gl_trial_blocked_message', '你因违反使用规则，已被系统禁用。如有疑问请联系客服。');
    }
}

register_uninstall_hook(__FILE__, 'gl_trial_uninstall');
function gl_trial_uninstall()
{
    global $wpdb;
    $wpdb->query('DROP TABLE IF EXISTS ' . gl_trial_table());
    delete_option('gl_trial_hmac_secret');
    delete_option('gl_trial_free_limit');
    delete_option('gl_trial_bonus_limit');
    delete_option('gl_trial_blocked_message');
    delete_option('gl_trial_db_version');
}

/* ───────────────── 升级：已安装的老表补 blocked 列 ───────────────── */
add_action('plugins_loaded', 'gl_trial_maybe_upgrade');
function gl_trial_maybe_upgrade()
{
    $installed = get_option('gl_trial_db_version', '1.0.0');
    if (version_compare($installed, '1.1.0', '<')) {
        global $wpdb;
        $table = gl_trial_table();
        $col = $wpdb->get_results($wpdb->prepare("SHOW COLUMNS FROM $table LIKE %s", 'blocked'));
        if (empty($col)) {
            $wpdb->query("ALTER TABLE $table ADD COLUMN blocked TINYINT(1) NOT NULL DEFAULT 0");
        }
        update_option('gl_trial_db_version', '1.1.0');
    }
    if (version_compare($installed, '1.2.0', '<')) {
        global $wpdb;
        $table = gl_trial_table();
        $col = $wpdb->get_results($wpdb->prepare("SHOW COLUMNS FROM $table LIKE %s", 'blocked_message'));
        if (empty($col)) {
            $wpdb->query("ALTER TABLE $table ADD COLUMN blocked_message VARCHAR(255) NULL DEFAULT NULL");
        }
        update_option('gl_trial_db_version', '1.2.0');
    }
}

/* ───────────────── HMAC 校验（与 Android 客户端算法一致） ─────────────────
 * 客户端签名：HmacSHA256(SECRET, "android_id|op|ts") 的 hex（小写）
 *   - ts 为「秒」级时间戳（System.currentTimeMillis()/1000）
 *   - op 取值：status / consume_free / consume_bonus / grant_bonus / reconcile
 * PHP 的 hash_hmac('sha256', ...) 默认返回小写 hex，与客户端 "%02x" 完全一致。
 */
function gl_trial_verify_sig($android_id, $op, $ts, $sig)
{
    $secret = (string) get_option('gl_trial_hmac_secret', '');
    if ($secret === '' || !is_string($sig)) {
        return false;
    }
    $expected = hash_hmac('sha256', $android_id . '|' . $op . '|' . $ts, $secret);
    if (!function_exists('hash_equals')) {
        return $expected === (string) $sig;
    }
    if (!hash_equals($expected, (string) $sig)) {
        return false;
    }
    $now = time();
    if (abs($now - intval($ts)) > 300) { // 防重放：±300 秒
        return false;
    }
    return true;
}

/* ───────────────── 输入解析（兼容 GET 查询参数 + POST JSON 体） ───────────────── */
function gl_trial_get_input($request)
{
    $params = $request->get_params();
    $raw = file_get_contents('php://input');
    if (is_string($raw) && $raw !== '') {
        $j = json_decode($raw, true);
        if (is_array($j)) {
            $params = array_merge($params, $j);
        }
    }
    return $params;
}

/* ───────────────── 行操作 ───────────────── */
function gl_trial_get_or_create($android_id)
{
    global $wpdb;
    $table = gl_trial_table();
    $row = $wpdb->get_row($wpdb->prepare("SELECT * FROM $table WHERE android_id = %s", $android_id), ARRAY_A);
    if (is_null($row)) {
        $now = current_time('mysql');
        $wpdb->insert(
            $table,
            array(
                'android_id' => $android_id,
                'free_used'  => 0,
                'bonus_used' => 0,
                'bonus_given' => 0,
                'last_seen'  => $now,
                'created_at' => $now,
                'updated_at' => $now,
            ),
            array('%s', '%d', '%d', '%d', '%s', '%s', '%s')
        );
        $row = $wpdb->get_row($wpdb->prepare("SELECT * FROM $table WHERE android_id = %s", $android_id), ARRAY_A);
    }
    return $row;
}

function gl_trial_to_state($row)
{
    $blocked = !empty($row['blocked']);
    $free_used = (int) $row['free_used'];
    $bonus_given = (bool) $row['bonus_given'];
    $blocked_message = '';
    if ($blocked) {
        // 拉黑后对外一律显示额度用尽，App 端据此直接拦截，无需改客户端
        $free_used = (int) get_option('gl_trial_free_limit', 5);
        $bonus_given = false;
        // 优先使用设备级自定义提示，回退到全局默认
        $dev_msg = isset($row['blocked_message']) ? (string) $row['blocked_message'] : '';
        $blocked_message = $dev_msg !== '' ? $dev_msg : (string) get_option('gl_trial_blocked_message', '你因违反使用规则，已被系统禁用。');
    }
    return array(
        'android_id'      => $row['android_id'],
        'free_used'       => $free_used,
        'bonus_used'      => (int) $row['bonus_used'],
        'bonus_given'     => $bonus_given,
        'blocked'         => $blocked,
        'blocked_message' => $blocked_message,
        'free_limit'      => (int) get_option('gl_trial_free_limit', 5),
        'bonus_limit'     => (int) get_option('gl_trial_bonus_limit', 5),
    );
}

/* ───────────────── REST 路由 ───────────────── */
add_action('rest_api_init', 'gl_trial_rest_init');
function gl_trial_rest_init()
{
    register_rest_route('ghostlocation/v1', '/trial', array(
        array(
            'methods'             => WP_REST_Server::READABLE,
            'callback'            => 'gl_trial_handle',
            'permission_callback' => '__return_true',
        ),
        array(
            'methods'             => WP_REST_Server::CREATABLE,
            'callback'            => 'gl_trial_handle',
            'permission_callback' => '__return_true',
        ),
    ));
}

// 允许跨域（非浏览器客户端其实不需要，但保留以便调试 / 网页端调用）
add_filter('rest_pre_serve_request', 'gl_trial_cors', 10, 4);
function gl_trial_cors($served, $result, $request, $server)
{
    if (strpos($request->get_route(), 'ghostlocation/') === 0) {
        header('Access-Control-Allow-Origin: *');
        header('Access-Control-Allow-Methods: GET, POST, OPTIONS');
        header('Access-Control-Allow-Headers: Content-Type, X-Requested-With');
    }
    return $served;
}

function gl_trial_handle($request)
{
    $p = gl_trial_get_input($request);

    $android_id = isset($p['android_id']) ? sanitize_text_field($p['android_id']) : '';
    $ts = isset($p['ts']) ? $p['ts'] : '';
    $sig = isset($p['sig']) ? $p['sig'] : '';
    $op = isset($p['op']) ? sanitize_text_field($p['op']) : 'status';

    if ($android_id === '') {
        return new WP_Error('no_id', 'android_id required', array('status' => 400));
    }

    // GET 用 op=status 校验；POST 用实际 op 校验
    $sig_op = ($request->get_method() === 'GET') ? 'status' : $op;

    if (!gl_trial_verify_sig($android_id, $sig_op, $ts, $sig)) {
        return new WP_Error('bad_sig', 'bad signature', array('status' => 403));
    }

    global $wpdb;
    $table = gl_trial_table();
    $now = current_time('mysql');

    if ($request->get_method() === 'GET') {
        $row = gl_trial_get_or_create($android_id);
        // 顺手刷新 last_seen，便于后台看到活跃设备
        $wpdb->update($table, array('last_seen' => $now), array('android_id' => $android_id), array('%s'), array('%s'));
        return gl_trial_to_state($row);
    }

    // POST
    $allowed = array('consume_free', 'consume_bonus', 'grant_bonus', 'reconcile');
    if (!in_array($op, $allowed, true)) {
        return new WP_Error('bad_op', 'invalid op', array('status' => 400));
    }

    $free_limit = (int) get_option('gl_trial_free_limit', 5);
    $bonus_limit = (int) get_option('gl_trial_bonus_limit', 5);

    $row = gl_trial_get_or_create($android_id);

    // 拉黑设备：拒绝一切消耗 / 奖励 / 对账，不能再白嫖
    if (!empty($row['blocked'])) {
        $dev_msg = isset($row['blocked_message']) ? (string) $row['blocked_message'] : '';
        $msg = $dev_msg !== '' ? $dev_msg : (string) get_option('gl_trial_blocked_message', '你因违反使用规则，已被系统禁用。');
        return new WP_Error('blocked', $msg, array('status' => 403));
    }

    if ($op === 'consume_free') {
        if ((int) $row['free_used'] < $free_limit) {
            $wpdb->update(
                $table,
                array('free_used' => (int) $row['free_used'] + 1, 'updated_at' => $now, 'last_seen' => $now),
                array('android_id' => $android_id),
                array('%d', '%s', '%s'),
                array('%s')
            );
        }
    } elseif ($op === 'consume_bonus') {
        if ((int) $row['bonus_given'] === 1 && (int) $row['bonus_used'] < $bonus_limit) {
            $wpdb->update(
                $table,
                array('bonus_used' => (int) $row['bonus_used'] + 1, 'updated_at' => $now, 'last_seen' => $now),
                array('android_id' => $android_id),
                array('%d', '%s', '%s'),
                array('%s')
            );
        }
    } elseif ($op === 'grant_bonus') {
        if ((int) $row['bonus_given'] === 0) {
            $wpdb->update(
                $table,
                array('bonus_given' => 1, 'updated_at' => $now, 'last_seen' => $now),
                array('android_id' => $android_id),
                array('%d', '%s', '%s'),
                array('%s')
            );
        }
    } elseif ($op === 'reconcile') {
        $fu = max((int) $row['free_used'], (int) ($p['free_used'] ?? 0));
        $bu = max((int) $row['bonus_used'], (int) ($p['bonus_used'] ?? 0));
        $bg = ((int) $row['bonus_given'] === 1 || !empty($p['bonus_given'])) ? 1 : 0;
        $wpdb->update(
            $table,
            array('free_used' => $fu, 'bonus_used' => $bu, 'bonus_given' => $bg, 'updated_at' => $now, 'last_seen' => $now),
            array('android_id' => $android_id),
            array('%d', '%d', '%d', '%s', '%s'),
            array('%s')
        );
    }

    $row = $wpdb->get_row($wpdb->prepare("SELECT * FROM $table WHERE android_id = %s", $android_id), ARRAY_A);
    return gl_trial_to_state($row);
}

/* ───────────────── 后台菜单 ───────────────── */
add_action('admin_menu', 'gl_trial_admin_menu');
function gl_trial_admin_menu()
{
    add_menu_page(
        'GhostLocation 试用管理',
        'GL 试用管理',
        'manage_options',
        'gl-trials',
        'gl_trial_admin_page',
        'dashicons-smartphone',
        30
    );
    add_submenu_page(
        'gl-trials',
        'GL 试用设置',
        '设置',
        'manage_options',
        'gl-trials-settings',
        'gl_trial_settings_page'
    );
}

/* ───────────────── 后台：设备列表 + 编辑 / 删除 ───────────────── */
add_action('admin_post_gl_trial_update', 'gl_trial_admin_update');
function gl_trial_admin_update()
{
    if (!current_user_can('manage_options') || !isset($_POST['gl_nonce']) || !wp_verify_nonce($_POST['gl_nonce'], 'gl_trial_update')) {
        wp_die('权限不足');
    }
    $android_id = sanitize_text_field($_POST['android_id']);
    $free_used = intval($_POST['free_used']);
    $bonus_used = intval($_POST['bonus_used']);
    $bonus_given = isset($_POST['bonus_given']) ? 1 : 0;

    if ($android_id !== '') {
        global $wpdb;
        $wpdb->update(
            gl_trial_table(),
            array('free_used' => $free_used, 'bonus_used' => $bonus_used, 'bonus_given' => $bonus_given, 'updated_at' => current_time('mysql')),
            array('android_id' => $android_id),
            array('%d', '%d', '%d', '%s'),
            array('%s')
        );
    }
    wp_redirect(add_query_arg('updated', '1', admin_url('admin.php?page=gl-trials')));
    exit;
}

add_action('admin_post_gl_trial_delete', 'gl_trial_admin_delete');
function gl_trial_admin_delete()
{
    if (!current_user_can('manage_options') || !isset($_GET['gl_nonce']) || !wp_verify_nonce($_GET['gl_nonce'], 'gl_trial_delete')) {
        wp_die('权限不足');
    }
    $android_id = sanitize_text_field($_GET['android_id']);
    if ($android_id !== '') {
        global $wpdb;
        $wpdb->delete(gl_trial_table(), array('android_id' => $android_id), array('%s'));
    }
    wp_redirect(add_query_arg('deleted', '1', admin_url('admin.php?page=gl-trials')));
    exit;
}

add_action('admin_post_gl_trial_block', 'gl_trial_admin_block');
function gl_trial_admin_block()
{
    if (!current_user_can('manage_options') || !isset($_POST['gl_nonce']) || !wp_verify_nonce($_POST['gl_nonce'], 'gl_trial_block')) {
        wp_die('权限不足');
    }
    $android_id = sanitize_text_field($_POST['android_id']);
    $block = isset($_POST['block']) ? intval($_POST['block']) : 1;
    // 设备级自定义拉黑提示（留空则用设置页的全局提示）
    $msg = isset($_POST['gl_block_msg']) ? sanitize_text_field($_POST['gl_block_msg']) : '';
    if ($android_id !== '') {
        global $wpdb;
        $wpdb->update(
            gl_trial_table(),
            array('blocked' => $block, 'blocked_message' => $msg, 'updated_at' => current_time('mysql')),
            array('android_id' => $android_id),
            array('%d', '%s', '%s'),
            array('%s')
        );
    }
    wp_redirect(add_query_arg('blocked', $block ? '1' : '0', admin_url('admin.php?page=gl-trials')));
    exit;
}

function gl_trial_admin_page()
{
    if (!current_user_can('manage_options')) {
        wp_die('权限不足');
    }
    global $wpdb;
    $table = gl_trial_table();

    $search = isset($_GET['s']) ? sanitize_text_field($_GET['s']) : '';
    $where = '';
    $args = array();
    if ($search !== '') {
        $where = ' WHERE android_id LIKE %s';
        $args = array('%' . $wpdb->esc_like($search) . '%');
    }

    $per_page = 100;
    $paged = isset($_GET['paged']) ? max(1, intval($_GET['paged'])) : 1;
    $offset = ($paged - 1) * $per_page;

    if ($search !== '') {
        $total = $wpdb->get_var($wpdb->prepare("SELECT COUNT(*) FROM $table $where", $args));
        $rows = $wpdb->get_results($wpdb->prepare("SELECT * FROM $table $where ORDER BY updated_at DESC LIMIT %d OFFSET %d", array_merge($args, array($per_page, $offset))), ARRAY_A);
    } else {
        $total = $wpdb->get_var("SELECT COUNT(*) FROM $table");
        $rows = $wpdb->get_results($wpdb->prepare("SELECT * FROM $table ORDER BY updated_at DESC LIMIT %d OFFSET %d", $per_page, $offset), ARRAY_A);
    }

    $endpoint = rest_url('ghostlocation/v1/trial');
    ?>
    <div class="wrap">
        <h1>GhostLocation 试用设备</h1>

        <?php if (isset($_GET['updated'])): ?><div class="notice notice-success is-dismissible"><p>已保存修改。</p></div><?php endif; ?>
        <?php if (isset($_GET['deleted'])): ?><div class="notice notice-warning is-dismissible"><p>已删除该设备记录（用户重装后将恢复为全新额度）。</p></div><?php endif; ?>
        <?php if (isset($_GET['blocked'])): ?><div class="notice notice-warning is-dismissible"><p><?php echo $_GET['blocked'] === '1' ? '已拉黑该设备，其试用请求将被服务端拒绝。' : '已解除拉黑。'; ?></p></div><?php endif; ?>

        <p class="description">App 调用的接口地址：<code><?php echo esc_html($endpoint); ?></code></p>

        <form method="get" action="">
            <input type="hidden" name="page" value="gl-trials" />
            <input type="text" name="s" value="<?php echo esc_attr($search); ?>" placeholder="搜索 android_id" />
            <input type="submit" class="button" value="搜索" />
        </form>
        <br />

        <table class="wp-list-table widefat fixed striped">
            <thead>
                <tr>
                    <th>ANDROID_ID</th>
                    <th>免费已用</th>
                    <th>奖励已用</th>
                    <th>已发奖励</th>
                    <th>拉黑</th>
                    <th>最后活跃</th>
                    <th>更新时间</th>
                    <th>操作</th>
                </tr>
            </thead>
            <tbody>
            <?php if (empty($rows)): ?>
                <tr><td colspan="8">暂无设备记录。</td></tr>
            <?php else: ?>
                <?php foreach ($rows as $r): ?>
                    <tr>
                        <form method="post" action="<?php echo esc_url(admin_url('admin-post.php')); ?>">
                            <td>
                                <code><?php echo esc_html($r['android_id']); ?></code>
                                <input type="hidden" name="action" value="gl_trial_update" />
                                <input type="hidden" name="gl_nonce" value="<?php echo wp_create_nonce('gl_trial_update'); ?>" />
                                <input type="hidden" name="android_id" value="<?php echo esc_attr($r['android_id']); ?>" />
                            </td>
                            <td><input type="number" name="free_used" value="<?php echo (int) $r['free_used']; ?>" min="0" style="width:70px" /></td>
                            <td><input type="number" name="bonus_used" value="<?php echo (int) $r['bonus_used']; ?>" min="0" style="width:70px" /></td>
                            <td><input type="checkbox" name="bonus_given" value="1" <?php checked((int) $r['bonus_given'], 1); ?> /></td>
                            <td>
                                <?php if (!empty($r['blocked'])): ?>
                                    <span style="color:#a00;font-weight:bold;">已拉黑</span><br />
                                    <form method="post" action="<?php echo esc_url(admin_url('admin-post.php')); ?>" style="margin-top:4px;">
                                        <input type="hidden" name="action" value="gl_trial_block" />
                                        <input type="hidden" name="gl_nonce" value="<?php echo wp_create_nonce('gl_trial_block'); ?>" />
                                        <input type="hidden" name="android_id" value="<?php echo esc_attr($r['android_id']); ?>" />
                                        <input type="hidden" name="block" value="1" />
                                        <input type="text" name="gl_block_msg" value="<?php echo esc_attr($r['blocked_message'] ?? ''); ?>" placeholder="本设备专属提示（留空用全局）" style="width:170px;margin-bottom:4px;" />
                                        <input type="submit" class="button" value="更新提示" />
                                    </form>
                                    <form method="post" action="<?php echo esc_url(admin_url('admin-post.php')); ?>" style="margin-top:4px;">
                                        <input type="hidden" name="action" value="gl_trial_block" />
                                        <input type="hidden" name="gl_nonce" value="<?php echo wp_create_nonce('gl_trial_block'); ?>" />
                                        <input type="hidden" name="android_id" value="<?php echo esc_attr($r['android_id']); ?>" />
                                        <input type="hidden" name="block" value="0" />
                                        <input type="submit" class="button" value="解除" />
                                    </form>
                                <?php else: ?>
                                    <form method="post" action="<?php echo esc_url(admin_url('admin-post.php')); ?>">
                                        <input type="hidden" name="action" value="gl_trial_block" />
                                        <input type="hidden" name="gl_nonce" value="<?php echo wp_create_nonce('gl_trial_block'); ?>" />
                                        <input type="hidden" name="android_id" value="<?php echo esc_attr($r['android_id']); ?>" />
                                        <input type="hidden" name="block" value="1" />
                                        <input type="text" name="gl_block_msg" value="" placeholder="可选：本设备专属提示" style="width:170px;margin-bottom:4px;" />
                                        <input type="submit" class="button button-primary" value="拉黑" />
                                    </form>
                                <?php endif; ?>
                            </td>
                            <td><?php echo esc_html($r['last_seen']); ?></td>
                            <td><?php echo esc_html($r['updated_at']); ?></td>
                            <td>
                                <input type="submit" class="button button-primary" value="保存" />
                                <a class="button" href="<?php echo esc_url(wp_nonce_url(admin_url('admin-post.php?action=gl_trial_delete&android_id=' . urlencode($r['android_id'])), 'gl_trial_delete', 'gl_nonce')); ?>">删除</a>
                            </td>
                        </form>
                    </tr>
                <?php endforeach; ?>
            <?php endif; ?>
            </tbody>
        </table>

        <?php
        $pages = ceil($total / $per_page);
        if ($pages > 1):
        ?>
        <div class="tablenav">
            <div class="tablenav-pages">
                <?php for ($i = 1; $i <= $pages; $i++): ?>
                    <a class="button <?php echo $i === $paged ? 'button-primary' : ''; ?>"
                       href="<?php echo esc_url(add_query_arg(array('paged' => $i, 's' => $search), admin_url('admin.php?page=gl-trials'))); ?>"><?php echo $i; ?></a>
                <?php endfor; ?>
            </div>
        </div>
        <?php endif; ?>
    </div>
    <?php
}

/* ───────────────── 后台：设置（密钥 + 上限） ───────────────── */
add_action('admin_post_gl_trial_settings', 'gl_trial_admin_settings_save');
function gl_trial_admin_settings_save()
{
    if (!current_user_can('manage_options') || !isset($_POST['gl_nonce']) || !wp_verify_nonce($_POST['gl_nonce'], 'gl_trial_settings')) {
        wp_die('权限不足');
    }
    if (isset($_POST['gl_regenerate']) && $_POST['gl_regenerate']) {
        update_option('gl_trial_hmac_secret', wp_generate_password(32, false));
    } elseif (isset($_POST['gl_secret'])) {
        update_option('gl_trial_hmac_secret', sanitize_text_field($_POST['gl_secret']));
    }
    update_option('gl_trial_free_limit', intval($_POST['gl_free_limit']));
    update_option('gl_trial_bonus_limit', intval($_POST['gl_bonus_limit']));
    if (isset($_POST['gl_blocked_message'])) {
        update_option('gl_trial_blocked_message', sanitize_textarea_field($_POST['gl_blocked_message']));
    }

    wp_redirect(add_query_arg('saved', '1', admin_url('admin.php?page=gl-trials-settings')));
    exit;
}

function gl_trial_settings_page()
{
    if (!current_user_can('manage_options')) {
        wp_die('权限不足');
    }
    $secret = (string) get_option('gl_trial_hmac_secret', '');
    $fl = intval(get_option('gl_trial_free_limit', 5));
    $bl = intval(get_option('gl_trial_bonus_limit', 5));
    $bm = (string) get_option('gl_trial_blocked_message', '你因违反使用规则，已被系统禁用。如有疑问请联系客服。');
    $endpoint = rest_url('ghostlocation/v1/trial');
    ?>
    <div class="wrap">
        <h1>GL 试用设置</h1>
        <?php if (isset($_GET['saved'])): ?><div class="notice notice-success is-dismissible"><p>设置已保存。</p></div><?php endif; ?>

        <form method="post" action="<?php echo esc_url(admin_url('admin-post.php')); ?>">
            <input type="hidden" name="action" value="gl_trial_settings" />
            <input type="hidden" name="gl_nonce" value="<?php echo wp_create_nonce('gl_trial_settings'); ?>" />

            <table class="form-table">
                <tr>
                    <th scope="row">HMAC 密钥</th>
                    <td>
                        <input type="text" name="gl_secret" class="regular-text" value="<?php echo esc_attr($secret); ?>" />
                        <p class="description">必须与此 App 端 <code>DeviceTrialStore.kt</code> 中的 <code>TRIAL_HMAC_SECRET</code> 完全一致。改了任一边都要同步并重新构建 APK。</p>
                        <label><input type="checkbox" name="gl_regenerate" value="1" /> 重新生成随机密钥（生成后请立刻复制到 App 端）</label>
                    </td>
                </tr>
                <tr>
                    <th scope="row">免费试用上限</th>
                    <td><input type="number" name="gl_free_limit" value="<?php echo $fl; ?>" min="0" /></td>
                </tr>
                <tr>
                    <th scope="row">注册奖励上限</th>
                    <td><input type="number" name="gl_bonus_limit" value="<?php echo $bl; ?>" min="0" /></td>
                </tr>
                <tr>
                    <th scope="row">拉黑提示语</th>
                    <td>
                        <textarea name="gl_blocked_message" rows="3" class="large-text"><?php echo esc_textarea($bm); ?></textarea>
                        <p class="description">设备被拉黑后，App 打开/同步时弹出的提示文案。支持纯文本，留空则使用默认禁用提示。可写如「你因违反使用规则，已被系统禁用」等。</p>
                    </td>
                </tr>
                <tr>
                    <th scope="row">App 接口地址</th>
                    <td><code><?php echo esc_html($endpoint); ?></code></td>
                </tr>
            </table>
            <?php submit_button('保存设置'); ?>
        </form>
    </div>
    <?php
}
