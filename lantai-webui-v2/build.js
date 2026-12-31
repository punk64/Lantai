const fs = require('fs');
const path = require('path');
const crypto = require('crypto');
const vm = require('vm');

const root = __dirname;
const src = path.join(root, 'src');
const dist = path.join(root, 'dist');

const read = p => fs.readFileSync(p, 'utf8');
const hash = s => crypto.createHash('sha256').update(s).digest('hex').slice(0, 10);

fs.rmSync(dist, { recursive: true, force: true });
fs.mkdirSync(path.join(dist, 'css'), { recursive: true });
fs.mkdirSync(path.join(dist, 'js'), { recursive: true });

const css = read(path.join(src, 'css', 'app.css')) + '\n' + read(path.join(src, 'css', 'comic.css')) + '\n' + read(path.join(src, 'css', 'ebook.css'));

const I18N_SRC = ['i18n.locales.js', 'i18n.dict.js', 'i18n.extra-a.js', 'i18n.extra-b.js', 'i18n.extra-c.js', 'i18n.extra-d.js', 'i18n.reader.js', 'i18n.greet.js', 'i18n.zh-base.js', 'i18n.tr-01.js', 'i18n.tr-02.js', 'i18n.tr-03.js', 'i18n.tr-04.js', 'i18n.tr-05.js', 'i18n.tr-06.js', 'i18n.tr-07.js', 'i18n.tr-08.js', 'i18n.tr-09.js', 'i18n.tr-10.js', 'i18n.tr-11.js', 'i18n.tr-edge.js', 'i18n.tr-title.js', 'i18n.tr-ar.js', 'i18n.tr-ar-gap.js', 'i18n.tr-bg.js', 'i18n.tr-bg-gap.js', 'i18n.tr-ca.js', 'i18n.tr-ca-gap.js', 'i18n.tr-cs.js', 'i18n.tr-da.js', 'i18n.tr-da-gap.js', 'i18n.tr-el.js', 'i18n.tr-es.js', 'i18n.tr-eo.js', 'i18n.tr-fa.js', 'i18n.tr-fi.js', 'i18n.tr-fr.js', 'i18n.tr-gl.js', 'i18n.tr-he.js', 'i18n.tr-hr.js', 'i18n.tr-hu.js', 'i18n.tr-id.js', 'i18n.tr-ko.js', 'i18n.tr-ml.js', 'i18n.tr-nb.js', 'i18n.tr-nl.js', 'i18n.tr-pl.js', 'i18n.tr-pt.js', 'i18n.tr-sk.js', 'i18n.tr-sl.js', 'i18n.tr-sv.js', 'i18n.tr-ta.js', 'i18n.tr-th.js', 'i18n.tr-uk.js', 'i18n.tr-tr.js', 'i18n.tr-ti.js', 'i18n.tr-ru.js', 'i18n.tr-ja.js', 'i18n.tr-it.js', 'i18n.zh-align.js', 'i18n.zh-fill.js', 'i18n.server.js', 'i18n.server-tpl.js', 'i18n.tr-state.js', 'i18n.tr-plugins.js', 'i18n.tr-eo-fill.js', 'i18n.tr-fa-fill.js', 'i18n.tr-zh-Hant-fill.js', 'i18n.tr-de.js', 'i18n.tr-gap-el.js', 'i18n.tr-pt-BR-fill.js', 'i18n.tr-cs-fill.js', 'i18n.tr-vi-fill.js', 'i18n.tr-organize.js', 'i18n.tr-mode.js', 'i18n.tr-theme.js'];
const i18nBox = { window: {} };
vm.createContext(i18nBox);
for (const f of I18N_SRC) vm.runInContext(read(path.join(src, 'js', f)), i18nBox);
const DICT = i18nBox.window.LANTAI_I18N_DICT;
const BUILTIN = 'zh-Hans';

const langBlock = code =>
  '(function(){var D=window.LANTAI_I18N_DICT=window.LANTAI_I18N_DICT||{};D[' + JSON.stringify(code) + ']=' + JSON.stringify(DICT[code]) + ';})();';

const MAIN_SRC = ['i18n.js', 'ext-lang.js', 'runtime.js', 'paged.js', 'app.js'];
const js = [read(path.join(src, 'js', 'i18n.locales.js')), langBlock(BUILTIN)]
  .concat(MAIN_SRC.map(f => read(path.join(src, 'js', f))))
  .join('\n');

const CHUNKS = {
  reader: ['ebook.js', 'comic.js'],
  docs: ['help-export.js', 'scrape-help.js', 'api-i18n.js', 'api-i18n.more.js', 'api-doc.js'],
  sysx: ['about-notify.js', 'update-center.js'],
  plugins: ['plugins.js']
};

const cssName = 'css/lantai.' + hash(css) + '.css';
const jsName = 'js/lantai.' + hash(js) + '.js';

fs.writeFileSync(path.join(dist, cssName), css);
fs.writeFileSync(path.join(dist, jsName), js);

const chunkMap = {};
for (const name of Object.keys(CHUNKS)) {
  const body = CHUNKS[name].map(f => read(path.join(src, 'js', f))).join('\n');
  const file = 'js/' + name + '.' + hash(body) + '.js';
  fs.writeFileSync(path.join(dist, file), body);
  chunkMap[name] = file;
}

const langMap = {};
let langBytes = 0;
for (const code of Object.keys(DICT)) {
  if (code === BUILTIN) continue;
  const body = langBlock(code);
  const file = 'js/lang-' + code + '.' + hash(body) + '.js';
  fs.writeFileSync(path.join(dist, file), body);
  langMap[code] = file;
  langBytes += Buffer.byteLength(body, 'utf8');
}

fs.writeFileSync(
  path.join(dist, 'index.html'),
  read(path.join(src, 'index.html'))
    .replace('%%CSS%%', cssName)
    .replace('%%JS%%', jsName)
    .replace('%%CHUNKS%%', JSON.stringify(chunkMap))
    .replace('%%LANGS%%', JSON.stringify(langMap))
);

console.log(cssName + ' ' + (css.length / 1024).toFixed(1) + ' KB');
console.log(jsName + ' ' + (Buffer.byteLength(js, 'utf8') / 1024).toFixed(1) + ' KB');
for (const k of Object.keys(chunkMap)) {
  console.log(chunkMap[k] + ' ' + (fs.statSync(path.join(dist, chunkMap[k])).size / 1024).toFixed(1) + ' KB');
}
console.log('langs ' + Object.keys(langMap).length + ' files ' + (langBytes / 1024).toFixed(1) + ' KB total');
