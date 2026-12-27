-- AniBox Windows 本地 mpv：小键盘 KP_DEL 二次确认后彻底删除 NAS 源视频及同目录同前缀字幕。
-- 由 Rust 在启动 mpv 时写入临时目录并通过 --script=<path> 挂载，不修改用户 mpv 配置目录。
local mp = require 'mp'
local utils = require 'mp.utils'

local opts = { context = "" }
local ok_options, options = pcall(require, 'mp.options')
if ok_options then
    options.read_options(opts, 'anibox_delete')
end

local context_path = opts.context
if not context_path or context_path == "" then
    local temp = os.getenv("TEMP") or os.getenv("TMP") or "."
    context_path = temp .. "\\anibox-delete-context.json"
end

local confirm_until = 0

local function show(msg, duration)
    mp.osd_message(msg, duration or 3)
end

local function read_context()
    local f = io.open(context_path, "r")
    if not f then
        return nil
    end
    local data = f:read("*a")
    f:close()
    if not data or data == "" then
        return nil
    end
    local parsed = utils.parse_json(data)
    if type(parsed) ~= "table" then
        return nil
    end
    if type(parsed.guid) ~= "string" or parsed.guid == "" then
        return nil
    end
    return parsed
end

local function run_delete()
    local args = {
        "curl.exe", "-sS", "-m", "30",
        "-X", "POST",
        "http://127.0.0.1:22347/nas-delete",
        "-H", "Content-Type: application/json",
        "--data-binary", "@" .. context_path,
    }
    local res = mp.command_native({
        name = "subprocess",
        args = args,
        playback_only = false,
        capture_stdout = true,
        capture_stderr = true,
    })
    if not res or res.error_string or (res.status and res.status ~= 0) then
        local err = (res and (res.error_string or res.stderr)) or "curl 调用失败"
        show("删除请求失败：" .. tostring(err), 5)
        return
    end
    local parsed = utils.parse_json(res.stdout or "")
    if type(parsed) ~= "table" then
        show("删除失败：AniBox 返回异常", 5)
        return
    end
    if parsed.ok then
        local msg = "已彻底删除 NAS 源视频"
        local subs = parsed.subtitles_deleted
        if type(subs) == "table" and #subs > 0 then
            msg = msg .. "及 " .. tostring(#subs) .. " 个字幕"
        end
        if parsed.file_delete_error and parsed.file_delete_error ~= "" then
            msg = msg .. "（字幕删除失败：" .. tostring(parsed.file_delete_error) .. "）"
        elseif type(parsed.subtitles_failed) == "table" and #parsed.subtitles_failed > 0 then
            msg = msg .. "（部分字幕删除失败）"
        end
        show(msg, 5)
    else
        local err = parsed.error or parsed.message or "未知错误"
        show("删除失败：" .. tostring(err), 5)
    end
end

local function on_key()
    local ctx = read_context()
    if not ctx then
        show("当前不是飞牛 NAS 播放，无法删除", 3)
        return
    end
    local now = os.time()
    if now <= confirm_until then
        confirm_until = 0
        show("正在停止播放并删除 NAS 文件…", 3)
        mp.commandv("stop")
        mp.add_timeout(0.8, run_delete)
    else
        confirm_until = now + 3
        local title = ctx.title or ""
        local label = title ~= "" and ("《" .. title .. "》") or "当前视频"
        show("再次按小键盘 Del 确认彻底删除 " .. label .. " 及同名字幕（3 秒内有效）", 3)
    end
end

mp.add_forced_key_binding("KP_DEL", "anibox-delete-nas", on_key)
