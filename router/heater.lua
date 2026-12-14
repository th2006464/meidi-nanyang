#!/usr/bin/lua
local socket = require "socket"
local bit = require "bit"
local json = require "cjson.safe"

local function require_value(value, message)
    if not value then error(message or "request failed", 0) end
    return value
end

local function hex(raw)
    return (raw:gsub(".", function(c) return ("%02x"):format(c:byte()) end))
end

local function unhex(value, length)
    require_value(type(value) == "string" and #value == 2 * length
        and value:match("^%x+$"), "invalid credential")
    return (value:gsub("..", function(c) return string.char(tonumber(c, 16)) end))
end

local aes_key = "6a92ef406bad2f0359baad994171ea6d"
local salt = "xhdiwjnchekd4d512chdjx5d8e4c394D2D7S"
local probe = unhex("5a5a011148009200" .. string.rep("00", 32)
    .. "7f75bd6b3e4f8b762e849c6e578d6590036e9d4342a50f1f569eb8ec918e92e5", 72)
local zero_iv = string.rep("0", 32)
local temp_dir

local function read_file(path)
    local f = require_value(io.open(path, "rb"), "cannot open file")
    local contents = f:read("*a")
    f:close()
    return contents
end

local function crypto(command, input)
    local f = require_value(io.open(temp_dir .. "/in", "wb"))
    f:write(input)
    f:close()
    require_value(os.execute("/usr/bin/openssl " .. command .. " <" .. temp_dir
        .. "/in >" .. temp_dir .. "/out 2>/dev/null") == 0, "crypto failed")
    return read_file(temp_dir .. "/out")
end

local function digest(algorithm, raw)
    return crypto("dgst -" .. algorithm .. " -binary", raw)
end

local function aes(mode, direction, key, raw)
    local flags = mode == "cbc" and " -iv " .. zero_iv .. " -nopad" or ""
    return crypto("enc -aes-" .. (#key * 4) .. "-" .. mode .. " -" .. direction
        .. " -K " .. key .. flags, raw)
end

local function bytes(...)
    return string.char(...)
end

local function be16(value)
    return bytes(math.floor(value / 256), value % 256)
end

local function read_le(raw, position, count)
    local value = 0
    for i = position + count - 1, position, -1 do
        value = value * 256 + raw:byte(i)
    end
    return value
end

local function same(a, b)
    if type(a) ~= "string" or type(b) ~= "string" or #a ~= #b then return false end
    local sum = 0
    for i = 1, #a do sum = bit.bor(sum, bit.bxor(a:byte(i), b:byte(i))) end
    return sum == 0
end

local function discover(host)
    local udp = require_value(socket.udp())
    udp:settimeout(3)
    udp:sendto(probe, host, 6445)
    udp:sendto(probe, host, 20086)
    local reply, ip = udp:receivefrom(512)
    udp:close()
    require_value(ip == host and reply and #reply >= 104
        and reply:sub(1, 2) == "\131\112" and reply:sub(9, 10) == "ZZ", "device not found")
    local packet = reply:sub(9, -17)
    local info = aes("ecb", "d", aes_key, packet:sub(41, -17))
    require_value(#info >= 41, "invalid discovery reply")
    local ssid_length = info:byte(41)
    require_value(#info >= 59 + ssid_length and info:sub(42, 50) == "midea_e3_"
        and info:sub(18, 25) == "5110170G"
        and read_le(info, 58 + ssid_length, 2) == 166, "unsupported heater")
    local port = read_le(info, 5, 4)
    require_value(port >= 1 and port <= 65535, "invalid device port")
    return packet:sub(21, 26) .. "\0\0", port
end

local function message(version, kind, body)
    local packet = bytes(10 + #body, 227, 0, 0, 0, 0, 0, version, kind) .. body
    local sum = 0
    for i = 1, #packet do sum = sum + packet:byte(i) end
    return bytes(170) .. packet .. bytes((-sum) % 256)
end

local function packet(id, content)
    local encrypted = aes("ecb", "e", aes_key, content)
    local now = os.date("!*t")
    local stamp = bytes(0, now.sec, now.min, now.hour, now.day, now.month,
        now.year % 100, math.floor(now.year / 100))
    local length = 56 + #encrypted
    local payload = "ZZ\1\17" .. bytes(length % 256, math.floor(length / 256), 32, 0)
        .. string.rep("\0", 4) .. stamp .. id .. string.rep("\0", 12) .. encrypted
    return payload .. digest("md5", payload .. salt)
end

local function connect(tcp, id, token, key)
    local seq, session_key = 0, nil
    local function send(kind, payload)
        local padding = kind == 6 and ((16 - (#payload + 2) % 16) % 16) or 0
        local size = #payload + padding + (kind == 6 and 32 or 0)
        local header = "\131\112" .. be16(size) .. bytes(32, 16 * padding + kind)
        local plain = be16(seq) .. payload
        seq = (seq + 1) % 4095
        if kind == 6 then
            if padding > 0 then
                local random = require_value(io.open("/dev/urandom", "rb"))
                plain = plain .. random:read(padding)
                random:close()
            end
            plain = aes("cbc", "e", session_key, plain) .. digest("sha256", header .. plain)
        end
        require_value(tcp:send(header .. plain), "TCP send failed")
    end

    local function receive(kind, deadline)
        local function exact(length)
            local left = deadline - socket.gettime()
            require_value(left > 0, "TCP timeout")
            tcp:settimeout(left)
            return require_value(tcp:receive(length), "TCP receive failed")
        end
        local header = exact(6)
        local size = 256 * header:byte(3) + header:byte(4)
        require_value(header:sub(1, 2) == "\131\112" and header:byte(5) == 32
            and header:byte(6) % 16 == kind and size <= 4096, "invalid TCP frame")
        local payload = exact(size + 2)
        if kind == 1 then return payload:sub(3) end
        local padding = math.floor(header:byte(6) / 16)
        local ciphertext = payload:sub(1, -33)
        require_value(#ciphertext >= 16 and #ciphertext % 16 == 0
            and #ciphertext >= padding + 2, "invalid frame size")
        local plain = aes("cbc", "d", session_key, ciphertext)
        require_value(same(payload:sub(-32), digest("sha256", header .. plain)), "invalid frame signature")
        return plain:sub(3, #plain - padding)
    end

    send(0, token)
    local auth = receive(1, socket.gettime() + 4)
    require_value(#auth == 64, "invalid handshake")
    local material = aes("cbc", "d", hex(key), auth:sub(1, 32))
    require_value(same(auth:sub(33), digest("sha256", material)), "invalid device credentials")
    local parts = {}
    for i = 1, 32 do parts[i] = bytes(bit.bxor(material:byte(i), key:byte(i))) end
    session_key, seq = hex(table.concat(parts)), 0

    local function send_command(version, kind, body)
        send(6, packet(id, message(version, kind, body)))
    end
    local function read_command(kind, body)
        local deadline = socket.gettime() + 4
        while true do
            local wrapped = receive(3, deadline)
            local prefix = wrapped:sub(3, 4)
            if #wrapped >= 72 and wrapped:sub(1, 2) == "ZZ"
                    and prefix ~= "\1\16" and prefix ~= "\1\0" then
                local raw = aes("ecb", "d", aes_key, wrapped:sub(41, -17))
                if #raw >= 12 and raw:byte(1) == 170 and raw:byte(3) == 227
                        and raw:byte(10) == kind and (not body or raw:byte(11) == body) then
                    return raw
                end
            end
        end
    end
    send_command(0, 160, string.rep("\0", 19))
    local version = read_command(160):byte(9)
    local function query()
        send_command(version, 3, "\1\1")
        local answer = read_command(3, 1)
        require_value(#answer >= 18, "incomplete temperature reply")
        return answer:byte(17)
    end
    return query, function(target)
        send_command(version, 2, bytes(20, 8, target) .. string.rep("\0", 17))
    end
end

local function run(profile, target)
    require_value(type(profile.host) == "string" and profile.host:match("^192%.168%.8%.%d+$"),
        "invalid local device address")
    local tmp = require_value(io.popen("umask 077; mktemp -d /tmp/meidi-XXXXXX"))
    temp_dir = tmp:read("*l")
    tmp:close()
    require_value(temp_dir and temp_dir:match("^/tmp/meidi%-%w+$"), "temporary storage failed")
    local id, port = discover(profile.host)
    local tcp = require_value(socket.tcp())
    tcp:settimeout(4)
    require_value(tcp:connect(profile.host, port), "TCP connection failed")
    local query, set = connect(tcp, id, unhex(profile.token, 64), unhex(profile.key, 32))
    local current = query()
    if target and current ~= target then
        set(target)
        require_value(query() == target, "target was not confirmed")
    end
    tcp:close()
    return current
end

local is_http = os.getenv("REQUEST_METHOD") ~= nil
local function dispatch()
    local profile_path = is_http and "/etc/meidi-nanyang/profile.json" or arg[1]
    local profile = require_value(json.decode(read_file(profile_path)), "invalid profile")
    if not is_http then
        return run(profile)
    end
    require_value(os.getenv("REQUEST_METHOD") == "POST", "POST required")
    local peer = os.getenv("REMOTE_ADDR") or ""
    require_value(peer:match("^192%.168%.8%.%d+$"), "LAN only")
    require_value(same(os.getenv("HTTP_AUTHORIZATION"), "Bearer " .. profile.http_key), "unauthorized")
    local query_string = os.getenv("QUERY_STRING")
    if query_string == "verify=1" then return run(profile) end
    require_value(query_string == "temperature=38" or query_string == "temperature=40"
        or query_string == "temperature=43" or query_string == "temperature=44"
        or query_string == "temperature=46",
        "invalid preset")
    return run(profile, tonumber(query_string:sub(-2)))
end

local ok, result = pcall(dispatch)
if temp_dir then
    os.remove(temp_dir .. "/in")
    os.remove(temp_dir .. "/out")
    os.remove(temp_dir)
end
if is_http then
    print("Content-Type: text/plain; charset=utf-8\r\nCache-Control: no-store\r\n\r\n"
        .. (ok and "成功" or "失败"))
elseif ok then
    print("Read-only verified: target=" .. result .. " C")
else
    io.stderr:write(tostring(result) .. "\n")
    os.exit(1)
end
