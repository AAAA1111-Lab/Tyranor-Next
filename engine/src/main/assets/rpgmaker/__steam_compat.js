// RPG Maker MV/MZ 的 Steam 客户端兼容层（可选会话，默认关闭）
//
// 注入位置：`</head>` 之前、NW.js 垫片之后，只在设置里显式打开「Steam 客户端兼容」
// 时由 RpgMakerActivity 追加。**只对 v2 会话生效**（MV `v2` / MZ `v2`）：v1 没有真 fs
// 桥（`TyranorFs` 只在 v2 注册），把 `Utils.isNwjs()` 补成 true 会让 v1 的插件在求值期
// 走进「桌面 fs」分支却拿到空桩，那比不通过校验更难查；v0 会话根本不经过本宿主。
//
// 为什么需要它：部分 Steam 商业作品在开场就用 OrangeGreenworks 一类插件查询 Steam
// 所有权（`OrangeGreenworks.isSubscribedApp(appId)`），非 Steam 环境下直接提示并
// `SceneManager.goto(Scene_Title)`。游戏侧有两道门：
//   1) `if (Utils.isNwjs())` —— 只有 NW.js 桌面会话才去 require greenworks；
//   2) `require('./greenworks')` —— 取不到原生模块时插件保留默认桩（恒 false）。
// 本层把这两道门补成 Steam 桌面形态：
//   - `require('greenworks')` 及 JoiPlay 同款路径别名返回宿主内置替代模块；
//   - 游戏脚本求值期 `Utils.isNwjs()` 回答 true；
//   - `StorageManager.isLocalMode()` 恒为 false（存档仍走宿主 Web 存档，不落盘）；
//     钉不住时整段模拟 fail-closed 取消，不留下「isLocalMode 可能为 true」的求值期。
//
// 为什么 isNwjs 只在「求值期」为 true：**不是**为了存档——存档模式由下一段的
// `isLocalMode` 访问器单独钉死（否则 `__rpg_v12.js` 的存档身份判定会切到本地文件模式）。
// 真正的理由是限制爆炸半径：`isNwjs` 为 true 会激活**所有**插件求值期的桌面分支
// （v2 的 `TyranorFs` 是真文件系统，读文件、写日志、改配置都会真的落到游戏目录）。
// 只在求值期回答 true，运行期（`window.load` 之后）立即回到 false，与开关关闭时的
// 运行期行为一致。代价（已知边界）：**晚于 load 才调用 `Utils.isNwjs()` 的插件**
// 看不到 Steam 环境——依赖「求值期复制闭包」的实现（如 OrangeGreenworks）不受影响。
//
// 恢复点绑在 `window.load`：动态 `appendChild + async=false` 的脚本按 HTML 规范必在
// load 前执行完，而 `SceneManager.run(Scene_Boot)` 在 `main.js` 的 `window.onload` 里，
// 本层在 `</head>` 注册的 load 监听先于它执行。若某版本把插件装载推到 load 之后，
// 本层会静默失效（门槛保持 false，与关闭态一致）——`load` 时会打一条 warn 便于排查。
//
// 时序约束（与既有垫片同因）：游戏核心的 `Utils` / `StorageManager` 在 `</head>`
// 之后才定义，且 MV/MZ 里都是 `function Utils(){}` 形态（不能用 window 属性拦截），
// 所以先直接就地尝试一次，再以 8ms 轮询等待它们出现，把握手方法换成访问器。
// 8ms 远小于垫片 100ms 的 pin，插件求值（几十毫秒之后）稳定看得到 true。
//
// 门控的前提与收口（任何一条不满足都不广播桌面环境）：
//   - `require` 拦截必须装上；
//   - `window.TyranorFs` 必须存在——v2 垫片据此把 `fs` 接到真实现，缺失时只是空桩；
//   - `StorageManager.isLocalMode` 必须能被钉成 false（不可重定义且不可写时 **fail-closed**：
//     取消本次模拟并 warn，绝不让 `isLocalMode()` 在求值期返回 true 去切本地存档）；
//   - 60s 未收到 `load` 或触发 `pagehide` 时主动收口，桌面信号不常驻。
//
// 已知边界（设计上不回收）：
//   - 插件在求值期把 `Utils.isNwjs` **函数或返回值**存到自己的变量里，恢复点无法回收
//     已交出的那个 `true`；本层只能保证「此后再读 `Utils.isNwjs()`」回到 false。
//   - 云存档文件接口一律返回失败（没有 Steam 云；伪造「写成功」会让插件跳过自己的
//     存档回退，重开即丢数据）。
//
// 本层不做的事：不注册 `steamworks.js`（Archeia/ceifa 那套 API 与 greenworks 不同
// 形，伪造只会把「模块缺失」换成更难查的 TypeError）；不接管 `nw.gui`、渲染器或
// 存档路径；不读写任何游戏文件。
(function () {
    "use strict";
    if (window.__tyranorSteamCompat) return;
    window.__tyranorSteamCompat = true;

    var LOG = "[tyranor-steam]";
    var cfg = window.__tyranorSteam || {};
    var hostAppId = Number(cfg.appId) || 0;
    // load 之后为 true：isNwjs 从「模拟桌面」回到「WebView 常规会话」
    var booted = false;
    var trueFn = function () { return true; };
    var falseFn = function () { return false; };
    // utils/storage：握手方法已定（访问器已装，或兜底赋值已到终态）
    var pinned = { utils: false, storage: false };
    var logged = {};

    function logOnce(message) {
        if (logged[message]) return;
        logged[message] = true;
        try { console.log(LOG + " " + message); } catch (e) {}
    }

    function warn(message) {
        try { console.warn(LOG + " " + message); } catch (e) {}
    }

    // ---------------------------------------------------------------------
    // 1. Steamworks 替身模块（greenworks 形态）
    // ---------------------------------------------------------------------
    var steamId = {
        accountId: 0,
        staticAccountId: "0",
        steamId: "76561197960265728",
        screenName: "Player",
        nickname: "Player",
        level: 1,
        isOnline: true
    };

    // Steam 客户端语言名（greenworks 的 getCurrentUILanguage / getCurrentGameLanguage 返回值）。
    // 真机拿不到 Steam 客户端，退而用宿主 WebView 的 UI 语言：固定回 english 会让按
    // getGameLanguage() 切资源/字体的作品在中文、日文设备上落到英文分支。
    var LANGUAGE_BY_PREFIX = {
        en: "english", ja: "japanese", ko: "koreana", zh: "schinese",
        fr: "french", de: "german", es: "spanish", ru: "russian",
        pt: "portuguese", it: "italian", pl: "polish", tr: "turkish",
        th: "thai", vi: "vietnamese", uk: "ukrainian", cs: "czech",
        nl: "dutch", sv: "swedish", no: "norwegian", da: "danish",
        fi: "finnish", hu: "hungarian", ro: "romanian", bg: "bulgarian",
        el: "greek", id: "indonesian"
    };

    function hostLanguage() {
        var tag = "";
        try {
            tag = String((navigator && (navigator.language ||
                (navigator.languages && navigator.languages[0]))) || "");
        } catch (e) {}
        var lower = tag.toLowerCase();
        var prefix = lower.split(/[-_]/)[0];
        if (prefix === "zh") {
            // 繁体区（TW/HK/MO 或显式 Hant）按繁体回报
            if (/(^|[-_])hant($|[-_])/.test(lower) || /[-_](tw|hk|mo)([-_]|$)/.test(lower)) return "tchinese";
            return "schinese";
        }
        return LANGUAGE_BY_PREFIX[prefix] || "english";
    }

    var uiLanguage = hostLanguage();

    function callCallback(callback, value) {
        if (typeof callback !== "function") return;
        try { callback(value); } catch (e) { warn("callback threw: " + ((e && e.message) || e)); }
    }

    // greenworks 的回调是**最后一个参数**（`fileWrite(name, buffer, length, cb)`），
    // 所以不能按固定位置取，否则带回调的插件会一直等不到结果。
    function lastCallbackArg(args) {
        return args.length ? args[args.length - 1] : null;
    }

    // 云存档：本层没有实现 Steam 云。**文件接口一律如实返回失败**，而不是先回
    // 「写成功」再只存在文档内存里——插件可能把这次 ack 当成「已经存好了」而跳过
    // 自己的存档回退，重开游戏就丢了。失败让插件走它原本的存档路径。
    function cloudWrite(name, length) {
        logOnce("cloud fileWrite(" + String(name) + ") -> false");
        callCallback(lastCallbackArg(arguments), false);
        return false;
    }
    function cloudRead(name) {
        callCallback(lastCallbackArg(arguments), null);
        return null;
    }

    var api = {
        // 生命周期与身份
        initAPI: function () { logOnce("initAPI() -> true"); return true; },
        init: function () { return true; },
        isSteamRunning: trueFn,
        restartAppIfNecessary: falseFn,
        shutdown: function () {},
        runCallbacks: function () {},
        getAppId: function () { return hostAppId; },
        getAppBuildId: function () { return 0; },
        getSteamId: function () { return steamId; },
        getAppOwner: function () { return steamId; },
        getCurrentUILanguage: function () { return uiLanguage; },
        getCurrentGameLanguage: function () { return uiLanguage; },
        getPersonaName: function () { return steamId.screenName; },
        getNumberOfPlayers: function () { return 1; },
        getFriendCount: function () { return 0; },
        getFriendPersonaName: function () { return steamId.screenName; },
        setRichPresence: function () { return true; },
        clearRichPresence: function () { return true; },
        // 本作与同类作品的实际门槛
        isSubscribedApp: function (appId) {
            logOnce("isSubscribedApp(" + appId + ") -> true");
            return true;
        },
        isAppInstalled: trueFn,
        // DLC 与安装态按「没有附带 DLC 资源」处理：所有权门槛是 isSubscribedApp，
        // 谎称安装会让作品去读并不存在的 DLC 文件（v2 的 fs 是真的），代价比少解锁内容高。
        isDLCInstalled: falseFn,
        getDLCCount: function () { return 0; },
        installDLC: function () {},
        uninstallDLC: function () {},
        // 成就 / 统计
        activateAchievement: function (name, success) {
            logOnce("activateAchievement(" + name + ")");
            callCallback(success);
        },
        getAchievement: function (name, success) {
            callCallback(success, false);
            return false;
        },
        clearAchievement: function (name, success) { callCallback(success); },
        getNumberOfAchievements: function () { return 0; },
        getStatInt: function () { return 0; },
        getStatFloat: function () { return 0; },
        setStat: function () { return true; },
        storeStats: function () { return true; },
        resetAllStats: function () { return true; },
        // 覆盖层
        activateGameOverlay: function () {},
        isGameOverlayEnabled: trueFn,
        activateOverlayToStore: function () {},
        activateGameOverlayToWebPage: function () {},
        // 云存档：默认回答「未启用」——本层没有实现 Steam 云，谎称启用会把游戏引到
        // 「云端无存档」的清理/覆盖分支；文件接口则一律返回失败（见上面的说明）。
        isCloudEnabled: falseFn,
        isCloudEnabledForUser: falseFn,
        setCloudEnabledForApp: function () {},
        fileWrite: cloudWrite,
        fileWriteAsync: cloudWrite,
        fileRead: cloudRead,
        fileReadAsync: cloudRead,
        fileExists: falseFn,
        fileDelete: falseFn,
        getCloudQuota: function (success) { callCallback(success, { totalBytes: 0, availableBytes: 0 }); },
        // 创意工坊：统一按「无可订阅内容」返回，避免列表页抛错
        ugcGetItemCount: function () { return 0; },
        ugcGetItems: function () { return []; },
        ugcGetUserItems: function () { return []; },
        ugcGetItemState: function () { return 0; },
        ugcGetItemInstallInfo: function () { return null; },
        ugcDownloadItem: function (id, success) { callCallback(success); },
        ugcPublish: function (options, success) { callCallback(success, 0); },
        ugcDelete: function () { return true; },
        // greenworks 的 FriendFlags 是枚举对象；插件直接读 `FriendFlags.Immediate`
        FriendFlags: {
            None: 0, Blocked: 1, FriendshipRequested: 2, Immediate: 4, ClanMember: 8,
            OnGameServer: 16, RequestingFriendship: 128, RequestingInfo: 256,
            Ignored: 512, IgnoredFriend: 1024, Suggested: 2048, All: 65535
        },
        _tyranorFake: true
    };

    // 未建模的 greenworks API 一律返回「不抛错的桩」：真原生模块缺失时游戏会直接
    // TypeError（比不兼容更难查），这里让未覆盖的方法退化成 no-op。桩会把末位回调
    // 按 null 调用一次——插件若在等回调，宁可拿到「没有结果」也不要卡死 boot。
    // 少数需要「存在性探测」的名字必须保持 undefined，否则会改变插件分支：
    //   then/catch/finally —— 模块被 Promise.resolve / await 处理时会卡住；
    //   toJSON/inspect/asymmetricMatch —— 调试与断言工具会调用它们。
    var ABSENT = { then: 1, catch: 1, finally: 1, toJSON: 1, inspect: 1, asymmetricMatch: 1, __esModule: 1, default: 1 };
    var unknownStubs = {};
    function unknownStub(prop) {
        if (!unknownStubs[prop]) {
            unknownStubs[prop] = function () {
                logOnce("unsupported greenworks API: " + prop);
                callCallback(lastCallbackArg(arguments), null);
                return null;
            };
        }
        return unknownStubs[prop];
    }
    var greenworks = typeof Proxy === "function" ? new Proxy(api, {
        get: function (target, prop) {
            if (prop in target) return target[prop];
            if (typeof prop === "symbol") return undefined;
            if (ABSENT[prop]) return undefined;
            return unknownStub(prop);
        },
        // `get` 返回桩、`has` 也必须回答 true，否则「先探测再调用」的插件会依据
        // `'name' in greenworks` 走进「模块不支持该功能」分支（两位评审都指到这里）。
        has: function (target, prop) {
            if (prop in target) return true;
            if (typeof prop === "symbol" || ABSENT[prop]) return false;
            return true;
        }
    }) : api;

    // ---------------------------------------------------------------------
    // 2. require 拦截：只接管 greenworks 及其路径别名
    // ---------------------------------------------------------------------
    // JoiPlay 注册的四个别名（`greenworks` / `./greenworks` /
    // `./greenworks/greenworks` / `./js/libs/greenworks`）再加上常见的相对写法；
    // 判定同时容忍 `../`、`\` 与 `.js` 后缀，末段名不是 greenworks 的一律放行
    // （`./lib/greenworks-win64` 这类原生绑定不该被替换）。
    var EXACT = {
        "greenworks": 1, "./greenworks": 1, "../greenworks": 1,
        "greenworks.js": 1, "./greenworks.js": 1, "../greenworks.js": 1,
        "./greenworks/greenworks": 1, "js/libs/greenworks": 1, "./js/libs/greenworks": 1,
        "lib/greenworks": 1, "./lib/greenworks": 1
    };

    function isGreenworksRequest(name) {
        if (typeof name !== "string") return false;
        if (EXACT[name] === 1) return true;
        var normalized = name.replace(/\\/g, "/");
        // 只对「路径形态」的请求做末段名判定：裸模块名交给上面的精确表，
        // 避免把某个毫不相干的裸包名也吃掉。
        var pathLike = normalized.charAt(0) === "." || normalized.charAt(0) === "/" ||
            /^[a-zA-Z]:\//.test(normalized) || normalized.indexOf("/") >= 0;
        if (!pathLike) return false;
        var segments = normalized.split("/");
        var last = "";
        for (var i = segments.length - 1; i >= 0; i--) {
            var seg = segments[i];
            if (!seg || seg === "." || seg === "..") continue;
            last = seg.toLowerCase().replace(/\.(js|cjs|json)$/, "");
            break;
        }
        return last === "greenworks";
    }

    function wrapRequire() {
        var raw = window.require;
        if (typeof raw !== "function") return false;
        if (raw.__tyranorSteamCompatWrapped) return true;
        var patched = function (name) {
            try {
                if (isGreenworksRequest(name)) {
                    logOnce("require(" + name + ") -> built-in greenworks module");
                    return greenworks;
                }
            } catch (e) {
                // 拦截本身不能成为新的失败点：判定异常时按原实现继续
            }
            return raw.apply(this, arguments);
        };
        patched.__tyranorSteamCompatWrapped = true;
        // 保留原 require 上的扩展属性（`resolve` / `cache` / v2 的别名表等）；
        // 其中 `resolve` 也要接管——用 `require.resolve('greenworks')` 做能力探测的
        // 插件否则会拿到 MODULE_NOT_FOUND，与调用侧行为相反。
        try {
            for (var key in raw) {
                if (Object.prototype.hasOwnProperty.call(raw, key)) patched[key] = raw[key];
            }
        } catch (e) {}
        if (typeof raw.resolve === "function") {
            patched.resolve = function (name) {
                try { if (isGreenworksRequest(name)) return String(name); } catch (e) {}
                return raw.resolve.apply(raw, arguments);
            };
        }
        try {
            window.require = patched;
            if (typeof globalThis !== "undefined" && globalThis !== window) globalThis.require = patched;
        } catch (e) {
            return false;
        }
        return true;
    }

    // 真文件系统是否就绪：`__nwjs_polyfill_v2.js` 只有在 `window.TyranorFs` 桥存在时
    // 才把 `fs` 接到真实现，否则保留空桩（写入「成功」但不落盘）。宿主在 loadUrl 之前
    // 注册该桥，所以本层求值时就能看到它。
    function hasRealFs() {
        try {
            var bridge = window.TyranorFs;
            return !!bridge && (typeof bridge === "object" || typeof bridge === "function");
        } catch (e) {
            return false;
        }
    }

    var requireWrapped = wrapRequire();
    if (!requireWrapped) {
        warn("require 不可用，greenworks 替身不会生效；本次会话不启用桌面环境模拟");
    }
    // 广播「这是桌面环境」需要两个前提，缺一不可：
    // 1) require 拦截已装上——否则既拿不到 greenworks 替身，也过不了 Steam 门槛，
    //    isNwjs 回答 true 唯一的作用是把无关插件推进桌面分支；
    // 2) `TyranorFs` 桥存在——否则 v2 垫片的 fs 只是空桩，插件以为写成功其实没落盘。
    var gatingEnabled = requireWrapped && hasRealFs();
    if (requireWrapped && !gatingEnabled) {
        warn("TyranorFs 文件桥不可用（v2 垫片的 fs 仍是空桩）；本次会话不启用桌面环境模拟");
    }

    // Fail-closed：门控一旦无法维持（存档模式钉不住等），立即取消模拟并把 isNwjs
    // 交还给垫片语义（false）。宁可这次会话拿不到 Steam 门槛，也不要让游戏在
    // 「isLocalMode 可能为 true」的环境里读写存档。
    function abortGating(reason) {
        if (!gatingEnabled) return;
        gatingEnabled = false;
        warn(reason + "；本次会话取消桌面环境模拟");
        try {
            // 访问器路径：getter 读 gatingEnabled，已经立即变 false；
            // 兜底（不可重定义）路径：这里补一次 false 赋值。
            if (!pinned.utils && window.Utils) window.Utils.isNwjs = falseFn;
        } catch (e) {}
        try { clearInterval(pinTimer); } catch (e) {}
    }

    // ---------------------------------------------------------------------
    // 3. 求值期的门控：isNwjs=true / isLocalMode=false
    // ---------------------------------------------------------------------
    function pinIsNwjs() {
        if (!gatingEnabled || pinned.utils) return;
        var utils = window.Utils;
        if (!utils || (typeof utils !== "function" && typeof utils !== "object")) return;
        if (typeof utils.isNwjs !== "function") return;
        try {
            Object.defineProperty(utils, "isNwjs", {
                configurable: true,
                enumerable: true,
                get: function () { return (booted || !gatingEnabled) ? falseFn : trueFn; },
                // 垫片每 100ms 会把 isNwjs 重新钉成 false；这里吞掉赋值，
                // 由 booted 决定本会话的取值（load 之后仍是 false，语义不变）
                set: function () {}
            });
            pinned.utils = true;
            return;
        } catch (e) {
            // 属性被 game/插件显式定义成不可重定义：只能退回赋值。
            logOnce("Utils.isNwjs 不可重定义，退回「赋值 + 每 tick 重申」");
        }
        try {
            utils.isNwjs = (booted || !gatingEnabled) ? falseFn : trueFn;
        } catch (e2) {
            return;
        }
        // 关键区别：boot 期间**不置 pinned**，让 8ms 轮询持续把 true 重申回去
        // （否则垫片的 100ms pin 一赋值，本层就再也不改回来，会话停在
        // 「替身生效但 isNwjs 恒 false」的半启用状态）。load 之后这次赋值即终态。
        if (booted) pinned.utils = true;
    }

    function pinLocalMode() {
        if (!gatingEnabled || pinned.storage) return;
        var storage = window.StorageManager;
        if (!storage || (typeof storage !== "function" && typeof storage !== "object")) return;
        if (typeof storage.isLocalMode !== "function") return;
        var fixed = false;
        try {
            Object.defineProperty(storage, "isLocalMode", {
                configurable: true,
                enumerable: true,
                // 与 __nwjs_polyfill.js 的既有语义一致：存档始终走 Web 存档，
                // 即便求值期 isNwjs 为 true 也不切换本地文件模式
                get: function () { return falseFn; },
                set: function () {}
            });
            fixed = true;
        } catch (e) {
            // 属性被 game/插件显式定义成不可重定义：退回赋值。
        }
        if (!fixed) {
            try {
                storage.isLocalMode = falseFn;
                fixed = true;
            } catch (e2) {
                // 连赋值都不允许（不可写）：存档模式钉不住。
            }
        }
        if (!fixed) {
            // 这里不能只 warn 继续：`isLocalMode` 通常会委托 `Utils.isNwjs()`，
            // 求值期 isNwjs 为 true 就够让游戏切到本地文件存档了。取消模拟是唯一
            // 能保住「存档仍走 Web 存档」的选择。
            abortGating("StorageManager.isLocalMode 无法固定为 false");
            return;
        }
        pinned.storage = true;
    }

    // 先就地试一次：核心脚本在 `</head>` 时它们已经存在，不必白等一个轮询周期。
    var pinTimer = 0;
    if (gatingEnabled) {
        // 先就地试一次：核心脚本在 `</head>` 时它们已经存在，不必白等一个轮询周期。
        pinIsNwjs();
        pinLocalMode();

        pinTimer = setInterval(function () {
            try {
                pinIsNwjs();
                pinLocalMode();
                if (pinned.utils && pinned.storage) clearInterval(pinTimer);
            } catch (e) {}
        }, 8);
        // 极端情况（核心未加载/命名不同/文档永不触发 load）：不要让桌面信号常驻。
        setTimeout(function () {
            if (!gatingEnabled) return;
            // 60s 还没等到 load 说明求值期窗口无法按预期关闭，这里主动收口：
            // 否则 isNwjs 会一直回答 true，运行期插件照样能走进桌面分支。
            booted = true;
            try { pinIsNwjs(); pinLocalMode(); } catch (e) {}
            try { clearInterval(pinTimer); } catch (e) {}
            if (!pinned.utils) warn("Utils.isNwjs 未就绪且未收到 load，已关闭桌面环境模拟");
        }, 60000);
    }

    // ---------------------------------------------------------------------
    // 4. 恢复点：window load（插件已全部求值、Scene_Boot 尚未 run）
    // ---------------------------------------------------------------------
    window.addEventListener("load", function () {
        var pinnedBeforeLoad = pinned.utils;
        booted = true;
        try { pinIsNwjs(); pinLocalMode(); } catch (e) {}
        if (gatingEnabled && !pinnedBeforeLoad) {
            // 求值期没能把握手方法门控住：多半是核心/插件装载顺序与预期不同，
            // 这一条 warn 是「开关看起来打开了但门槛没生效」的唯一线索。
            warn("load 前未能门控 Utils.isNwjs（插件可能早于核心装载）：本次会话的门槛可能未生效，请检查注入顺序");
        }
        var isNwjs = "n/a";
        try { if (window.Utils && window.Utils.isNwjs) isNwjs = String(window.Utils.isNwjs()); } catch (e) {}
        logOnce("boot window closed (Utils.isNwjs() -> " + isNwjs + ")");
    });
    // 页面销毁（换页/重载/进 bfcache）同样收口：不依赖 load 一定到达。
    window.addEventListener("pagehide", function () {
        booted = true;
        try { pinIsNwjs(); pinLocalMode(); } catch (e) {}
        try { clearInterval(pinTimer); } catch (e) {}
    });

    if (hostAppId) logOnce("enabled appId=" + hostAppId);
    // 完整性哨兵读这个标记：只有 require 拦截真正装上，本层才算就绪
    // （base 垫片只到一半时不置它，让首页哨兵报出「半套配置」）。
    if (requireWrapped) window.__tyranorSteamCompatReady = true;
})();
