<?php
/**
 * Remote-Relay 中继服务器（单文件 HTTP API）
 * ------------------------------------------------------------
 * 设计目标：在普通 PHP 共享主机（仅支持请求-响应、无常驻进程）上运行。
 * 信令与数据全部走 HTTP，使用文件 + flock 做队列，不依赖数据库或扩展。
 *
 * 角色：
 *   agent      = 被控端，注册后长轮询等待指令，并把结果回传。
 *   controller = 主控端（浏览器），凭 id + 密码发指令、取结果。
 *
 * 安全模型（显式授权，非静默远控）：
 *   - 被控端启动时会生成/显示 id 与密码，操作员需主动把它交给主控端。
 *   - 所有指令/结果必须校验 id + 密码。
 *   - 被控端额外持有随机 token（注册时下发），防止他人冒用被控端身份。
 *   - 生产环境强制 HTTPS。
 */

declare(strict_types=1);

$CONFIG = require __DIR__ . '/config.php';

// ---- 基础响应 ------------------------------------------------------------

header('Content-Type: application/json; charset=utf-8');
header('X-Content-Type-Options: nosniff');
header('Cache-Control: no-store');
// 浏览器主控端可能部署在同源或不同源；这里放开 CORS（无凭证）。
header('Access-Control-Allow-Origin: *');
header('Access-Control-Allow-Methods: GET, POST, OPTIONS');
header('Access-Control-Allow-Headers: Content-Type');
if (($_SERVER['REQUEST_METHOD'] ?? 'GET') === 'OPTIONS') {
    http_response_code(204);
    exit;
}

function respond(array $data, int $code = 200): void
{
    http_response_code($code);
    echo json_encode($data, JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES);
    exit;
}

function fail(string $msg, int $code = 400): void
{
    respond(['ok' => false, 'error' => $msg], $code);
}

// ---- 参数读取 ------------------------------------------------------------

function param(string $key, string $default = ''): string
{
    $v = $_POST[$key] ?? $_GET[$key] ?? $default;
    return is_string($v) ? $v : $default;
}

// ---- HTTPS 校验 ----------------------------------------------------------

if ($CONFIG['require_https']) {
    $https = (!empty($_SERVER['HTTPS']) && $_SERVER['HTTPS'] !== 'off')
        || (($_SERVER['HTTP_X_FORWARDED_PROTO'] ?? '') === 'https');
    if (!$https) {
        // 本机测试时可把 config.php 中 require_https 设为 false。
        fail('HTTPS required', 403);
    }
}

// ---- 存储层 --------------------------------------------------------------

function ensureDataDir(array $CONFIG): string
{
    $dir = $CONFIG['data_dir'];
    if (!is_dir($dir) && !@mkdir($dir, 0700, true) && !is_dir($dir)) {
        fail('server storage not writable', 500);
    }
    return $dir;
}

function sessionDir(string $id, array $CONFIG): string
{
    // 用 id 的哈希做目录名，避免路径穿越与特殊字符。
    return ensureDataDir($CONFIG) . '/' . substr(hash('sha256', $id), 0, 32);
}

/**
 * 对某个会话加锁执行回调，保证元信息与队列的读-改-写原子性。
 */
function withLock(string $id, array $CONFIG, callable $fn)
{
    $dir = sessionDir($id, $CONFIG);
    if (!is_dir($dir) && !@mkdir($dir, 0700, true) && !is_dir($dir)) {
        fail('session storage error', 500);
    }
    $lock = fopen($dir . '/.lock', 'c');
    if (!$lock || !flock($lock, LOCK_EX)) {
        fail('busy', 503);
    }
    try {
        return $fn($dir);
    } finally {
        flock($lock, LOCK_UN);
        fclose($lock);
    }
}

function readJson(string $path, $default)
{
    if (!file_exists($path)) {
        return $default;
    }
    $raw = @file_get_contents($path);
    if ($raw === false) {
        return $default;
    }
    $data = json_decode($raw, true);
    return is_array($data) ? $data : $default;
}

function writeJson(string $path, array $data): void
{
    $tmp = $path . '.tmp.' . bin2hex(random_bytes(4));
    file_put_contents($tmp, json_encode($data, JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES), LOCK_EX);
    @rename($tmp, $path);
}

function validId(string $id): bool
{
    return $id !== '' && strlen($id) <= 64 && preg_match('/^[A-Za-z0-9_-]+$/', $id) === 1;
}

function loadMeta(string $dir): array
{
    return readJson($dir . '/meta.json', []);
}

function saveMeta(string $dir, array $meta): void
{
    writeJson($dir . '/meta.json', $meta);
}

function isOnline(array $meta, array $CONFIG): bool
{
    $seen = (int)($meta['last_seen'] ?? 0);
    return $seen > 0 && (time() - $seen) <= $CONFIG['session_ttl'];
}

/** 校验主控端身份：id + 密码。 */
function verifyController(string $id, string $password, array $CONFIG): array
{
    if (!validId($id)) {
        fail('invalid id', 400);
    }
    return withLock($id, $CONFIG, function (string $dir) use ($password) {
        $meta = loadMeta($dir);
        if (!$meta || empty($meta['password_hash'])) {
            fail('not registered', 404);
        }
        if (!password_verify($password, $meta['password_hash'])) {
            fail('bad password', 403);
        }
        return $meta;
    });
}

/** 校验被控端身份：id + 密码 + token。 */
function verifyAgent(string $id, string $password, string $token, array $CONFIG): array
{
    if (!validId($id)) {
        fail('invalid id', 400);
    }
    return withLock($id, $CONFIG, function (string $dir) use ($password, $token, $CONFIG) {
        $meta = loadMeta($dir);
        if (!$meta || empty($meta['password_hash'])) {
            fail('not registered', 404);
        }
        if (!password_verify($password, $meta['password_hash'])) {
            fail('bad password', 403);
        }
        if (!hash_equals((string)($meta['token'] ?? ''), $token)) {
            fail('bad token', 403);
        }
        $meta['last_seen'] = time();
        saveMeta($dir, $meta);
        return $meta;
    });
}

function payloadSize(string $s): int
{
    return strlen($s);
}

// ---- 路由 ----------------------------------------------------------------

$action = param('action');

switch ($action) {
    // 被控端注册（或以相同 id+密码重新注册，刷新 token）。
    case 'register': {
        $id = param('id');
        $password = param('password');
        $version = param('version', 'unknown');
        $os = param('os', 'unknown');
        if (!validId($id)) {
            fail('invalid id (letters, digits, _ and - only, <=64)', 400);
        }
        if (strlen($password) < 6) {
            fail('password too short (min 6)', 400);
        }
        $token = bin2hex(random_bytes(24));
        withLock($id, $CONFIG, function (string $dir) use ($id, $password, $version, $os, $token) {
            $meta = loadMeta($dir);
            // 重新注册必须提供原密码，防止他人抢占 id。
            if ($meta && !empty($meta['password_hash']) && !password_verify($password, $meta['password_hash'])) {
                fail('id taken', 409);
            }
            $meta = [
                'id' => $id,
                'password_hash' => password_hash($password, PASSWORD_DEFAULT),
                'token' => $token,
                'version' => $version,
                'os' => $os,
                'created' => $meta['created'] ?? time(),
                'last_seen' => time(),
                'cmd_seq' => $meta['cmd_seq'] ?? 0,
                'res_seq' => $meta['res_seq'] ?? 0,
            ];
            saveMeta($dir, $meta);
            writeJson($dir . '/cmd.json', []);
            writeJson($dir . '/res.json', []);
        });
        respond(['ok' => true, 'token' => $token, 'id' => $id]);
    }

    // 被控端心跳：续约在线状态。
    case 'heartbeat': {
        $id = param('id');
        $password = param('password');
        $token = param('token');
        verifyAgent($id, $password, $token, $CONFIG);
        respond(['ok' => true, 'server_time' => time()]);
    }

    // 被控端长轮询：等待一条新指令（seq > after_seq）。
    case 'poll': {
        $id = param('id');
        $password = param('password');
        $token = param('token');
        $after = (int)param('after_seq', '0');
        verifyAgent($id, $password, $token, $CONFIG);

        $deadline = microtime(true) + $CONFIG['poll_timeout'];
        while (true) {
            $found = withLock($id, $CONFIG, function (string $dir) use ($after) {
                $meta = loadMeta($dir);
                $meta['last_seen'] = time();
                saveMeta($dir, $meta);
                $cmds = readJson($dir . '/cmd.json', []);
                foreach ($cmds as $c) {
                    if ((int)($c['seq'] ?? 0) > $after) {
                        return $c;
                    }
                }
                return null;
            });
            if ($found !== null) {
                respond(['ok' => true, 'command' => $found]);
            }
            if (microtime(true) >= $deadline) {
                respond(['ok' => true, 'command' => null]);
            }
            usleep($CONFIG['poll_sleep_us']);
        }
    }

    // 主控端下发指令。
    case 'command': {
        $id = param('id');
        $password = param('password');
        $type = param('type');
        $payload = param('payload', '');
        if ($type === '' || strlen($type) > 64) {
            fail('invalid type', 400);
        }
        if (payloadSize($payload) > $CONFIG['max_payload']) {
            fail('payload too large', 413);
        }
        verifyController($id, $password, $CONFIG);
        $seq = withLock($id, $CONFIG, function (string $dir) use ($type, $payload) {
            $meta = loadMeta($dir);
            $seq = (int)($meta['cmd_seq'] ?? 0) + 1;
            $meta['cmd_seq'] = $seq;
            saveMeta($dir, $meta);
            $cmds = readJson($dir . '/cmd.json', []);
            $cmds[] = ['seq' => $seq, 'type' => $type, 'payload' => $payload, 'ts' => time()];
            if (count($cmds) > $CONFIG['max_queue']) {
                $cmds = array_slice($cmds, -$CONFIG['max_queue']);
            }
            writeJson($dir . '/cmd.json', $cmds);
            return $seq;
        });
        respond(['ok' => true, 'seq' => $seq]);
    }

    // 被控端回传结果（屏幕帧、文件数据、命令输出等）。
    case 'result': {
        $id = param('id');
        $password = param('password');
        $token = param('token');
        $type = param('type');
        $payload = param('payload', '');
        if ($type === '' || strlen($type) > 64) {
            fail('invalid type', 400);
        }
        if (payloadSize($payload) > $CONFIG['max_payload']) {
            fail('payload too large', 413);
        }
        verifyAgent($id, $password, $token, $CONFIG);
        $seq = withLock($id, $CONFIG, function (string $dir) use ($type, $payload) {
            $meta = loadMeta($dir);
            $seq = (int)($meta['res_seq'] ?? 0) + 1;
            $meta['res_seq'] = $seq;
            saveMeta($dir, $meta);
            $res = readJson($dir . '/res.json', []);
            $res[] = ['seq' => $seq, 'type' => $type, 'payload' => $payload, 'ts' => time()];
            if (count($res) > $CONFIG['max_queue']) {
                $res = array_slice($res, -$CONFIG['max_queue']);
            }
            writeJson($dir . '/res.json', $res);
            return $seq;
        });
        respond(['ok' => true, 'seq' => $seq]);
    }

    // 主控端拉取结果（seq > after_seq）。
    case 'fetch': {
        $id = param('id');
        $password = param('password');
        $after = (int)param('after_seq', '0');
        verifyController($id, $password, $CONFIG);
        $items = withLock($id, $CONFIG, function (string $dir) use ($after, $CONFIG) {
            $res = readJson($dir . '/res.json', []);
            $out = [];
            foreach ($res as $r) {
                if ((int)($r['seq'] ?? 0) > $after) {
                    $out[] = $r;
                }
            }
            if (count($out) > $CONFIG['max_queue']) {
                $out = array_slice($out, -$CONFIG['max_queue']);
            }
            return $out;
        });
        respond(['ok' => true, 'items' => $items]);
    }

    // 查询在线状态。
    case 'status': {
        $id = param('id');
        $password = param('password');
        verifyController($id, $password, $CONFIG);
        $meta = withLock($id, $CONFIG, function (string $dir) {
            return loadMeta($dir);
        });
        respond([
            'ok' => true,
            'online' => isOnline($meta, $CONFIG),
            'last_seen' => (int)($meta['last_seen'] ?? 0),
            'os' => $meta['os'] ?? 'unknown',
            'version' => $meta['version'] ?? 'unknown',
        ]);
    }

    // 被控端主动下线，清除会话。
    case 'unregister': {
        $id = param('id');
        $password = param('password');
        $token = param('token');
        verifyAgent($id, $password, $token, $CONFIG);
        withLock($id, $CONFIG, function (string $dir) {
            foreach (['meta.json', 'cmd.json', 'res.json'] as $f) {
                @unlink($dir . '/' . $f);
            }
        });
        respond(['ok' => true]);
    }

    default:
        fail('unknown action', 404);
}
