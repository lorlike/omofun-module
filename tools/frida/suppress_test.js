'use strict';

// 验证：拦截对 GetStorage.gs 的写入，把弹窗触发相关键改为压制值。
//  - episode_counter_watched_count.N  -> 0           (观看计数清零，永不达阈值)
//  - episode_counter_last_prompt.N    -> 保持/更新为当前时间戳 (假装刚弹过)
//  - episode_counter_prompt_presentation_count.N -> 大数 (达到展示上限)

function ts() {
    var d = new Date();
    return d.toISOString().substr(11, 12);
}

var tracked = new Map(); // fd -> path

function hookOpenAt() {
    var p = Module.findGlobalExportByName('openat');
    Interceptor.attach(p, {
        onEnter: function (args) {
            this.hit = false;
            try {
                var path = args[1].readCString();
                if (path && path.indexOf('GetStorage') !== -1) {
                    this.hit = true;
                    this.path = path;
                }
            } catch (e) { }
        },
        onLeave: function (retval) {
            if (this.hit) {
                var fd = retval.toInt32();
                tracked.set(fd, this.path);
                console.log('[' + ts() + '] open GetStorage fd=' + fd + ' ' + this.path);
            }
        }
    });
}

function isGsPath(fd) {
    var p = tracked.get(fd);
    return p && p.indexOf('.gs') !== -1;
}

function rewrite(obj) {
    var changed = [];
    var now = Date.now();

    for (var k in obj) {
        var v = obj[k];
        if (k.indexOf('episode_counter_watched_count') === 0) {
            if (v !== 0) { obj[k] = 0; changed.push(k + '->0'); }
        } else if (k.indexOf('episode_counter_prompt_presentation_count') === 0) {
            if (typeof v === 'number' && v < 1000) { obj[k] = 1000; changed.push(k + '->max'); }
        } else if (k.indexOf('episode_counter_last_prompt') === 0) {
            if (typeof v === 'number' && now - v < 86400000) { obj[k] = now; changed.push(k + '->now'); }
        }
    }
    return changed.length ? changed : null;
}

function hookWrite() {
    var p = Module.findGlobalExportByName('write');
    Interceptor.attach(p, {
        onEnter: function (args) {
            this.hit = false;
            var fd = args[0].toInt32();
            if (!isGsPath(fd)) return;
            var n = args[2].toInt32();
            if (n <= 2) return;
            var buf = args[1];
            var jsonStr;
            try { jsonStr = buf.readUtf8String(n); } catch (e) { return; }
            var obj;
            try { obj = JSON.parse(jsonStr); } catch (e) { return; }
            var changed = rewrite(obj);
            if (!changed) return;

            var newStr = JSON.stringify(obj);
            // UTF-16 JS string -> UTF-8 bytes: 逐字符编码，避免 escape/decode 技巧在含特殊字符时抛错
            var utf8Units = [];
            for (var i = 0; i < newStr.length; i++) {
                var c = newStr.charCodeAt(i);
                if (c < 0x80) utf8Units.push(c);
                else if (c < 0x800) { utf8Units.push(0xC0 | (c >> 6), 0x80 | (c & 63)); }
                else if (c >= 0xD800 && c <= 0xDBFF) {
                    // surrogate pair
                    var c2 = newStr.charCodeAt(++i);
                    var cp = 0x10000 + ((c - 0xD800) << 10) + (c2 - 0xDC00);
                    utf8Units.push(0xF0 | (cp >> 18), 0x80 | ((cp >> 12) & 63), 0x80 | ((cp >> 6) & 63), 0x80 | (cp & 63));
                } else { utf8Units.push(0xE0 | (c >> 12), 0x80 | ((c >> 6) & 63), 0x80 | (c & 63)); }
            }
            if (utf8Units.length > n) {
                console.log('[' + ts() + '] SKIP: new size ' + utf8.length + ' > buf ' + n);
                return;
            }
            for (var i = 0; i < utf8Units.length; i++) {
                buf.add(i).writeU8(utf8Units[i]);
            }
            // 尾部补空格（JSON.parse 会忽略尾部空白）
            for (var j = utf8Units.length; j < n; j++) {
                buf.add(j).writeU8(0x20);
            }
            console.log('[' + ts() + '] PATCHED write fd=' + fd + ': ' + changed.join(', ') + ' (size ' + utf8Units.length + ' <= ' + n + ')');
        }
    });
}

hookOpenAt();
hookWrite();
console.log('[*] suppress hooked, watching GetStorage.gs writes');
