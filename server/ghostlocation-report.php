<?php
/**
 * GhostLocation 举报收集 + 管理端（单文件）
 *
 * 收集：POST  JSON {target, reason, desc, device_id, app_version}
 *          -> 追加写入 ghostlocation_reports.jsonl（每行一条 JSON）
 * 管理端：GET ?key=ADMIN_KEY  -> 输出 HTML 表格，供管理员查看全部举报
 *
 * 存储：服务器本地文件（JSONL），不依赖数据库，部署零依赖。
 */

define('ADMIN_KEY', 'qiPS5LKPaj7q2mPyH5F85bN6');
$dataFile = __DIR__ . '/ghostlocation_reports.jsonl';

// CORS（App 端 HttpURLConnection 同源策略一般不影响，但加上更稳妥）
header('Access-Control-Allow-Origin: *');
header('Access-Control-Allow-Methods: POST, GET, OPTIONS');
header('Access-Control-Allow-Headers: Content-Type');

if ($_SERVER['REQUEST_METHOD'] === 'OPTIONS') {
    http_response_code(204);
    exit;
}

/**
 * 管理端：查看举报列表
 */
if ($_SERVER['REQUEST_METHOD'] === 'GET') {
    if (($key = $_GET['key'] ?? '') !== ADMIN_KEY) {
        http_response_code(403);
        header('Content-Type: application/json; charset=utf-8');
        echo json_encode(['ok' => false, 'msg' => 'forbidden']);
        exit;
    }

    $rows = [];
    if (file_exists($dataFile)) {
        $lines = file($dataFile, FILE_IGNORE_NEW_LINES | FILE_SKIP_EMPTY_LINES);
        foreach ($lines as $line) {
            $dec = json_decode($line, true);
            if (is_array($dec)) {
                $rows[] = $dec;
            }
        }
    }
    $rows = array_reverse($rows); // 最新在前

    header('Content-Type: text/html; charset=utf-8');
    echo "<!doctype html><html lang=\"zh\"><head><meta charset=\"utf-8\">";
    echo "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">";
    echo "<title>位置举报管理</title>";
    echo "<style>
        body{font-family:-apple-system,system-ui,'Segoe UI',sans-serif;background:#0d0d1a;color:#e0e0ff;padding:20px;margin:0}
        h1{color:#00f0ff;font-size:20px;margin:0 0 4px}
        .sub{color:#8888aa;font-size:13px;margin-bottom:16px}
        table{width:100%;border-collapse:collapse;font-size:13px}
        th,td{border:1px solid #2a2a50;padding:8px 10px;text-align:left;vertical-align:top;line-height:1.5}
        th{background:#1e1e3a;color:#00f0ff;position:sticky;top:0}
        tr:nth-child(even){background:#141428}
        .reason{color:#ff4466;font-weight:700}
        .meta{color:#8888aa;font-size:12px;white-space:nowrap}
        .target{color:#00f0ff}
        .empty{color:#8888aa;padding:40px;text-align:center}
    </style></head><body>";
    echo "<h1>位置举报管理</h1>";
    echo "<div class=\"sub\">共 " . count($rows) . " 条 · 最新在前</div>";

    if (empty($rows)) {
        echo "<div class=\"empty\">暂无举报</div>";
    } else {
        echo "<table><thead><tr>
            <th>#</th><th>时间</th><th>设备</th><th>版本</th>
            <th>被举报位置</th><th>原因</th><th>说明</th><th>来源IP</th>
        </tr></thead><tbody>";
        foreach ($rows as $i => $r) {
            $time  = isset($r['created_at']) ? date('Y-m-d H:i:s', intval($r['created_at'])) : '-';
            $dev   = htmlspecialchars(strval($r['device_id'] ?? ''), ENT_QUOTES, 'UTF-8');
            $ver   = htmlspecialchars(strval($r['app_version'] ?? ''), ENT_QUOTES, 'UTF-8');
            $target= htmlspecialchars(strval($r['target'] ?? ''), ENT_QUOTES, 'UTF-8');
            $reason= htmlspecialchars(strval($r['reason'] ?? ''), ENT_QUOTES, 'UTF-8');
            $desc  = nl2br(htmlspecialchars(strval($r['desc'] ?? ''), ENT_QUOTES, 'UTF-8'));
            $ip    = htmlspecialchars(strval($r['ip'] ?? ''), ENT_QUOTES, 'UTF-8');
            echo "<tr>
                <td class=\"meta\">" . ($i + 1) . "</td>
                <td class=\"meta\">$time</td>
                <td class=\"meta\">$dev</td>
                <td class=\"meta\">$ver</td>
                <td class=\"target\">$target</td>
                <td class=\"reason\">$reason</td>
                <td>$desc</td>
                <td class=\"meta\">$ip</td>
            </tr>";
        }
        echo "</tbody></table>";
    }
    echo "</body></html>";
    exit;
}

/**
 * 收集端：接收举报并写入 JSONL
 */
if ($_SERVER['REQUEST_METHOD'] === 'POST') {
    header('Content-Type: application/json; charset=utf-8');
    $raw = file_get_contents('php://input');
    $data = json_decode($raw, true);
    if (!is_array($data)) {
        http_response_code(400);
        echo json_encode(['ok' => false, 'msg' => 'bad json']);
        exit;
    }

    $row = [
        'created_at'  => time(),
        'device_id'   => mb_substr(strval($data['device_id'] ?? ''), 0, 64),
        'app_version' => mb_substr(strval($data['app_version'] ?? ''), 0, 32),
        'target'      => mb_substr(strval($data['target'] ?? ''), 0, 512),
        'reason'      => mb_substr(strval($data['reason'] ?? ''), 0, 32),
        'desc'        => mb_substr(strval($data['desc'] ?? ''), 0, 1024),
        'ip'          => $_SERVER['REMOTE_ADDR'] ?? '',
    ];

    // 加锁追加，避免并发写入损坏文件
    $fp = fopen($dataFile, 'a');
    if ($fp === false) {
        http_response_code(500);
        echo json_encode(['ok' => false, 'msg' => 'write failed']);
        exit;
    }
    flock($fp, LOCK_EX);
    fwrite($fp, json_encode($row, JSON_UNESCAPED_UNICODE) . "\n");
    flock($fp, LOCK_UN);
    fclose($fp);

    echo json_encode(['ok' => true, 'msg' => 'received']);
    exit;
}

http_response_code(405);
header('Content-Type: application/json; charset=utf-8');
echo json_encode(['ok' => false, 'msg' => 'method not allowed']);
