#!/usr/bin/env node
// 生成认字页要用的汉字数据：拼音(带声调) + 笔画名称序列 + 笔顺图形(路径/中线)。
//
// 数据来源（都在 tools/hanzi/README.md 里记了许可证）：
//   · 笔顺图形 graphics.txt —— makemeahanzi，Arphic Public License
//   · 拼音 —— makemeahanzi 的 dictionary.txt（首选读音），没有该字时退回 cnchar
//   · 笔画名称 —— cnchar / cnchar-order，MIT
//
// 拼音为什么不直接用 cnchar：它那份是全读音表，'low' 精度挑出来的常常是僻读，
// 雨→yù、沙→shà、跑→páo、主→zhù、令→líng（该是 yǔ/shā/pǎo/zhǔ/lìng），
// 整个 assets/hanzi 里中招 469 个字。dictionary.txt 和笔顺图形同源、同一个仓库，
// 之前下载了但没用上。
//
// 用法：
//   node tools/hanzi/gen-hanzi.mjs [--out assets/hanzi] [--all]
//
// 默认只给「字库 + 常用字」生成（体积小）；--all 给 makemeahanzi 里所有字生成。
// 输出：assets/hanzi/<字>.json，每个字一个文件，运行时按需读一个（不用解析大文件）。

import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import {createRequire} from 'node:module';

const require = createRequire(import.meta.url);

const CACHE = process.env.HANZI_CACHE || path.join(os.homedir(), '.cache/tvguard-hanzi');
const GRAPHICS = path.join(CACHE, 'graphics.txt');
const DICTIONARY = path.join(CACHE, 'dictionary.txt');

const args = process.argv.slice(2);
const outDir = valueOf('--out') || 'assets/hanzi';
const all = args.includes('--all');

function valueOf(flag) {
    const i = args.indexOf(flag);
    return i >= 0 ? args[i + 1] : null;
}

// cnchar 装在缓存目录里（不进仓库）
const cnchar = require(path.join(CACHE, 'node_modules/cnchar'));
const cncharOrder = require(path.join(CACHE, 'node_modules/cnchar-order'));
cnchar.use(cncharOrder);
const strokeTable = cnchar.order.dict.strokeTable;

// 笔画名表里有些名字带后缀（同字母的两种笔画用 "点2" 区分），显示时去掉数字
function strokeName(letter) {
    const entry = strokeTable[letter];
    if (!entry) return '';
    return String(entry.name).replace(/[0-9]+$/, '');
}

/** 声调：靠拼音里的调符判断（轻声算 0） */
function toneOf(pinyin) {
    for (const ch of pinyin) {
        if ('āēīōūǖ'.includes(ch)) return 1;
        if ('áéíóúǘ'.includes(ch)) return 2;
        if ('ǎěǐǒǔǚ'.includes(ch)) return 3;
        if ('àèìòùǜ'.includes(ch)) return 4;
    }
    return 0;
}

/**
 * 人工定读表：两边都不合适时以这张表为准。字典序都是「这个字单独摆出来，
 * 孩子最该学的那一读」。
 */
const PINYIN_OVERRIDE = {
    长: 'cháng',   // dictionary.txt 给 zhǎng（生长/长幼），字表里考的是「长短」
    为: 'wéi',     // 权威表给 wèi（为了），单字头音是 wéi（作为）
    佛: 'fó',      // 权威表给 fú，只剩「仿佛」在用
    茄: 'qié',     // 权威表给 jiā，只剩「雪茄」在用
    尽: 'jìn',     // 权威表给 jǐn（尽管），单字头音是 jìn（尽力）
    乾: 'qián',    // 权威表给 gān（同「干」），单字是 qián（乾坤）
    肋: 'lèi',     // 权威表给 lē，只在「肋脦」里
    罗: 'luó',     // 权威表给 luō，只在口语「罗嗦」里
    驯: 'xùn',     // 权威表给 xún，是旧读
    瞭: 'liào',    // 权威表给 liǎo，那一读已经并给「了」
};

/**
 * dictionary.txt：字 -> 首选读音数组（["yǔ"] 这样）。33MB JSONL，只给需要的字建索引。
 */
function loadDictionary() {
    if (!fs.existsSync(DICTIONARY)) {
        console.error(`缺少 ${DICTIONARY}（拼音的来源），先下一次：`);
        console.error('  curl -sLO https://raw.githubusercontent.com/skishore/makemeahanzi/master/dictionary.txt');
        console.error('  —— 缓存目录和命令见 tools/hanzi/README.md');
        process.exit(1);
    }
    const map = new Map();
    for (const line of fs.readFileSync(DICTIONARY, 'utf8').split('\n')) {
        if (!line.trim()) continue;
        let entry;
        try {
            entry = JSON.parse(line);
        } catch {
            continue;
        }
        const ch = entry.character;
        const pinyin = Array.isArray(entry.pinyin) ? entry.pinyin[0] : entry.pinyin;
        if (ch && [...ch].length === 1 && pinyin) {
            map.set(ch, String(pinyin).toLowerCase());
        }
    }
    return map;
}

const dictionary = loadDictionary();

let fromDictionary = 0;
let fromCnchar = 0;
let fromOverride = 0;
let corrected = 0;

/**
 * 这个字念什么：dictionary.txt 的首选读音优先；它没标声调（子→zi 这类轻声写法）
 * 或者查不到这个字，才退回 cnchar。
 */
function pinyinOf(word) {
    if (PINYIN_OVERRIDE[word]) {
        fromOverride++;
        return PINYIN_OVERRIDE[word];
    }
    const fromTable = dictionary.get(word);
    if (fromTable && toneOf(fromTable) > 0) {
        fromDictionary++;
        if (fromTable !== (cnchar.spell(word, 'tone', 'low') || '').toLowerCase()) {
            corrected++;
        }
        return fromTable;
    }
    fromCnchar++;
    return (cnchar.spell(word, 'tone', 'low') || '').toLowerCase();
}
/** 压缩路径字符串：去掉命令字母后的空格、去掉没必要的 .0 */
function compactPath(d) {
    return d.replace(/([A-Za-z])\s+/g, '$1').replace(/(\d)\.0(?![0-9])/g, '$1');
}

/** 中线点取整 */
function compactMedian(median) {
    return median.map(([x, y]) => [Math.round(x), Math.round(y)]);
}

// ── 字表 ──────────────────────────────────────────────────────────────

/** 电视端默认字库 + 服务端默认字库（两边都写着，直接抓出来） */
function defaultLibrary() {
    const out = new Set();
    const study = fs.readFileSync('src/com/awen/tvguard/StudyWords.java', 'utf8');
    for (const m of study.matchAll(/"([\u4e00-\u9fff]+)"/g)) {
        for (const ch of m[1]) out.add(ch);
    }
    const server = fs.readFileSync('server/words.go', 'utf8');
    for (const m of server.matchAll(/"([\u4e00-\u9fff]+)"/g)) {
        for (const ch of m[1]) out.add(ch);
    }
    return out;
}

/** 常用字：cnchar 有笔画顺序数据的都算（它的字表就是常用/教材范围） */
function cncharWords() {
    const orders = cnchar.order.dict.orders || {};
    return new Set(Object.keys(orders));
}

const wanted = all ? null : new Set([...defaultLibrary(), ...cncharWords()]);

// ── 生成 ─────────────────────────────────────────────────────────────

fs.mkdirSync(outDir, {recursive: true});
const lines = fs.readFileSync(GRAPHICS, 'utf8').split('\n');

let written = 0;
let skipped = 0;
let bytes = 0;
let noPinyin = 0;
let noName = 0;

for (const line of lines) {
    if (!line.trim()) continue;
    let g;
    try {
        g = JSON.parse(line);
    } catch {
        continue;
    }
    const ch = g.character;
    if (!ch || [...ch].length !== 1) continue;
    if (wanted && !wanted.has(ch)) {
        skipped++;
        continue;
    }

    const pinyin = pinyinOf(ch);
    if (!pinyin) noPinyin++;

    const orderLetters = (cnchar.stroke(ch, 'order') || [])[0] || '';
    if (!orderLetters) noName++;
    const names = [...orderLetters].map(strokeName);

    const data = {
        // 拼音（带声调）+ 声调数字
        p: pinyin,
        t: toneOf(pinyin),
        // 笔画名（与笔顺一一对应）
        s: names,
        // 笔顺图形：路径
        d: (g.strokes || []).map(compactPath),
        // 中线（画动画用：沿中线推进）
        m: (g.medians || []).map(compactMedian),
    };
    const json = JSON.stringify(data);
    // 文件名用码点的十六进制（好 → 597d）：assets 里的非 ASCII 文件名在
    // aapt2/zip 那条链路上容易出岔子，纯 ASCII 最省心
    fs.writeFileSync(path.join(outDir, `${ch.codePointAt(0).toString(16)}.json`), json);
    written++;
    bytes += Buffer.byteLength(json);
}

const mb = (bytes / 1048576).toFixed(1);
console.log(`生成 ${written} 个字 → ${outDir}（跳过 ${skipped} 个不在字表的）`);
console.log(`总体积 ${mb} MB，平均 ${(bytes / Math.max(1, written) / 1024).toFixed(1)} KB/字`);
console.log(`没有拼音 ${noPinyin} 个，没有笔画名 ${noName} 个`);
console.log(`拼音来源：dictionary.txt ${fromDictionary} 个，cnchar 兜底 ${fromCnchar} 个，`
        + `手动指定 ${fromOverride} 个`);
console.log(`其中和 cnchar 给的不一样（按权威表改正的）${corrected} 个`);
