package com.ebook.source.sandbox

/**
 * [SOURCE] 随每个 QuickJS 上下文加载，注册宿主能力。[BOOTSTRAP] 在用户脚本前装入当前绑定。
 * 对象方法每次重新安装，缺少的绑定保留为 undefined。
 */
internal object QuickJsPrelude {

    /** 每次执行前置的一行；`__bindings` 由桥接层在求值前挂到 globalThis */
    const val BOOTSTRAP: String = "__bind(__bindings);"

    val SOURCE: String = """
        var __call = function (api, argList) {
          var reply = __host_call(api, JSON.stringify(argList));
          if (!reply || reply.ok !== true) {
            throw new Error(reply && reply.error ? reply.error : (api + ' 调用失败'));
          }
          return reply.data;
        };

        // 缺失值和 null 都要保留脚本的 typeof 判空语义。
        var __bind = function (b) {
          var names = ['result', 'baseUrl', 'src', 'key', 'page', 'title'];
          var obj = b || {};
          for (var i = 0; i < names.length; i++) {
            var v = obj[names[i]];
            globalThis[names[i]] = (v === undefined || v === null) ? undefined : String(v);
          }
          var bk = obj.bookJson;
          var ch = obj.chapterJson;
          globalThis.book = (bk === undefined || bk === null) ? undefined : JSON.parse(bk);
          globalThis.chapter = (ch === undefined || ch === null) ? undefined : JSON.parse(ch);
          var sj = obj.sourceJson;
          globalThis.source = (sj === undefined || sj === null) ? undefined : JSON.parse(sj);
          __installFaces(globalThis.source, globalThis.book, globalThis.chapter);
        };

        var java = {};

        // 在发起回调前拒绝参数数量错误。零个参数也是明确的上限。
        var defOn = function (target, name, minArgs, maxArgs, fn) {
          if (!target) return;
          target[name] = function () {
            var n = arguments.length;
            if (n < minArgs || n > maxArgs) {
              throw new Error(name + ' 参数个数不符（需要 ' + minArgs + ' 到 ' + maxArgs + ' 个）');
            }
            return fn.apply(null, arguments);
          };
        };

        var def = function (name, minArgs, maxArgs, fn) { defOn(java, name, minArgs, maxArgs, fn); };

        // 只识别约定的字节前缀，URL 等含冒号的字符串按普通文本传递。
        var B = function (enc, text) { return { __bytes: enc, text: String(text) }; };
        var mat = function (v) {
          if (v === null || v === undefined) return '';
          if (typeof v === 'object' && v.__bytes) return v.__bytes + ':' + v.text;
          return String(v);
        };
        // 解码前保留字节标记，方便串联调用。
        var matOut = function (s) {
          var text = String(s);
          var i = text.indexOf(':');
          var head = i > 0 ? text.substring(0, i) : '';
          return (head === 'base64' || head === 'hex') ? B(head, text.substring(i + 1)) : text;
        };

        // 纯计算支持顶层调用和 java 入口。
        var computeNames = ['md5', 'sha1', 'sha256', 'base64Encode', 'base64Decode',
          'base64EncodeUrl', 'base64DecodeUrl', 'hexEncode', 'hexDecode',
          'aesEncode', 'aesDecode', 'desEncode', 'desDecode', 'timestamp', 'FormatDate',
          'uriEncode', 'randomUUID', 'digestHex', 'hmacBase64', 'symmetricCrypto', 'bytesToStr'];
        computeNames.forEach(function (n) {
          java[n] = function () {
            return __call(n, Array.prototype.map.call(arguments, mat));
          };
          globalThis[n] = java[n];
        });

        // 计算别名只在 java 上注册，保留全局 encodeURI 的标准语义。
        java.md5Encode = java.md5;
        java.hexDecodeToString = java.hexDecode;
        java.HMacBase64 = java.hmacBase64;
        java.encodeURI = java.uriEncode;
        java.timeFormat = function (millis, pattern) {
          return __call('FormatDate', [mat(millis), arguments.length < 2 ? 'yyyy-MM-dd HH:mm:ss' : mat(pattern)]);
        };
        def('getString', 1, 1, function (rule) { return __call('queryString', [mat(rule)]); });
        def('longToast', 1, 1, function (message) { return __call('toast', [mat(message)]); });

        var symmetricApi = {
          decryptStr: function (d) { return callSym('decryptStr', this, d); },
          decrypt: function (d) { return matOut(callSym('decrypt', this, d)); },
          encrypt: function (d) { return matOut(callSym('encrypt', this, d)); },
          encryptBase64: function (d) { return callSym('encryptBase64', this, d); },
          encryptHex: function (d) { return callSym('encryptHex', this, d); }
        };
        var callSym = function (op, c, d) {
          return __call('symmetricCrypto', [op, String(c.transformation), mat(c.key), mat(c.iv), mat(d)]);
        };
        var faceApi = {
          createSymmetricCrypto: function (trans, key, iv) {
            var c = { transformation: trans, key: key, iv: iv === undefined ? '' : iv };
            for (var m in symmetricApi) c[m] = symmetricApi[m];
            return c;
          },
          aesBase64DecodeToString: function (data, key, trans, iv) {
            return faceApi.createSymmetricCrypto(trans, key, iv).decryptStr(B('base64', data));
          },
          // 字节转换延迟到实际使用，标记本身不请求宿主。
          base64DecodeToByteArray: function (t) { return B('base64', t); },
          hexDecodeToByteArray: function (t) { return B('hex', t); },
          strToBytes: function (t) { return B('utf8', t); }
        };
        Object.keys(faceApi).forEach(function (n) { java[n] = faceApi[n]; });

        // 外呼限制由主进程执行。
        def('ajax', 1, 2, function (u, c) { return __call('ajax', c === undefined ? [u] : [u, c]); });
        def('load', 1, 2, function (u, c) { return __call('load', c === undefined ? [u] : [u, c]); });
        def('post', 2, 3, function (u, body, h) {
          return __call('post', h === undefined ? [u, body] : [u, body, h]);
        });
        def('responseCode', 1, 1, function (u) { return __call('responseCode', [u]); });

        // java.get 只读变量。
        def('put', 2, 2, function (k, v) { __call('putVar', [String(k), String(v)]); });
        def('get', 1, 1, function (k) { return __call('getVar', [String(k)]); });
        def('rmKey', 1, 1, function (k) { __call('rmVar', [String(k)]); });

        // 嵌套规则在当前页面求值。
        def('getElements', 1, 1, function (r) { return __call('getElements', [r]); });
        def('getElement', 1, 1, function (r) { return __call('getElement', [r]); });
        def('queryString', 1, 1, function (r) { return __call('queryString', [r]); });
        def('putToPage', 2, 2, function (k, v) { __call('putToPage', [String(k), String(v)]); });
        def('setContent', 1, 2, function (c, u) {
          return __call('setContent', u === undefined ? [String(c)] : [String(c), String(u)]);
        });

        // toast 只写日志。
        def('toast', 1, 1, function (m) { __call('toast', [String(m)]); });
        def('log', 1, 1, function (m) { __call('log', [String(m)]); });

        var reject = function (name) {
          return function () { throw new Error('__UNSUPPORTED__:' + name + ' 属本项目不支持的能力（登录/浏览器/持久层/批量外呼一族）'); };
        };
        ['connect', 'getConnect', 'response', 'req', 'assets', 'files', 'Files', 'bookSource', 'cookieManager', 'ajaxAll']
          .forEach(function (n) { java[n] = reject(n); });

        // 变量表和会话接口只接收字符串。
        var fwdVar = function (api) {
          return function () {
            return __call(api, Array.prototype.map.call(arguments, String));
          };
        };

        // 两种写法访问同一份源级会话，不消耗取页配额。
        var cookie = {};
        defOn(cookie, 'getCookie', 1, 1, fwdVar('cookieGet'));
        defOn(cookie, 'setCookie', 2, 2, fwdVar('cookieSet'));
        defOn(cookie, 'removeCookie', 1, 1, fwdVar('cookieRemove'));
        java.getCookie = cookie.getCookie;
        java.setCookie = cookie.setCookie;
        java.removeCookie = cookie.removeCookie;

        var sourceReject = ['getLoginInfoMap', 'getLoginInfo', 'putLoginInfo', 'putLoginInfoMap', 'removeLoginInfo',
          'getLoginHeader', 'getLoginHeaderMap', 'putLoginHeader', 'removeLoginHeader',
          'refreshExplore', 'refreshJSLib', 'putConcurrent'];

        // 三类对象共享任务变量表。source.getVariable 单独读取源级整串。
        var __installFaces = function (source, book, chapter) {
          if (source) {
            source.key = source.bookSourceUrl;
            source.getKey = function () { return this.bookSourceUrl; };
            sourceReject.forEach(function (name) { source[name] = reject(name); });
          }
          defOn(source, 'put', 2, 2, fwdVar('putVar'));
          defOn(source, 'get', 1, 1, fwdVar('getVar'));
          defOn(source, 'getVariable', 0, 0, fwdVar('sourceGetVariable'));
          defOn(source, 'setVariable', 1, 1, fwdVar('sourceSetVariable'));
          defOn(source, 'putVariable', 1, 1, fwdVar('sourceSetVariable'));
          defOn(book, 'getVariable', 1, 1, fwdVar('getVar'));
          defOn(book, 'putVariable', 2, 2, fwdVar('putVar'));
          defOn(chapter, 'getVariable', 1, 1, fwdVar('getVar'));
          defOn(chapter, 'putVariable', 2, 2, fwdVar('putVar'));
        };
    """.trimIndent()
}
