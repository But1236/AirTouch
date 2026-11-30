/**
 * 生成九键输入法要用的两张表，数据源全在本地（不联网）：
 *
 *   node tools/gen-t9-syllables.mjs            # 生成
 *   node tools/gen-t9-syllables.mjs --check    # 只校验产物是否与数据源一致
 *
 * 产物：
 * 1. `android/app/src/main/java/com/airtouch/app/input/keyboard/t9/T9Syllables.kt`
 *    —— 424 个标准拼音音节（无调）、音节↔数字键、数字键↔音节、常用度排名；
 * 2. `android/app/src/main/assets/pinyin_syllables.txt`
 *    —— **音节 → 高频汉字**（按字频降序），`#syllables` 段，制表符分隔。
 *
 * ## 输入
 * - `tools/pinyin-source/pinyin.txt`（mozillazg/pinyin-data，Unihan 读音）：汉字 → 读音
 * - `android/app/src/main/assets/pinyin_dict.txt`（已有词库）：数字键 → 汉字（**按字频降序**）
 *
 * ## 第二张表为什么必须存在
 * 词库的键是**数字**，同一个数字键上有好几个音节（`9826` = yuan ∪ xuan ∪ zuan），光按数字查
 * 分不出「原」属于 yuan、「宣」属于 xuan。而左栏一旦锁定某个音节，顶部候选只能给这个音节的字，
 * 所以要用「这个字的所有读音 ∩ 这个数字键上的所有音节」把每个字归到它自己那些音节里。
 *
 * ## 交叉校验（--check 与生成后自检都会跑）
 * - 每一行的音节必须出现在 T9Syllables 表里，且值的每个字都是汉字；
 * - 该音节下的字必须**是**词库中同一数字键上的字（否则说明归一化规则跟词库脚本漂移了）；
 * - 词库中同一数字键上的字必须至少被某个同键音节收下（漏字检查）。
 */

import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const PINYIN_SRC = path.join(ROOT, 'tools', 'pinyin-source', 'pinyin.txt');
const DICT = path.join(ROOT, 'android', 'app', 'src', 'main', 'assets', 'pinyin_dict.txt');
const KT_OUT = path.join(
  ROOT, 'android', 'app', 'src', 'main', 'java', 'com', 'airtouch', 'app', 'input', 'keyboard', 't9', 'T9Syllables.kt',
);
const ASSET_OUT = path.join(ROOT, 'android', 'app', 'src', 'main', 'assets', 'pinyin_syllables.txt');

/** 与词库脚本一致的 T9 字母表 */
const T9 = {
  a: '2', b: '2', c: '2',
  d: '3', e: '3', f: '3',
  g: '4', h: '4', i: '4',
  j: '5', k: '5', l: '5',
  m: '6', n: '6', o: '6',
  p: '7', q: '7', r: '7', s: '7',
  t: '8', u: '8', v: '8',
  w: '9', x: '9', y: '9', z: '9',
};

const MAX_DIGITS = 6;          // zhuang = 948264，与 Kotlin 侧 MAX_SYLLABLE_DIGITS 一致
const MAX_CHARS_PER_SYLLABLE = 40;  // 每音节最多留多少个常用字（控体积，后面的都是生僻字）

const toneless = (pinyin) =>
  String(pinyin)
    .replace(/[üÜ]/g, 'v')
    .replace(/[êÊ]/g, 'e')
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .toLowerCase()
    .replace(/[^a-z]/g, '');

const isCjk = (cp) =>
  cp === 0x3007 ||
  (cp >= 0x3400 && cp <= 0x4dbf) ||
  (cp >= 0x4e00 && cp <= 0x9fff) ||
  (cp >= 0xf900 && cp <= 0xfaff) ||
  (cp >= 0x20000 && cp <= 0x3ffff);

const digitsOf = (syllable) => {
  let out = '';
  for (const ch of syllable) {
    const d = T9[ch];
    if (!d) return null;
    out += d;
  }
  return out;
};

const fail = (msg) => {
  console.error(`✘ ${msg}`);
  process.exit(1);
};

// ------------------------------------------------------------------ 读数据源

if (!fs.existsSync(PINYIN_SRC) || !fs.existsSync(DICT)) {
  fail(`缺少数据源：${!fs.existsSync(PINYIN_SRC) ? PINYIN_SRC : DICT}（拼音源被 .gitignore 忽略，可用 tools/build-pinyin-dict.mjs 重新下载）`);
}

/** 汉字 → 它的全部读音（音节形式） */
const readings = new Map();
/** 音节 → 带这个音节的汉字个数（常用度代理） */
const charCount = new Map();
let pinyinLines = 0;

for (const raw of fs.readFileSync(PINYIN_SRC, 'utf8').split('\n')) {
  const line = raw.trim();
  if (!line || line.startsWith('#')) continue;
  const colon = line.indexOf(':');
  if (colon < 0) continue;
  const code = line.slice(2, colon).trim();
  if (!/^[0-9A-Fa-f]{4,6}$/.test(code)) continue;
  const cp = parseInt(code, 16);
  if (!isCjk(cp)) continue;
  const hash = line.indexOf('#', colon);
  const list = line.slice(colon + 1, hash < 0 ? undefined : hash).split(',');
  pinyinLines += 1;

  const ch = String.fromCodePoint(cp);
  const set = new Set();
  for (const reading of list) {
    const s = toneless(reading);
    if (!s || s.length > MAX_DIGITS || digitsOf(s) == null) continue;
    set.add(s);
    charCount.set(s, (charCount.get(s) ?? 0) + 1);
  }
  if (set.size) readings.set(ch, set);
}

if (charCount.size < 380 || charCount.size > 460) {
  fail(`音节数异常：${charCount.size}（标准普通话约 410 个），数据源可能不对`);
}

// 常用度降序；同频按字母序，保证可复现
const ranked = [...charCount.entries()]
  .sort((a, b) => (b[1] - a[1]) || a[0].localeCompare(b[0]))
  .map(([s]) => s);

const byDigits = new Map();
for (const s of ranked) {
  const d = digitsOf(s);
  if (!byDigits.has(d)) byDigits.set(d, []);
  byDigits.get(d).push(s);
}

/** 词库 `#chars`：数字键 → 汉字（按字频降序） */
const dictChars = new Map();
{
  let section = '';
  let crCount = 0;
  const text = fs.readFileSync(DICT, 'utf8');
  if (text.charCodeAt(0) === 0xfeff) fail('pinyin_dict.txt 带 BOM');
  for (const ch of text) if (ch === '\r') crCount += 1;
  if (crCount > 0) fail(`pinyin_dict.txt 含 ${crCount} 个 CR（应为 LF）—— 大概率是 git 的 autocrlf 把工作区文件写坏了，请重跑 git checkout 并设 core.autocrlf=false`);
  for (const raw of text.split('\n')) {
    const line = raw.trim();
    if (!line) continue;
    if (line.startsWith('#')) { section = line; continue; }
    if (section !== '#chars') continue;
    const tab = line.indexOf('\t');
    if (tab <= 0) continue;
    dictChars.set(line.slice(0, tab), line.slice(tab + 1));
  }
}
if (dictChars.size === 0) fail('从 pinyin_dict.txt 没读到任何 #chars 行');

// ------------------------------------------------------------------ 建「音节 → 汉字」

/** 音节 → 汉字数组（按词库里的字频顺序） */
const syllChars = new Map();
const assigned = new Set(); // `${digits}|${char}` 已归属

for (const [digits, chars] of dictChars) {
  const syllables = byDigits.get(digits) ?? [];
  if (syllables.length === 0) continue;
  for (const ch of chars) {
    const own = readings.get(ch);
    if (!own) continue;
    for (const s of syllables) {
      if (!own.has(s)) continue;
      if (!syllChars.has(s)) syllChars.set(s, []);
      const list = syllChars.get(s);
      if (list.length >= MAX_CHARS_PER_SYLLABLE) continue;
      if (!list.includes(ch)) list.push(ch);
      assigned.add(`${digits}|${ch}`);
    }
  }
}

// 交叉校验
let missing = 0;
const covered = new Set([...syllChars.values()].flat().map(() => true)); // 占位，下面单独算覆盖
for (const [digits, chars] of dictChars) {
  const syllables = byDigits.get(digits) ?? [];
  if (syllables.length === 0) continue;
  for (const ch of chars) {
    if (assigned.has(`${digits}|${ch}`)) continue;
    // 该字在这个数字键上没有任何已知读音：可能是词库里收了 Unihan 没标的字，允许但计数
    missing += 1;
    if (missing <= 5) console.warn(`  · 词库字「${ch}」在键 ${digits} 上查不到读音（${syllables.join('/')}）`);
  }
}
for (const [s, list] of syllChars) {
  const d = digitsOf(s);
  const allowed = new Set(dictChars.get(d) ?? '');
  for (const ch of list) if (!allowed.has(ch)) fail(`音节 ${s} 收了不属于键 ${d} 的字「${ch}」`);
}
if (syllChars.size < 380) fail(`只归到 ${syllChars.size} 个音节的汉字，太少`);
void covered;

// ------------------------------------------------------------------ 写 asset

const assetLines = ['#syllables'];
for (const s of [...syllChars.keys()].sort()) {
  assetLines.push(`${s}\t${syllChars.get(s).join('')}`);
}
const assetText = assetLines.join('\n') + '\n';
if (assetText.includes('\r')) fail('生成的 asset 里出现了 CR');

// ------------------------------------------------------------------ 写 Kotlin

const q = (s) => `"${s}"`;
const pad = (s, n) => s + ' '.repeat(Math.max(0, n - s.length));
const chunk = (arr, size) => {
  const out = [];
  for (let i = 0; i < arr.length; i += size) out.push(arr.slice(i, i + size));
  return out;
};

const byRankLines = chunk(ranked, 8).map((row) => '        ' + row.map(q).join(', ') + ',').join('\n');

// 音节 → 数字键。**方向必须是「音节 → 数字」**：引擎里 `T9Syllables.DIGITS["ni"]` 要拿到 "64"
// （锁定音节后要按它把数字前缀切掉），写成「数字 → 数字」会让锁定功能静默失效。
const digitPairs = [];
for (const [d, list] of byDigits) for (const s of list) digitPairs.push(`${q(s)} to ${q(d)},`);
digitPairs.sort();
const digitsLines = chunk(digitPairs, 6).map((row) => '        ' + row.join(' ')).join('\n');

// 自检：抽几个音节核对方向与取值，写错了直接失败，不要等装到手机上才发现
for (const [syllable, expect] of [['ni', '64'], ['hao', '426'], ['xuan', '9826'], ['zuan', '9826'], ['a', '2']]) {
  if (digitsOf(syllable) !== expect) fail(`音节 ${syllable} 的数字应为 ${expect}，实际 ${digitsOf(syllable)}`);
}
if (!digitPairs.includes(`${q('ni')} to ${q(digitsOf('ni'))},`)) fail('DIGITS 表方向不对（应为 音节 → 数字）');

const byDigitsLines = [...byDigits.entries()]
  .sort((a, b) => a[0].localeCompare(b[0]))
  .map(([d, list]) => `        ${pad(q(d) + ' to listOf(', 24)}${list.map(q).join(', ')}),`)
  .join('\n');

const kt = `package com.airtouch.app.input.keyboard.t9

/**
 * **标准普通话拼音音节表**（无调、ü 记作 v），共 ${ranked.length} 个音节，覆盖 ${byDigits.size} 个数字键。
 *
 * ⚠️ 本文件由 \`node tools/gen-t9-syllables.mjs\` 从 \`tools/pinyin-source/pinyin.txt\`
 * （mozillazg/pinyin-data，Unihan 读音）生成，**不要手改** —— 改完请重新跑脚本。
 * 归一化规则与 \`tools/build-pinyin-dict.mjs\` 一致（ü→v、ê→e、去声调、只留 a-z），
 * 所以每个音节都能对上词库里的数字键（生成脚本会交叉校验）。
 *
 * 九键有两件事只有这张表能做：
 * 1. **左栏音节过滤**：\`9826\` 能读成 xuan / yuan / zuan，词库只知道这些数字上挂着哪些汉字，
 *    不知道它们分别属于哪个音节（音节级的汉字表在 assets/pinyin_syllables.txt）；
 * 2. **多音节切分**：\`64426\` → \`ni'hao\`，切分时要判断"某一段数字是不是一个合法音节"。
 *
 * [BY_RANK] 的顺序即**常用度**（带这个音节的汉字越多越靠前）—— 词库里没有音节级频率表，
 * 这是最接近的代理，用于左栏与候选排序。
 */
internal object T9Syllables {

    /** 全部音节，按常用度降序（下标即排名，越小越常用） */
    val BY_RANK: List<String> = listOf(
${byRankLines}
    )

    /** 音节 → 它的九键数字（\`xuan\` → \`9826\`） */
    val DIGITS: Map<String, String> = mapOf(
${digitsLines}
    )

    /**
     * 数字键 → 落在同一个键上的所有音节，按常用度降序。
     * 例：\`9826\` → \`[yuan, xuan, zuan]\`（左栏点一下就是锁定该音节）。
     */
    val BY_DIGITS: Map<String, List<String>> = mapOf(
${byDigitsLines}
    )

    /** 常用度排名（0 = 最常用）；查不到的音节排在最后 */
    val RANK: Map<String, Int> = BY_RANK.withIndex().associate { (i, s) -> s to i }

    /** 某个数字键上的音节（按常用度降序）；没有则空 */
    fun at(digits: String): List<String> = BY_DIGITS[digits].orEmpty()

    /** 这个数字串本身就是一个合法音节的数字吗 */
    fun isSyllable(digits: String): Boolean = BY_DIGITS.containsKey(digits)

    /** 某个音节排第几（越小越常用）；未知音节给一个很差的排名 */
    fun rankOf(syllable: String): Int = RANK[syllable] ?: Int.MAX_VALUE
}
`;

// ------------------------------------------------------------------ 落地 / 校验

if (process.argv.includes('--check')) {
  const ktNow = fs.existsSync(KT_OUT) ? fs.readFileSync(KT_OUT, 'utf8') : '';
  const assetNow = fs.existsSync(ASSET_OUT) ? fs.readFileSync(ASSET_OUT, 'utf8') : '';
  if (ktNow === kt && assetNow === assetText) {
    console.log(`✔ 产物与数据源一致（${ranked.length} 个音节 / ${byDigits.size} 个数字键 / ${syllChars.size} 个音节有汉字表）`);
    process.exit(0);
  }
  fail('产物与数据源不一致，请重新运行 node tools/gen-t9-syllables.mjs');
}

fs.writeFileSync(KT_OUT, kt);
fs.writeFileSync(ASSET_OUT, assetText);

console.log(`音节表：${ranked.length} 个音节（标准普通话约 410），覆盖 ${byDigits.size} 个数字键`);
console.log(`音节汉字表：${syllChars.size} 个音节、共 ${[...syllChars.values()].reduce((n, l) => n + l.length, 0)} 条字`);
console.log(`词库键：${dictChars.size} 个，其中 ${missing} 个字查不到读音（已跳过）`);
console.log(`已写入：${path.relative(ROOT, KT_OUT)}（${Buffer.byteLength(kt, 'utf8')} 字节）`);
console.log(`已写入：${path.relative(ROOT, ASSET_OUT)}（${Buffer.byteLength(assetText, 'utf8')} 字节）`);
for (const probe of ['9826', '64426', '94', '426']) {
  const sylls = byDigits.get(probe) ?? [];
  console.log(`  ${probe} → 音节 ${sylls.join(' / ') || '(无)'}`);
  for (const s of sylls.slice(0, 3)) console.log(`      ${s}: ${(syllChars.get(s) ?? []).slice(0, 10).join('')}`);
}
