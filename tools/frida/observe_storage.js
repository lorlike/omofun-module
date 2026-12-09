'use strict';

// 观察 GetStorage.gs 的 open/read/write/close 行为
// Frida 17.x API

function ts() {
    var d = new Date();
    return d.toISOString().substr(11, 12);
}

function findExport(name) {
    var p = Module.findGlobalExportByName(name);
    return p;
}

var trackedReadFds = new Set();
var trackedWriteFds = new Set();

function hookOpenAt() {
    var p = findExport('openat');
    if (!p) { console.log('openat not found'); return; }
    Interceptor.attach(p, {
        onEnter: function (args) {
            this.hit = false;
            try {
                var path = args[1].readCString();
                if (path && path.indexOf('GetStorage') !== -1) {
                    this.hit = true;
                    this.path = path;
                    this.flags = args[2].toInt32();
                }
            } catch (e) { }
        },
        onLeave: function (retval) {
            if (this.hit) {
                var fd = retval.toInt32();
                var O_ACCMODE = 3;
                var mode = this.flags & O_ACCMODE;
                console.log('[' + ts() + '] openat("' + this.path + '", flags=0x' + (this.flags >>> 0).toString(16) + ', mode=' + (mode === 0 ? 'RDONLY' : mode === 1 ? 'WRONLY' : 'RDWR') + ') = fd ' + fd);
                if (mode !== 1) trackedReadFds.add(fd);
                if (mode !== 0) trackedWriteFds.add(fd);
            }
        }
    });
}

function dumpBuf(buf, len) {
    var n = Math.min(len, 3000);
    try {
        var s = buf.readUtf8String(n);
        if (s && s.indexOf('\uFFFD') === -1) return s;
        return '<utf8-fail> ' + buf.readByteArray(Math.min(n, 600));
    } catch (e) {
        try {
            return '<bytes> ' + buf.readByteArray(Math.min(n, 600));
        } catch (e2) {
            return '<unreadable> ' + e;
        }
    }
}

function hookIO(name, fdIdx, bufIdx, lenIdx) {
    var p = findExport(name);
    if (!p) { console.log(name + ' not found'); return; }
    Interceptor.attach(p, {
        onEnter: function (args) {
            this.hit = false;
            var fd = args[fdIdx].toInt32();
            if (trackedReadFds.has(fd) || trackedWriteFds.has(fd)) {
                this.hit = true;
                this.fd = fd;
                this.buf = args[bufIdx];
                this.len = args[lenIdx].toInt32();
                this.isWrite = trackedWriteFds.has(fd);
                this.isRead = trackedReadFds.has(fd);
            }
        },
        onLeave: function (retval) {
            if (this.hit) {
                var n = retval.toInt32();
                if (n <= 0) return;
                var tag = this.isWrite ? 'WRITE' : 'READ ';
                console.log('[' + ts() + '] ' + name + ' ' + tag + ' fd=' + this.fd + ' ret=' + n + '/' + this.len);
                console.log('    ' + dumpBuf(this.buf, n));
            }
        }
    });
}

function hookClose() {
    var p = findExport('close');
    if (!p) return;
    Interceptor.attach(p, {
        onEnter: function (args) {
            var fd = args[0].toInt32();
            if (trackedReadFds.delete(fd) || trackedWriteFds.delete(fd)) {
                console.log('[' + ts() + '] close fd=' + fd);
            }
        }
    });
}

hookOpenAt();
hookIO('read', 0, 1, 2);
hookIO('write', 0, 1, 2);
hookIO('pread64', 0, 1, 3);
hookIO('pwrite64', 0, 1, 3);
hookClose();
console.log('[*] GetStorage observer installed');
