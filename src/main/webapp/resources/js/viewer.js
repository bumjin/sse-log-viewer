/*
 * Log Viewer front end (vanilla JS, no frameworks).
 *
 * SECURITY: log content is untrusted. Every line is inserted with textContent / createTextNode;
 * innerHTML / insertAdjacentHTML / document.write are never used.
 */
(function () {
    'use strict';

    var MAX_DOM_LINES = 5000;
    var MAX_PANES = 8;

    var body = document.body;
    var cfg = {
        logs: body.getAttribute('data-api-logs'),
        stream: body.getAttribute('data-api-stream'),
        check: body.getAttribute('data-api-check'),
        initialLines: parseInt(body.getAttribute('data-initial-lines'), 10) || 200,
        enabled: body.getAttribute('data-enabled') === 'true'
    };

    var grid = document.getElementById('grid');
    var emptyHint = document.getElementById('empty-hint');
    var globalMsg = document.getElementById('global-msg');
    var backdrop = document.getElementById('dialog-backdrop');
    var dialogList = document.getElementById('dialog-list');
    var panes = [];

    function el(tag, className, text) {
        var e = document.createElement(tag);
        if (className) { e.className = className; }
        if (text !== undefined && text !== null) { e.textContent = text; }
        return e;
    }

    function showMsg(text) {
        globalMsg.textContent = text || '';
    }

    function fetchJson(url) {
        return fetch(url, { credentials: 'same-origin', headers: { 'Accept': 'application/json' } })
            .then(function (r) {
                return r.json().catch(function () { return {}; }).then(function (j) {
                    if (!r.ok) { throw new Error(j.message || ('요청 실패 (' + r.status + ')')); }
                    return j;
                });
            });
    }

    // ------------------------------------------------------------------ layout

    function setLayout(cols) {
        grid.className = 'grid layout-' + cols;
        ['1', '2', '4'].forEach(function (c) {
            document.getElementById('btn-layout-' + c).classList.toggle('active', c === String(cols));
        });
        // 4-split = 2x2: cap visible rows via grid-template-rows
        grid.style.gridTemplateRows = cols === 4 ? 'repeat(2, minmax(0, 1fr))' : '';
    }

    function updateEmptyHint() {
        emptyHint.style.display = panes.length === 0 ? '' : 'none';
    }

    // ------------------------------------------------------------------ pane

    function classify(text) {
        if (/\b(ERROR|SEVERE|FATAL|Exception)\b/.test(text)) { return 'error'; }
        if (/\b(WARN|WARNING)\b/.test(text)) { return 'warn'; }
        if (/\b(DEBUG|TRACE)\b/.test(text)) { return 'debug'; }
        return '';
    }

    function Pane(entry) {
        var self = this;
        this.entry = entry;
        this.es = null;
        this.paused = false;
        this.autoScroll = true;
        this.query = '';
        this.lineCount = 0;
        this.droppedTotal = 0;
        this.closedByUser = false;

        this.root = el('section', 'pane');
        var header = el('div', 'pane-header');
        header.appendChild(el('span', 'pane-title', entry.name));
        if (entry.group || entry.app) {
            header.appendChild(el('span', 'pane-group', [entry.group, entry.app].filter(Boolean).join(' / ')));
        }
        this.badge = el('span', 'badge connecting', 'CONNECTING');
        header.appendChild(this.badge);
        this.meta = el('span', 'pane-meta', '');
        header.appendChild(this.meta);

        this.search = el('input', 'pane-search');
        this.search.type = 'search';
        this.search.placeholder = '검색';
        this.search.addEventListener('input', function () { self.applySearch(self.search.value); });
        header.appendChild(this.search);

        var actions = el('div', 'pane-actions');
        this.btnPause = el('button', null, 'Pause');
        this.btnClear = el('button', null, 'Clear');
        this.btnBottom = el('button', null, 'Bottom');
        this.btnAuto = el('button', 'active', 'Auto');
        this.btnMax = el('button', null, 'Max');
        this.btnClose = el('button', null, 'Close');
        [this.btnPause, this.btnClear, this.btnBottom, this.btnAuto, this.btnMax, this.btnClose]
            .forEach(function (b) { b.type = 'button'; actions.appendChild(b); });
        header.appendChild(actions);

        this.view = el('div', 'pane-body');
        this.root.appendChild(header);
        this.root.appendChild(this.view);

        this.btnPause.addEventListener('click', function () { self.togglePause(); });
        this.btnClear.addEventListener('click', function () { self.clear(); });
        this.btnBottom.addEventListener('click', function () { self.setAutoScroll(true); self.scrollToBottom(); });
        this.btnAuto.addEventListener('click', function () { self.setAutoScroll(!self.autoScroll); });
        this.btnMax.addEventListener('click', function () { self.toggleMax(); });
        this.btnClose.addEventListener('click', function () { self.close(); });
        this.view.addEventListener('scroll', function () {
            var atBottom = self.view.scrollHeight - self.view.scrollTop - self.view.clientHeight < 24;
            if (!atBottom && self.autoScroll) { self.setAutoScroll(false); }
            else if (atBottom && !self.autoScroll) { self.setAutoScroll(true); }
        });

        grid.appendChild(this.root);
        this.connect();
    }

    Pane.prototype.setState = function (state, label) {
        this.badge.className = 'badge ' + state;
        this.badge.textContent = label;
    };

    Pane.prototype.setAutoScroll = function (on) {
        this.autoScroll = on;
        this.btnAuto.classList.toggle('active', on);
    };

    Pane.prototype.scrollToBottom = function () {
        this.view.scrollTop = this.view.scrollHeight;
    };

    Pane.prototype.updateMeta = function () {
        this.meta.textContent = this.lineCount + ' lines' +
            (this.droppedTotal ? ' (건너뜀 ' + this.droppedTotal + ')' : '');
    };

    Pane.prototype.addLine = function (text, extraClass, frag) {
        var div = el('div', 'line');
        var cls = extraClass || classify(text);
        if (cls) { div.classList.add(cls); }
        div.textContent = text;           // never innerHTML
        this.decorate(div, text);
        (frag || this.view).appendChild(div);
    };

    Pane.prototype.addLines = function (lines, extraClass) {
        var frag = document.createDocumentFragment();
        for (var i = 0; i < lines.length; i++) { this.addLine(String(lines[i]), extraClass, frag); }
        this.view.appendChild(frag);
        this.lineCount += lines.length;
        this.trim();
        this.updateMeta();
        if (this.autoScroll) { this.scrollToBottom(); }
    };

    Pane.prototype.trim = function () {
        var extra = this.view.childNodes.length - MAX_DOM_LINES;
        while (extra-- > 0) { this.view.removeChild(this.view.firstChild); }
        this.lineCount = Math.min(this.lineCount, MAX_DOM_LINES);
    };

    // Search: lines not containing the query are hidden; the match is wrapped in <mark>
    // (built with DOM APIs from text segments, no HTML parsing).
    Pane.prototype.decorate = function (div, text) {
        if (!this.query) { return; }
        var idx = text.toLowerCase().indexOf(this.query.toLowerCase());
        if (idx < 0) { div.classList.add('hidden'); return; }
        div.textContent = '';
        div.appendChild(document.createTextNode(text.substring(0, idx)));
        div.appendChild(el('mark', null, text.substring(idx, idx + this.query.length)));
        div.appendChild(document.createTextNode(text.substring(idx + this.query.length)));
    };

    Pane.prototype.applySearch = function (q) {
        this.query = q;
        var nodes = this.view.childNodes;
        for (var i = 0; i < nodes.length; i++) {
            var n = nodes[i];
            var text = n.textContent;
            n.classList.remove('hidden');
            n.textContent = text;
            this.decorate(n, text);
        }
    };

    Pane.prototype.clear = function () {
        while (this.view.firstChild) { this.view.removeChild(this.view.firstChild); }
        this.lineCount = 0;
        this.updateMeta();
    };

    Pane.prototype.toggleMax = function () {
        var on = !this.root.classList.contains('maximized');
        this.root.classList.toggle('maximized', on);
        this.btnMax.classList.toggle('active', on);
        this.btnMax.textContent = on ? 'Restore' : 'Max';
        if (this.autoScroll) { this.scrollToBottom(); }
    };

    Pane.prototype.togglePause = function () {
        if (this.paused) {
            // resume: reconnect so the view continues from the latest tail
            this.paused = false;
            this.btnPause.textContent = 'Pause';
            this.btnPause.classList.remove('active');
            this.clear();
            this.setAutoScroll(true);
            this.connect();
        } else {
            this.paused = true;
            this.btnPause.textContent = 'Resume';
            this.btnPause.classList.add('active');
            this.disconnect();
            this.setState('paused', 'PAUSED');
        }
    };

    Pane.prototype.connect = function () {
        var self = this;
        this.disconnect();
        this.setState('connecting', 'CONNECTING');
        var url = cfg.stream + '?id=' + encodeURIComponent(this.entry.id) + '&lines=' + cfg.initialLines;
        var es = new EventSource(url);
        this.es = es;

        es.onopen = function () { self.setState('live', '● LIVE'); };

        es.addEventListener('init', function (ev) {
            self.clear();
            self.addLines(JSON.parse(ev.data));
            self.setState('live', '● LIVE');
        });
        es.addEventListener('lines', function (ev) { self.addLines(JSON.parse(ev.data)); });
        es.addEventListener('status', function (ev) {
            var s = JSON.parse(ev.data);
            self.addLines(['--- ' + s.message + ' ---'], 'info-msg');
            if (s.state === 'error') { self.setState('error', 'ERROR'); }
            else if (s.state === 'waiting') { self.setState('connecting', 'WAITING'); }
            else { self.setState('live', '● LIVE'); }
        });
        es.addEventListener('dropped', function (ev) {
            var n = JSON.parse(ev.data);
            self.droppedTotal += n;
            self.addLines(['--- 로그가 너무 빨라 ' + n + '줄을 건너뛰었습니다 ---'], 'info-msg');
        });
        es.onerror = function () {
            if (self.closedByUser || self.es !== es) { return; }
            if (es.readyState === EventSource.CLOSED) {
                // The server refused the stream; ask why (EventSource cannot read the body).
                self.setState('error', 'ERROR');
                fetchJson(cfg.check + '?id=' + encodeURIComponent(self.entry.id))
                    .then(function () { self.addLines(['--- 연결이 종료되었습니다 ---'], 'info-msg'); })
                    .catch(function (e) { self.addLines(['--- ' + e.message + ' ---'], 'info-msg'); });
            } else {
                self.setState('connecting', 'RECONNECTING');
            }
        };
    };

    Pane.prototype.disconnect = function () {
        if (this.es) {
            var es = this.es;
            this.es = null;
            es.close();
        }
    };

    Pane.prototype.close = function () {
        this.closedByUser = true;
        this.disconnect();
        if (this.root.parentNode) { this.root.parentNode.removeChild(this.root); }
        var i = panes.indexOf(this);
        if (i >= 0) { panes.splice(i, 1); }
        updateEmptyHint();
    };

    function openPane(entry) {
        if (panes.length >= MAX_PANES) { showMsg('로그 창은 최대 ' + MAX_PANES + '개까지 열 수 있습니다.'); return; }
        showMsg('');
        panes.push(new Pane(entry));
        updateEmptyHint();
        if (panes.length > 2 && grid.classList.contains('layout-1')) { setLayout(2); }
        if (panes.length > 2 && grid.classList.contains('layout-2')) { setLayout(4); }
    }

    // ------------------------------------------------------------------ dialog

    function openDialog() {
        showMsg('');
        while (dialogList.firstChild) { dialogList.removeChild(dialogList.firstChild); }
        dialogList.appendChild(el('div', 'dialog-group', '불러오는 중...'));
        backdrop.classList.remove('hidden');

        fetchJson(cfg.logs).then(function (entries) {
            while (dialogList.firstChild) { dialogList.removeChild(dialogList.firstChild); }
            if (!entries.length) {
                dialogList.appendChild(el('div', 'dialog-group', '열 수 있는 로그 파일이 없습니다.'));
                return;
            }
            var lastGroup = null;
            entries.forEach(function (e) {
                var g = [e.group, e.app].filter(Boolean).join(' / ') || '기타';
                if (g !== lastGroup) { dialogList.appendChild(el('div', 'dialog-group', g)); lastGroup = g; }
                var b = el('button', 'dialog-item');
                b.type = 'button';
                b.appendChild(document.createTextNode(e.name));
                if (e.path) { b.appendChild(el('span', 'path', e.path)); }
                else if (e.description) { b.appendChild(el('span', 'path', e.description)); }
                b.addEventListener('click', function () { closeDialog(); openPane(e); });
                dialogList.appendChild(b);
            });
        }).catch(function (err) {
            while (dialogList.firstChild) { dialogList.removeChild(dialogList.firstChild); }
            dialogList.appendChild(el('div', 'dialog-group', err.message));
        });
    }

    function closeDialog() { backdrop.classList.add('hidden'); }

    // ------------------------------------------------------------------ path management (admin)

    function sendJson(method, url, body) {
        var opts = {
            method: method,
            credentials: 'same-origin',
            // custom header = CSRF protection (cross-site pages cannot set it without CORS preflight)
            headers: { 'Accept': 'application/json', 'X-Requested-With': 'LogViewer' }
        };
        if (body !== undefined) {
            opts.headers['Content-Type'] = 'application/json';
            opts.body = JSON.stringify(body);
        }
        return fetch(url, opts).then(function (r) {
            return r.json().catch(function () { return {}; }).then(function (j) {
                if (!r.ok) { throw new Error(j.message || ('요청 실패 (' + r.status + ')')); }
                return j;
            });
        });
    }

    function initManage() {
        var adminApi = body.getAttribute('data-api-admin');
        var mBackdrop = document.getElementById('manage-backdrop');
        var mList = document.getElementById('manage-list');
        var mBases = document.getElementById('manage-bases');
        var mMsg = document.getElementById('manage-msg');
        var form = document.getElementById('manage-form');
        var fType = document.getElementById('f-type');
        var rowPattern = document.getElementById('row-pattern');

        function setMsg(text, ok) {
            mMsg.textContent = text || '';
            mMsg.className = 'manage-msg' + (ok ? ' ok' : '');
        }

        function clearNode(n) { while (n.firstChild) { n.removeChild(n.firstChild); } }

        function render(data) {
            mBases.textContent = '허용된 기준 경로: ' + (data.allowedBases.length ? data.allowedBases.join(' , ') : '(없음)');
            clearNode(mList);
            if (!data.entries.length) {
                mList.appendChild(el('div', 'dialog-group', '등록된 로그가 없습니다.'));
                return;
            }
            data.entries.forEach(function (e) {
                var row = el('div', 'manage-row');
                var info = el('div', 'info');
                var title = el('div');
                title.appendChild(el('span', 'tag' + (e.editable ? ' reg' : ''), e.editable ? '화면 등록' : '설정 파일'));
                title.appendChild(el('span', 'tag', e.type === 'dir' ? '디렉터리' : '파일'));
                if (!e.available) { title.appendChild(el('span', 'tag bad', '사용 불가')); }
                title.appendChild(document.createTextNode(
                    (e.name || e.id) + ((e.group || e.app) ? '  [' + [e.group, e.app].filter(Boolean).join(' / ') + ']' : '')));
                info.appendChild(title);
                info.appendChild(el('span', 'p', e.path + (e.pattern ? '   (' + e.pattern + ')' : '')));
                row.appendChild(info);
                if (e.editable) {
                    var del = el('button', null, '삭제');
                    del.type = 'button';
                    del.addEventListener('click', function () {
                        if (!window.confirm('등록을 삭제할까요?\n(로그 파일은 삭제되지 않습니다)')) { return; }
                        sendJson('DELETE', adminApi + '/' + encodeURIComponent(e.id))
                            .then(function () { setMsg('삭제했습니다.', true); load(); })
                            .catch(function (err) { setMsg(err.message, false); });
                    });
                    row.appendChild(del);
                }
                mList.appendChild(row);
            });
        }

        function load() {
            return fetchJson(adminApi).then(render).catch(function (err) { setMsg(err.message, false); });
        }

        function open() { setMsg(''); mBackdrop.classList.remove('hidden'); load(); }
        function close() { mBackdrop.classList.add('hidden'); }

        function syncType() { rowPattern.style.display = fType.value === 'dir' ? '' : 'none'; }
        fType.addEventListener('change', syncType);
        syncType();

        form.addEventListener('submit', function (ev) {
            ev.preventDefault();
            setMsg('등록 중...');
            sendJson('POST', adminApi, {
                type: fType.value,
                path: document.getElementById('f-path').value,
                pattern: document.getElementById('f-pattern').value,
                name: document.getElementById('f-name').value,
                group: document.getElementById('f-group').value,
                app: document.getElementById('f-app').value,
                description: document.getElementById('f-desc').value
            }).then(function () {
                setMsg('등록했습니다. [로그 추가]에서 선택할 수 있습니다.', true);
                ['f-path', 'f-pattern', 'f-name', 'f-group', 'f-app', 'f-desc'].forEach(function (id) {
                    document.getElementById(id).value = '';
                });
                load();
            }).catch(function (err) { setMsg(err.message, false); });
        });

        document.getElementById('btn-manage').addEventListener('click', open);
        document.getElementById('manage-close').addEventListener('click', close);
        mBackdrop.addEventListener('click', function (ev) { if (ev.target === mBackdrop) { close(); } });
        document.addEventListener('keydown', function (ev) { if (ev.key === 'Escape') { close(); } });
    }

    if (body.getAttribute('data-admin') === 'true' && document.getElementById('manage-backdrop')) {
        initManage();
    }

    // ------------------------------------------------------------------ wiring

    document.getElementById('btn-add').addEventListener('click', function () {
        if (!cfg.enabled) { showMsg('로그 뷰어가 비활성화되어 있습니다.'); return; }
        openDialog();
    });
    document.getElementById('dialog-cancel').addEventListener('click', closeDialog);
    backdrop.addEventListener('click', function (ev) { if (ev.target === backdrop) { closeDialog(); } });
    document.addEventListener('keydown', function (ev) { if (ev.key === 'Escape') { closeDialog(); } });

    ['1', '2', '4'].forEach(function (c) {
        document.getElementById('btn-layout-' + c).addEventListener('click', function () { setLayout(parseInt(c, 10)); });
    });

    document.getElementById('btn-refresh').addEventListener('click', function () {
        panes.forEach(function (p) {
            if (!p.paused) { p.clear(); p.connect(); }
        });
    });

    window.addEventListener('beforeunload', function () {
        panes.forEach(function (p) { p.closedByUser = true; p.disconnect(); });
    });

    setLayout(2);
    updateEmptyHint();
})();
