(function () {
  'use strict';

  var L = window.LantaiI18n || { t: function (k) { return k; }, lang: function () { return 'zh-Hans'; }, langs: function () { return []; } };
  var base = (window.resourceBaseUrl || '/').replace(/\/?$/, '/');
  var live = { libs: false, series: false, books: false, users: false, stats: false, tasks: false, devices: false, system: false };
  var TASK_CN = {
    ScanLibrary: L.t('扫描书库'),
    FindBooksToConvert: L.t('查找待转换书籍'),
    FindBooksWithMissingPageHash: L.t('查找缺失页哈希'),
    FindDuplicatePagesToDelete: L.t('查找重复页'),
    EmptyTrash: L.t('清空回收站'),
    AnalyzeBook: L.t('分析书籍'),
    GenerateBookThumbnail: L.t('生成封面'),
    FindBookThumbnailsToRegenerate: L.t('检查待重建封面'),
    RefreshBookMetadata: L.t('刷新书籍元数据'),
    RefreshSeriesMetadata: L.t('刷新系列元数据'),
    AggregateSeriesMetadata: L.t('聚合系列元数据'),
    RefreshBookLocalArtwork: L.t('刷新书籍本地图片'),
    RefreshSeriesLocalArtwork: L.t('刷新系列本地图片'),
    HashBook: L.t('计算书籍哈希'),
    HashBookPages: L.t('计算页哈希'),
    HashBookKoreader: L.t('计算 Kobo 哈希'),
    RemoveHashedPages: L.t('清理页哈希'),
    RebuildIndex: L.t('重建索引'),
    UpgradeIndex: L.t('升级索引'),
    ImportBook: L.t('导入书籍'),
    ConvertBook: L.t('格式转换'),
    RepairExtension: L.t('修复扩展名'),
    DeleteBook: L.t('删除书籍'),
    DeleteSeries: L.t('删除系列'),
    OrganizeLibrary: L.t('整理书库')
  };
  function taskCat(type) {
    if (/^(Refresh|Aggregate|Generate|FindBookThumbnails)/.test(type)) return 'meta';
    if (/^(Import|Convert|Organize)/.test(type)) return 'io';
    return 'scan';
  }
  window.taskLabel = function (type) { return TASK_CN[type] || type; };
  var loading = {};

  function pad(n) { return String(n).padStart(2, '0'); }
  function fmtDate(v) {
    if (!v) return '';
    var d = new Date(v);
    if (isNaN(d.getTime())) return '';
    var tz = '';
    try { tz = JSON.parse(localStorage.getItem('lantai-prefs') || '{}').tz || ''; } catch (e) { tz = ''; }
    var f = null;
    try { f = new Intl.DateTimeFormat('en-CA', { timeZone: tz || undefined, year: 'numeric', month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', hour12: false }); } catch (e) { f = null; }
    if (!f) return d.getFullYear() + '-' + pad(d.getMonth() + 1) + '-' + pad(d.getDate()) + ' ' + pad(d.getHours()) + ':' + pad(d.getMinutes());
    var p = {}, parts = f.formatToParts(d);
    for (var i = 0; i < parts.length; i++) p[parts[i].type] = parts[i].value;
    return p.year + '-' + p.month + '-' + p.day + ' ' + pad(+p.hour % 24) + ':' + p.minute;
  }
  function extOf(name) {
    var m = /\.([a-z0-9]+)\s*$/i.exec(name || '');
    return m ? m[1].toLowerCase() : '';
  }
  function basic(email, password) {
    var raw = unescape(encodeURIComponent(email + ':' + password));
    return 'Basic ' + btoa(raw);
  }

  function request(path, opts) {
    opts = opts || {};
    var init = { credentials: 'same-origin', headers: Object.assign({}, opts.headers || {}) };
    if (opts.method) init.method = opts.method;
    if (opts.signal) init.signal = opts.signal;
    if (opts.body !== undefined) {
      init.headers['Content-Type'] = 'application/json';
      init.body = JSON.stringify(opts.body);
    }
    return fetch(base + path.replace(/^\//, ''), init).then(function (res) {
      if (res.status === 401) {
        var e401 = new Error('unauthorized');
        e401.status = 401;
        if (runtime.me || runtime.sse) {
          runtime.me = null;
          if (runtime.sse) { runtime.sse.close(); runtime.sse = null; }
          if (typeof closeDrawer === 'function') closeDrawer();
          showBoot(L.t('登录状态已失效，请重新登录。'), false);
        }
        throw e401;
      }
      if (!res.ok) {
        return res.text().catch(function () { return ''; }).then(function (text) {
          var err = new Error(text ? L.ts(text) : ('HTTP ' + res.status));
          err.status = res.status;
          throw err;
        });
      }
      if (res.status === 204) return null;
      return res.text().then(function (text) {
        if (!text) return null;
        var ct = res.headers.get('content-type') || '';
        if (ct.indexOf('json') < 0) return text;
        try { return JSON.parse(text); } catch (e) { return text; }
      });
    });
  }

  function unwrap(res) {
    if (Array.isArray(res)) return res;
    return (res && res.content) || [];
  }

  function requestEtag(path, etag) {
    var init = { credentials: 'same-origin', headers: {} };
    if (etag) init.headers['If-None-Match'] = etag;
    return fetch(base + path.replace(/^\//, ''), init).then(function (res) {
      if (res.status === 304) return { notModified: true, etag: etag };
      if (res.status === 401) {
        var e401 = new Error('unauthorized');
        e401.status = 401;
        throw e401;
      }
      if (!res.ok) {
        var err = new Error('HTTP ' + res.status);
        err.status = res.status;
        throw err;
      }
      return res.json().then(function (data) {
        return { data: data, etag: res.headers.get('ETag') || '' };
      });
    });
  }

  function notDeleted(body) {
    var b = body || {}, cond = b.condition, extra = { deleted: { operator: 'isFalse' } };
    var out = {};
    for (var k in b) out[k] = b[k];
    if (!cond) out.condition = extra;
    else if (Array.isArray(cond.allOf)) out.condition = { allOf: cond.allOf.concat([extra]) };
    else out.condition = { allOf: [cond, extra] };
    return out;
  }

  function searchSeries(body) {
    return request('api/v1/series/list?unpaged=true&sort=lastModified,desc', { method: 'POST', body: notDeleted(body) }).then(unwrap);
  }

  function letterIds(letter, libraryId) {
    return request('api/lantai/v1/series/letter-ids?letter=' + encodeURIComponent(letter) + (libraryId ? '&libraryId=' + encodeURIComponent(libraryId) : '')).then(unwrap);
  }

  function bookLetterIds(letter, libraryId) {
    return request('api/lantai/v1/books/letter-ids?letter=' + encodeURIComponent(letter) + (libraryId ? '&libraryId=' + encodeURIComponent(libraryId) : '')).then(unwrap);
  }

  function bookLetterGroups(libraryId) {
    return request('api/lantai/v1/books/letter-groups' + (libraryId ? '?libraryId=' + encodeURIComponent(libraryId) : '')).then(function (r) { return Array.isArray(r) ? r : []; });
  }

  function bookLetterBooks(letter, libraryId, page, size) {
    return request('api/lantai/v1/books/letter-books?letter=' + encodeURIComponent(letter)
      + (libraryId ? '&libraryId=' + encodeURIComponent(libraryId) : '')
      + '&page=' + (page || 0) + '&size=' + (size || 50));
  }

  function searchBooks(body) {
    return request('api/v1/books/list?unpaged=true&sort=lastModified,desc&readerView=true', { method: 'POST', body: notDeleted(body) }).then(unwrap);
  }

  function pageQuery(page, size, sort) {
    var zeroBased = Math.max(0, (Number(page) || 1) - 1);
    return 'page=' + zeroBased + '&size=' + (size || 50) + '&sort=' + encodeURIComponent(sort || 'lastModified,desc');
  }

  function toPage(res) {
    if (Array.isArray(res)) return { rows: res, total: res.length };
    if (!res || typeof res !== 'object') throw new Error(L.t('列表接口返回了非 JSON 响应（') + typeof res + L.t('）'));
    var rows = Array.isArray(res.content) ? res.content : [];
    var total =
      typeof res.totalElements === 'number'
        ? res.totalElements
        : (res.page && typeof res.page.totalElements === 'number' ? res.page.totalElements : rows.length);
    return { rows: rows, total: total };
  }

  function seriesPage(body, page, size, sort) {
    return request('api/v1/series/list?' + pageQuery(page, size, sort), { method: 'POST', body: notDeleted(body) }).then(function (res) {
      var p = toPage(res);
      return { rows: p.rows.map(mapSeries), total: p.total };
    });
  }

  function booksPage(body, page, size, sort) {
    return request('api/v1/books/list?' + pageQuery(page, size, sort) + '&readerView=true', { method: 'POST', body: notDeleted(body) }).then(function (res) {
      var p = toPage(res);
      applyReadProgress(p.rows);
      return { rows: p.rows.map(mapBook), total: p.total };
    });
  }

  function wantToReadPage(page, size) {
    return request('api/lantai/v1/want-to-read?page=' + encodeURIComponent(page) + '&size=' + encodeURIComponent(size)).then(function (res) {
      var rows = (res && Array.isArray(res.items)) ? res.items.slice() : [];
      applyReadProgress(rows);
      return { rows: rows.map(mapBook), total: (res && typeof res.total === 'number') ? res.total : rows.length };
    });
  }

  function seriesAll(body, sort) {
    return request('api/v1/series/list?unpaged=true&sort=' + encodeURIComponent(sort || 'lastModified,desc'), { method: 'POST', body: notDeleted(body) }).then(function (res) {
      var p = toPage(res);
      return { rows: p.rows.map(mapSeries), total: p.rows.length };
    });
  }

  function booksAll(body, sort) {
    return request('api/v1/books/list?unpaged=true&sort=' + encodeURIComponent(sort || 'lastModified,desc') + '&readerView=true', { method: 'POST', body: notDeleted(body) }).then(function (res) {
      var p = toPage(res);
      applyReadProgress(p.rows);
      return { rows: p.rows.map(mapBook), total: p.rows.length };
    });
  }

  function seriesVolumes(seriesId) {
    return request('api/lantai/v1/series/' + encodeURIComponent(seriesId) + '/volumes').then(function (r) {
      var list = (r && Array.isArray(r.volumes)) ? r.volumes : [];
      return {
        total: (r && typeof r.total === 'number') ? r.total : list.length,
        bookTotal: (r && typeof r.bookTotal === 'number') ? r.bookTotal : 0,
        sizeBytes: (r && typeof r.sizeBytes === 'number') ? r.sizeBytes : 0,
        volumes: list.map(function (v) { return { name: v.name || '', count: v.count || 0, order: v.order || 0 }; })
      };
    });
  }

  function seriesVolumeBooks(seriesId, volume, page, size) {
    var body = {
      condition: {
        allOf: [
          { seriesId: { operator: 'is', value: seriesId } },
          { volume: { operator: 'is', value: volume || '' } }
        ]
      }
    };
    return booksPage(body, page, size, 'metadata.numberSort,asc');
  }

  function seriesContinue(seriesId) {
    return request('api/lantai/v1/series/' + encodeURIComponent(seriesId) + '/continue').then(function (r) {
      return (r && r.bookId) || '';
    });
  }

  function bookNeighbors(bookId) {
    return request('api/lantai/v1/books/' + encodeURIComponent(bookId) + '/neighbors').then(function (r) {
      return {
        previousId: (r && r.previousId) || '',
        nextId: (r && r.nextId) || ''
      };
    });
  }

  function facets(libraryId) {
    return request('api/lantai/v1/catalog/facets' + (libraryId ? '?libraryId=' + encodeURIComponent(libraryId) : '')).then(function (r) {
      return (r && typeof r === 'object' && !Array.isArray(r)) ? r : {};
    });
  }

  function fetchSeries(id) {
    return request('api/v1/series/' + encodeURIComponent(id)).then(mapSeries);
  }

  function fetchBook(id) {
    return request('api/v1/books/' + encodeURIComponent(id)).then(function (b) {
      applyReadProgress([b]);
      return mapBook(b);
    });
  }

  function seriesGroups(body) {
    return request('api/v1/series/list/alphabetical-groups', { method: 'POST', body: body || {} }).then(function (r) { return Array.isArray(r) ? r : []; });
  }

  function refData(kind) {
    return request('api/v2/' + kind + '?unpaged=true').then(function (r) { return unwrap(r); });
  }

  function mapLibrary(l) {
    return {
      id: l.id,
      name: l.name,
      category: l.category || '',
      type: l.type === 'ONLINE' ? 'ONLINE' : 'LOCAL',
      mediaType: '',
      root: l.root || '',
      scan: { cbx: l.scanCbx ? 1 : 0, pdf: l.scanPdf ? 1 : 0, epub: l.scanEpub ? 1 : 0, txt: l.scanTxt ? 1 : 0 },
      interval: l.scanInterval || 'DISABLED',
      hashFiles: !!l.hashFiles,
      hashPages: !!l.hashPages,
      hashKoreader: !!l.hashKoreader,
      analyzeDimensions: !!l.analyzeDimensions,
      forceModified: !!l.scanForceModifiedTime,
      onStartup: !!l.scanOnStartup,
      repairExt: !!l.repairExtensions,
      convertCbz: !!l.convertToCbz,
      oneshots: l.oneshotsDirectory || '',
      volumeGrouping: !!l.volumeGrouping,
      exclusions: Array.isArray(l.scanDirectoryExclusions) ? l.scanDirectoryExclusions.join('\n') : '',
      unavailable: !!l.unavailable,
      updated: ''
    };
  }

  function mapSeries(s) {
    var md = s.metadata || {};
    var bm = s.booksMetadata || {};
    var owner = LIBS.find(function (l) { return l.id === s.libraryId; });
    var online = !!(owner && owner.type === 'ONLINE');
    var status = md.status || 'ONGOING';
    var releaseDate = bm.releaseDate || '';
    return {
      id: s.id,
      lib: s.libraryId,
      t: md.title || s.name,
      raw: s.name || '',
      url: s.url || '',
      author: (bm.authors || []).map(function (a) { return a.name; }).join(L.t('、')),
      status: status,
      oneShot: !!s.oneshot,
      vol: '',
      genres: md.genres || [],
      tags: Array.from(md.tags || []),
      lang: md.language || '',
      dirs: s.booksCount || 0,
      last: fmtDate(s.lastModified),
      note: md.summary || bm.summary || '',
      online: online,
      publisher: md.publisher || '',
      region: md.region || '',
      source: '',
      published: releaseDate,
      year: releaseDate ? parseInt(String(releaseDate).slice(0, 4), 10) || 0 : 0,
      chapters: s.booksCount || 0,
      downloaded: 0,
      st: {
        count: s.booksCount || 0,
        unread: s.booksUnreadCount || 0,
        done: s.booksReadCount || 0,
        progress: s.booksInProgressCount || 0
      }
    };
  }

  function mapBook(b) {
    var media = b.media || {};
    var md = b.metadata || {};
    var ext = extOf(b.name);
    var profile = media.mediaProfile || ({ pdf: 'PDF', epub: 'EPUB', cbz: 'DIVINA', cbr: 'DIVINA', txt: 'TXT' })[ext] || '';
    if (!profile && media.mediaType) {
      var mt = String(media.mediaType).toLowerCase();
      if (mt.indexOf('epub') >= 0) profile = 'EPUB';
      else if (mt.indexOf('pdf') >= 0) profile = 'PDF';
      else if (mt.indexOf('zip') >= 0 || mt.indexOf('rar') >= 0) profile = 'DIVINA';
      else if (mt.indexOf('text') >= 0) profile = 'TXT';
    }
    var fmt = ext || (profile === 'DIVINA' ? 'cbz' : profile === 'EPUB' ? 'epub' : profile === 'PDF' ? 'pdf' : profile === 'TXT' ? 'txt' : '');
    return {
      id: b.id,
      s: b.seriesId,
      seriesTitle: b.seriesTitle || '',
      num: b.number || 0,
      vol: b.volume || '',
      name: b.name,
      url: b.url || '',
      mdTitle: md.title || '',
      mdNum: md.number || '',
      mdIsbn: md.isbn || '',
      mdAuthors: (md.authors || []).map(function (a) { return a.name; }).join(L.t('、')),
      fmt: fmt,
      profile: profile,
      divina: !!media.epubDivinaCompatible,
      pages: media.pagesCount || 0,
      size: b.sizeBytes || 0,
      pub: md.releaseDate || '',
      added: b.createdDate || '',
      last: fmtDate(b.lastModified || b.fileLastModified || b.createdDate),
      status: media.status || 'READY',
      mediaType: media.mediaType || '',
      w: 0,
      h: 0,
      note: '',
      _rp: b.readProgress || null
    };
  }

  function applyReadProgress(rawBooks) {
    rawBooks.forEach(function (b) {
      if (!b.readProgress) return;
      var rp = b.readProgress;
      PROGRESS[b.id] = {
        page: rp.page || 0,
        pages: (b.media && b.media.pagesCount) || 0,
        completed: !!rp.completed,
        at: new Date(rp.readDate || rp.lastModified || rp.created || Date.now()).getTime(),
        device: rp.deviceName || 'Web'
      };
    });
  }

  function mergeSeries(list) {
    list.forEach(function (s) {
      var mapped = mapSeries(s);
      var idx = SERIES.findIndex(function (x) { return x.id === s.id; });
      if (idx >= 0) SERIES[idx] = mapped; else SERIES.push(mapped);
    });
  }

  function mergeBooks(list) {
    list.forEach(function (b) {
      var mapped = mapBook(b);
      var idx = BOOKS.findIndex(function (x) { return x.id === b.id; });
      if (idx >= 0) BOOKS[idx] = mapped; else BOOKS.push(mapped);
    });
    applyReadProgress(list);
  }

  function fetchAll(path, size) {
    var out = [], page = 0;
    function step() {
      var sep = path.indexOf('?') >= 0 ? '&' : '?';
      return request(path + sep + 'size=' + size + '&page=' + page).then(function (p) {
        var content = (p && p.content) || [];
        out = out.concat(content);
        var total = (p && typeof p.totalElements === 'number') ? p.totalElements : out.length;
        page++;
        if (!content.length || out.length >= total) return out;
        return step();
      });
    }
    return step();
  }

  function applyStats(stats) {
    if (!stats || !Array.isArray(stats.days)) return;
    if (typeof SESSIONS !== 'undefined') {
      SESSIONS.length = 0;
      stats.days.forEach(function (d) {
        if (!d.durationMs && !d.pagesRead) return;
        var day = new Date(d.date + 'T12:00:00');
        SESSIONS.push({ start: day.getTime(), dur: d.durationMs || 0, readMs: d.readDurationMs || 0, listenMs: d.listenDurationMs || 0, pages: d.pagesRead || 0, n: d.sessionCount || 0, dev: 'server', devName: L.t('服务端汇总'), srv: true });
      });
      S.sessionExtra = 0;
    }
    runtime.statsSummary = {
      from: stats.from, to: stats.to,
      totalDurationMs: stats.totalDurationMs || 0,
      totalReadDurationMs: stats.totalReadDurationMs || 0,
      totalListenDurationMs: stats.totalListenDurationMs || 0,
      totalPagesRead: stats.totalPagesRead || 0,
      sessionCount: stats.sessionCount || 0,
      readSessionCount: stats.readSessionCount || 0,
      listenSessionCount: stats.listenSessionCount || 0,
      bookCount: stats.bookCount || 0,
      readBookCount: stats.readBookCount || 0,
      listenBookCount: stats.listenBookCount || 0,
      hours: Array.isArray(stats.hours) ? stats.hours : [],
      books: Array.isArray(stats.books) ? stats.books : []
    };
    live.stats = true;
  }

  function loadStats(from, to) {
    var q = (from && to) ? ('?from=' + encodeURIComponent(from) + '&to=' + encodeURIComponent(to)) : '';
    return request('api/lantai/v1/reading/stats' + q).then(function (stats) {
      applyStats(stats);
      return stats;
    });
  }

  function hydrateShell() {
    return Promise.all([
      request('api/v1/libraries').catch(function () { return null; }),
      request('api/v2/users').catch(function () { return null; }),
      request('api/lantai/v1/reading/stats').catch(function () { return null; }),
      request('api/lantai/v1/tasks').catch(function () { return null; }),
      request('api/lantai/v1/devices').catch(function () { return null; }),
      request('api/lantai/v1/system').catch(function () { return null; }),
      request('api/lantai/v1/counts').catch(function () { return null; })
    ]).then(function (out) {
      var libs = out[0], users = out[1], stats = out[2], tasks = out[3], devices = out[4], system = out[5], counts = out[6];

      LIBS.length = 0; USERS.length = 0;
      if (typeof TASKS !== 'undefined') TASKS.length = 0;
      if (typeof DEVICES !== 'undefined') DEVICES.length = 0;
      if (typeof SESSIONS !== 'undefined') SESSIONS.length = 0;
      if (typeof ANNOTATIONS !== 'undefined') ANNOTATIONS.length = 0;
      if (typeof PROGRESS !== 'undefined') Object.keys(PROGRESS).forEach(function (k) { delete PROGRESS[k]; });
      if (Array.isArray(libs)) {
        libs.forEach(function (l) { LIBS.push(mapLibrary(l)); });
        live.libs = true;
      }
      if (Array.isArray(users)) {
        users.forEach(function (u) {
          var uname = u.username || (u.email ? String(u.email).split('@')[0] : '');
          USERS.push({
            id: u.id,
            username: uname,
            name: uname,
            email: u.email || '',
            roles: Array.from(u.roles || []),
            me: !!(runtime.me && runtime.me.id && runtime.me.id === u.id),
            libs: u.sharedAllLibraries ? L.t('全部库') : ((u.sharedLibrariesIds || []).length + L.t(' 个库')),
            last: ''
          });
        });
        live.users = true;
      }
      if (stats) {
        applyStats(stats);
        if (Array.isArray(stats.days)) runtime.homeDays = stats.days;
      }
      if (tasks && Array.isArray(tasks.tasks) && typeof TASKS !== 'undefined') {
        TASKS.length = 0;
        tasks.tasks.forEach(function (t) {
          TASKS.push({
            id: t.id,
            name: TASK_CN[t.type] || t.type,
            state: t.owner ? 'run' : 'queued',
            at: String(t.createdDate || '').replace('T', ' ').slice(5, 16),
            detail: (t.owner ? L.t('执行 ') + t.owner : L.t('等待调度')) + L.t(' · 优先级 ') + t.priority,
            cat: taskCat(t.type),
            type: t.type, priority: t.priority, owner: t.owner
          });
        });
        runtime.taskSummary = { total: tasks.total, running: tasks.running, queued: tasks.queued, byType: tasks.byType || {} };
        live.tasks = true;
      }
      if (devices && Array.isArray(devices.devices)) {
        runtime.devices = devices.devices;
        live.devices = true;
      }
      if (system && system.counts) {
        runtime.system = system;
        live.system = true;
      }
      if (counts && typeof counts.books === 'number') {
        runtime.navCounts = counts;
        live.counts = true;
      }
      if (typeof CFG !== 'undefined') {
        CFG.host = location.origin;
        CFG.port = Number(location.port) || (location.protocol === 'https:' ? 443 : 80);
        if (runtime.system && runtime.system.version) {
          CFG.version = runtime.system.version;
          CFG.build = 'lantai-' + runtime.system.version + '.jar';
        }
      }
    });
  }

  var CATALOG_PAGE = (function () {
    try {
      var n = Number(localStorage.getItem('lantai.pageSize'));
      return n > 0 ? n : 100;
    } catch (e) { return 100; }
  })();

  function catalogState() {
    if (!runtime.catalog) {
      runtime.catalog = {
        series: { page: 0, total: 0, done: false },
        books: { page: 0, total: 0, done: false }
      };
    }
    return runtime.catalog;
  }

  var readyState = { ids: null, count: 0, loading: null };

  function loadReadyCatalog() {
    if (readyState.loading) return readyState.loading;
    readyState.loading = request('api/lantai/v1/catalog/ready').then(function (d) {
      readyState.ids = (d && d.seriesIds) || [];
      readyState.count = (d && d.bookCount) || 0;
      readyState.loading = null;
      return readyState;
    }, function () {
      readyState.loading = null;
      return readyState;
    });
    return readyState.loading;
  }

  function catalogPage(kind) {
    var st = catalogState()[kind];
    if (st.done) return Promise.resolve(false);
    var path = (kind === 'series' ? 'api/v1/series?sort=lastModified,desc' : 'api/v1/books?sort=lastModified,desc&readerView=true&media_status=READY')
      + '&deleted=false&size=' + CATALOG_PAGE + '&page=' + st.page;
    return request(path).then(function (p) {
      var content = (p && p.content) || [];
      var first = st.page === 0;
      st.page++;
      st.total = (p && typeof p.totalElements === 'number') ? p.totalElements : st.total + content.length;
      if (kind === 'series') {
        return loadReadyCatalog().then(function (rs) {
          var allow = rs.ids ? new Set(rs.ids) : null;
          var rows = allow ? content.filter(function (s) { return allow.has(s.id); }) : content;
          if (first && !runtime.catalogLoaded) SERIES.length = 0;
          mergeSeries(rows);
          live.series = true;
          st.done = !content.length || st.page * CATALOG_PAGE >= st.total;
          return !st.done;
        });
      }
      if (first && !runtime.catalogLoaded) BOOKS.length = 0;
      mergeBooks(content);
      live.books = true;
      st.done = !content.length || st.page * CATALOG_PAGE >= st.total;
      return !st.done;
    });
  }

  function hydrateCatalog(reuse, force) {
    if (!force && reuse && runtime.catalogLoaded) return Promise.resolve(true);
    if (!force && runtime.catalogLoading) return runtime.catalogLoading;
    if (force) {
      runtime.catalogLoaded = false;
      runtime.catalogLoading = null;
      S._seriesLoaded = {};
    }
    runtime.catalog = null;
    runtime._more = null;
    runtime.catalogLoading = Promise.all([
      catalogPage('series').catch(function () { return false; }),
      catalogPage('books').catch(function () { return false; })
    ]).then(function () {
      runtime.catalogLoaded = true;
      runtime.catalogLoading = null;
      if (typeof window.__lantaiOnCatalog === 'function') window.__lantaiOnCatalog();
      return true;
    }, function () {
      runtime.catalogLoading = null;
      return false;
    });
    return runtime.catalogLoading;
  }

  function catalogTotal() {
    var st = catalogState();
    return {
      series: st.series.total || SERIES.length,
      books: st.books.total || BOOKS.length,
      seriesDone: st.series.done,
      booksDone: st.books.done
    };
  }

  function catalogSetTotal(kind, total) {
    var st = catalogState()[kind];
    if (!st || typeof total !== 'number' || total < 0) return false;
    if (st.total === total) return false;
    st.total = total;
    return true;
  }

  function seriesMetaKey(s) {
    return [s.t, s.author, s.region, s.year, s.status, s.publisher, s.lang, (s.genres || []).join('/'), (s.tags || []).join('/')].join('|');
  }

  function refreshSeriesMeta() {
    return request('api/v1/series?sort=lastModified,desc&deleted=false&size=60&page=0').then(function (p) {
      var content = (p && p.content) || [];
      var changed = false;
      content.forEach(function (s) {
        var idx = SERIES.findIndex(function (x) { return x.id === s.id; });
        if (idx < 0) return;
        var m = mapSeries(s);
        if (seriesMetaKey(SERIES[idx]) === seriesMetaKey(m)) return;
        SERIES[idx] = Object.assign({}, SERIES[idx], m);
        changed = true;
      });
      return changed;
    }, function () { return false; });
  }

  function hydrate(force) {
    return hydrateShell().then(function () { return hydrateCatalog(false, force); }).then(paintRuntimeDot);
  }

  function fetchSeriesBooks(id) {
    var all = [];
    var cap = 20;
    function page(n) {
      return request('api/v1/series/' + id + '/books?size=500&page=' + n + '&readerView=true').then(function (p) {
        var content = (p && p.content) || [];
        for (var i = 0; i < content.length; i++) all.push(content[i]);
        var totalPages = p && typeof p.totalPages === 'number' ? p.totalPages : 1;
        if (content.length && n + 1 < totalPages && n + 1 < cap) return page(n + 1);
        return null;
      });
    }
    return page(0).then(function () {
      var ids = {};
      all.forEach(function (b) { ids[b.id] = true; });
      for (var i = BOOKS.length - 1; i >= 0; i--) {
        if (BOOKS[i].s === id && !ids[BOOKS[i].id]) BOOKS.splice(i, 1);
      }
      mergeBooks(all);
    });
  }

  function collectionSeries(id) {
    return request('api/v1/collections/' + id + '/series?unpaged=true').then(function (page) {
      var list = (page && page.content) || [];
      mergeSeries(list);
      return list.map(function (s) { return s.id; });
    });
  }

  function readlistBooks(id) {
    return request('api/v1/readlists/' + id + '/books?unpaged=true').then(function (page) {
      var list = (page && page.content) || [];
      mergeBooks(list);
      return list.map(function (b) { return b.id; });
    });
  }

  function loadSeriesIntoCache(id) {
    return request('api/v1/series/' + id).then(function (s) { mergeSeries([s]); });
  }

  function ensureSeries(id) {
    if (!SERIES.some(function (s) { return s.id === id; })) {
      var p = loadSeriesIntoCache(id);
      return p.then(function () { return fetchSeriesBooks(id); });
    }
    return fetchSeriesBooks(id);
  }

  function ensureSeriesOnce(id) {
    S._seriesLoaded = S._seriesLoaded || {};
    if (S._seriesLoaded[id]) return null;
    var p = ensureSeries(id).then(function () { S._seriesLoaded[id] = true; }).catch(function () { S._seriesLoaded[id] = true; });
    return { pending: true, promise: p };
  }

  function ensureBook(id) {
    if (BOOKS.some(function (b) { return b.id === id; })) return null;
    if (!loading[id]) {
      loading[id] = request('api/v1/books/' + id).then(function (b) {
        var mapped = mapBook(b);
        var idx = BOOKS.findIndex(function (x) { return x.id === id; });
        if (idx >= 0) BOOKS[idx] = mapped; else BOOKS.push(mapped);
        applyReadProgress([b]);
      }).catch(function () {}).then(function () { delete loading[id]; });
    }
    return { pending: true, promise: loading[id] };
  }

  function skeleton() {
    var view = document.querySelector('#view');
    if (!view) return;
    view.innerHTML = '<div class="empty" style="padding-top:120px"><div class="spinner" style="margin:0 auto 14px"></div><h4>' + L.t('正在载入…') + '</h4></div>';
  }

  var REMEMBER_KEY = 'lantai.remember';

  function readRemember() {
    try {
      var raw = localStorage.getItem(REMEMBER_KEY);
      if (!raw) return null;
      var v = JSON.parse(raw);
      return v && v.u ? v : null;
    } catch (e) { return null; }
  }

  function saveRemember(login, keep) {
    try {
      if (keep) localStorage.setItem(REMEMBER_KEY, JSON.stringify({ u: login, keep: true }));
      else localStorage.removeItem(REMEMBER_KEY);
    } catch (e) { }
  }

  function showBoot(msg, isError) {
    var boot = document.querySelector('#boot');
    var app = document.querySelector('#app');
    if (app) app.style.display = 'none';
    if (boot) boot.style.display = '';
    if (typeof bootHtml === 'function') bootHtml();
    if (msg) bootError(msg, isError !== false);
  }

  function bootError(msg, isError) {
    var body = document.querySelector('#bootBody');
    if (!body) return;
    var olds = body.querySelectorAll('.boot-err');
    for (var i = 0; i < olds.length; i++) body.removeChild(olds[i]);
    var el = document.createElement('div');
    el.className = 'mini boot-err';
    el.style.cssText = 'margin-top:10px;line-height:1.6;color:' + (isError === false ? 'var(--tx-3)' : 'var(--bad)');
    el.textContent = msg;
    body.appendChild(el);
  }

  function enter() {
    return hydrateShell().then(function () {
      showApp();
      hydrateCatalog();
    }).catch(function (err) {
      showApp();
      if (typeof toast === 'function') toast(L.t('数据载入失败，当前显示示例数据'), 'err');
    });
  }

  function paintRuntimeDot() {
    if (typeof paintRuntime === 'function') paintRuntime();
  }

  function paintUserChip(bust) {
    var me = runtime.me;
    if (!me) return;
    var nameEl = document.querySelector('#uName');
    var roleEl = document.querySelector('#uRole');
    var avaEl = document.querySelector('#uAvatar');
    var name = String(me.username || '').trim() || (me.email ? String(me.email).split('@')[0] : '') || '?';
    var roles = Array.from(me.roles || []);
    var isAdmin = roles.indexOf('ADMIN') >= 0;
    if (nameEl) nameEl.textContent = name;
    if (roleEl) {
      var libs = (me.sharedLibrariesIds || []).length;
      roleEl.textContent =
        isAdmin && me.sharedAllLibraries
          ? L.t('top.allLibs')
          : (isAdmin ? L.t('top.admin') : (roles.length ? roles[0] : '')) + (me.sharedAllLibraries ? '' : ' · ' + libs);
    }
    if (!avaEl) return;
    avaEl.textContent = name.slice(0, 1).toUpperCase();
    avaEl.style.backgroundImage = '';
    if (typeof Image === 'undefined') return;
    var probe = new Image();
    probe.onload = function () {
      avaEl.textContent = '';
      avaEl.style.backgroundImage = 'url("' + probe.src + '")';
      avaEl.style.backgroundPosition = 'center';
      avaEl.style.backgroundSize = 'cover';
    };
    probe.src = base + 'api/lantai/v1/user-profile/' + encodeURIComponent(me.id) + '/avatar' + (bust ? '?v=' + Date.now() : '');
  }

  function showApp() {
    var boot = document.querySelector('#boot');
    var app = document.querySelector('#app');
    if (boot) boot.style.display = 'none';
    if (app) app.style.display = '';
    render();
    paintRuntime();
    paintBell();
    paintUserChip();
    connectSse();
  }

  function connectSse() {
    if (runtime.sse || typeof EventSource === 'undefined') return;
    var es;
    try {
      es = new EventSource(base + 'sse/v1/events', { withCredentials: true });
    } catch (e) {
      return;
    }
    runtime.sse = es;
    var timer = null, hits = 0, lastHit = 0, burst = false, wantForce = false;
    var applyPending = function () {
      var path = parseHash().path;
      var view0 = document.querySelector('#view');
      var top = view0 ? view0.scrollTop : 0;
      var force = wantForce;
      wantForce = false;
      hits = 0;
      burst = false;
      window.__lantaiKeepScroll = true;
      hydrate(force).then(function () {
        if (!/^\/read\//.test(path)) render();
        var v = document.querySelector('#view');
        if (v) v.scrollTop = top;
      }).catch(function () {});
    };
    var refresh = function (force) {
      if (force === true) wantForce = true;
      var now = Date.now();
      if (now - lastHit < 2000) hits++; else hits = Math.max(0, hits - 1);
      lastHit = now;
      if (hits >= 20) burst = true;
      clearTimeout(timer);
      timer = setTimeout(function () {
        if (Date.now() - lastHit < 4000) { refresh(false); return; }
        applyPending();
      }, burst ? 6000 : 2500);
    };
    var thumbIds = function (e) {
      var d = {};
      try { d = JSON.parse((e && e.data) || '{}') || {}; } catch (err) { d = {}; }
      return d || {};
    };
    var thumbBookPatch = function (e) {
      var fn = window.lantaiThumbRefresh;
      if (typeof fn !== 'function') return;
      var d = thumbIds(e);
      if (d.bookId) fn('book', d.bookId);
      if (d.seriesId) fn('series', d.seriesId);
    };
    var thumbSeriesPatch = function (e) {
      var fn = window.lantaiThumbRefresh;
      if (typeof fn !== 'function') return;
      var d = thumbIds(e);
      if (d.seriesId) fn('series', d.seriesId);
    };
    ['BookAdded', 'BookDeleted', 'BookImported', 'SeriesAdded', 'SeriesDeleted',
      'LibraryAdded', 'LibraryDeleted'].forEach(function (name) {
      es.addEventListener(name, function () { refresh(true); });
    });
    ['BookChanged', 'SeriesChanged', 'LibraryChanged',
      'CollectionAdded', 'CollectionChanged', 'CollectionDeleted',
      'ReadListAdded', 'ReadListChanged', 'ReadListDeleted',
      'ReadProgressChanged', 'ReadProgressDeleted', 'ReadProgressSeriesChanged', 'ReadProgressSeriesDeleted',
      'ThumbnailSeriesCollectionAdded', 'ThumbnailSeriesCollectionDeleted',
      'ThumbnailReadListAdded', 'ThumbnailReadListDeleted'].forEach(function (name) {
      es.addEventListener(name, function () { refresh(false); });
    });
    ['ThumbnailBookAdded', 'ThumbnailBookDeleted'].forEach(function (name) {
      es.addEventListener(name, thumbBookPatch);
    });
    ['ThumbnailSeriesAdded', 'ThumbnailSeriesDeleted'].forEach(function (name) {
      es.addEventListener(name, thumbSeriesPatch);
    });
    es.addEventListener('LibraryScanned', function () {
      wantForce = true;
      lastHit = 0;
      clearTimeout(timer);
      timer = setTimeout(applyPending, 1200);
    });
    var lastQueueCount = -1;
    es.addEventListener('TaskQueueStatus', function (e) {
      var d = {};
      try { d = JSON.parse(e.data || '{}') || {}; } catch (err) { d = {}; }
      var n = Number(d.count) || 0;
      if (n === lastQueueCount) return;
      lastQueueCount = n;
      if (typeof window.lantaiTaskCountChanged === 'function') {
        window.lantaiTaskCountChanged(n, d.byType || {});
      }
    });
    es.addEventListener('SessionExpired', function () { location.reload(); });
    es.onerror = function () {
      if (es.readyState === EventSource.CLOSED) {
        es.close();
        runtime.sse = null;
        setTimeout(connectSse, 15000);
      }
    };
  }

  function wrapRender() {
    if (window.__lantaiRenderWrapped) return;
    window.__lantaiRenderWrapped = true;
    var origRender = window.render;
    window.render = function () {
      var path = parseHash().path;
      var sm = /^\/series\/([^/?]+)/.exec(path);
      var bm = /^\/book\/([^/?]+)/.exec(path);
      var pending = null;
      if (sm) pending = ensureSeriesOnce(sm[1]);
      if (bm) pending = pending || ensureBook(bm[1]);
      var view = document.querySelector('#view');
      if (pending) {
        if (view.getAttribute('data-pending') !== path) {
          view.setAttribute('data-pending', path);
          skeleton();
        }
        pending.promise.then(function () {
          view.removeAttribute('data-pending');
          origRender();
        });
        return;
      }
      origRender();
    };
  }

  var runtime = {
    base: base,
    me: null,
    sse: null,
    live: live,
    navCounts: null,
    request: request,
    requestEtag: requestEtag,
    searchSeries: searchSeries,
    letterIds: letterIds,
    bookLetterIds: bookLetterIds,
    bookLetterGroups: bookLetterGroups,
    bookLetterBooks: bookLetterBooks,
    mergeBooks: mergeBooks,
    fetchAll: fetchAll,
    searchBooks: searchBooks,
    seriesPage: seriesPage,
    booksPage: booksPage,
    wantToReadPage: wantToReadPage,
    seriesAll: seriesAll,
    booksAll: booksAll,
    seriesVolumes: seriesVolumes,
    seriesVolumeBooks: seriesVolumeBooks,
    seriesContinue: seriesContinue,
    bookNeighbors: bookNeighbors,
    facets: facets,
    fetchSeries: fetchSeries,
    fetchSeriesBooks: fetchSeriesBooks,
    fetchBook: fetchBook,
    mergeSeries: mergeSeries,
    seriesGroups: seriesGroups,
    refData: refData,
    remember: readRemember,
    hydrate: hydrate,
    hydrateShell: hydrateShell,
    loadStats: loadStats,
    hydrateCatalog: hydrateCatalog,
    catalogReady: function () { return !!runtime.catalogLoaded; },
    catalogTotal: catalogTotal,
    catalogReadyBooks: function () { return readyState.count; },
    reloadReadyCatalog: loadReadyCatalog,
    catalogSetTotal: catalogSetTotal,
    refreshSeriesMeta: refreshSeriesMeta,
    collectionSeries: collectionSeries,
    readlistBooks: readlistBooks,
    start: function () {
      wrapRender();
      var walk = fetch(base + 'api/v2/users/me', { credentials: 'same-origin' });
      return walk.then(function (res) {
        if (res.status === 401) {
          showBoot(L.t('boot.needLogin'), false);
          return;
        }
        if (!res.ok) {
          showBoot(L.t('boot.serverDown', { code: res.status }), true);
          return;
        }
        return res.json().then(function (me) {
          runtime.me = me;
          return enter();
        });
      }).catch(function (err) {
        showBoot(L.t('boot.cantConnect'), true);
      });
    },
    login: function () {
      var userEl = document.querySelector('#bIn1');
      var pwdEl = document.querySelector('#bIn2');
      var btn = document.querySelector('#bGo');
      var login = (userEl.value || '').trim();
      var password = pwdEl.value || '';
      if (!login || !password) return bootError(L.t('boot.fillLogin'));
      if (btn.disabled) return;
      btn.disabled = true;
      var keepBox = document.querySelector('#bRemember');
      var keep = keepBox ? !!keepBox.checked : true;
      var old = btn.textContent;
      btn.innerHTML = '<span class="spinner" style="margin-right:8px"></span>' + L.t('boot.checking');
      fetch(base + 'api/v2/users/me' + (keep ? '?remember-me=true' : ''), {
        credentials: 'same-origin',
        headers: { Authorization: basic(login, password) }
      }).then(function (res) {
        if (res.status === 401) throw new Error(L.t('boot.badCred'));
        if (!res.ok) throw new Error(L.t('boot.loginFail'));
        return res.json();
      }).then(function (me) {
        runtime.me = me;
        saveRemember(login, keep);
        if (!keep) fetch(base + 'api/lantai/v1/remember-me', { method: 'DELETE', credentials: 'same-origin' }).catch(function () { });
        return enter();
      }).catch(function (err) {
        btn.disabled = false;
        btn.textContent = old;
        bootError(err.message || String(err));
      });
    },
    logout: function () {
      return fetch(base + 'api/logout', { method: 'POST', credentials: 'same-origin' }).catch(function () {}).then(function () {
        runtime.me = null;
        if (runtime.sse) { runtime.sse.close(); runtime.sse = null; }
        if (typeof closeDrawer === 'function') closeDrawer();
        showBoot(L.t('boot.loggedOut'), false);
      });
    },
    showBoot: showBoot,
    paintUserChip: paintUserChip,
    bootError: bootError
  };

  window.LantaiRuntime = runtime;
})();
