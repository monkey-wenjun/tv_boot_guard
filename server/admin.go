package main

// 管理后台页面: 字库导入/轮换进度/今日的字/观看额度/电视状态。
// Tailwind 样式走官方 Play CDN(浏览器加载, 不进服务二进制);
// 令牌只存本机 localStorage, 走 X-TvGuard-Token 头, 不进 URL。
const adminPage = `<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>电视看护 · 管理</title>
<script src="https://cdn.tailwindcss.com"></script>
</head>
<body class="bg-slate-100 text-slate-800 min-h-screen">
<div class="max-w-3xl mx-auto px-4 py-6 space-y-6">

  <header class="flex items-center justify-between">
    <h1 class="text-2xl font-bold">电视看护 · 管理</h1>
    <button onclick="loadAll()" class="text-sm text-indigo-600 hover:underline">刷新</button>
  </header>

  <div id="msg" class="hidden rounded-lg px-4 py-2 text-sm"></div>

  <!-- 口令 -->
  <section class="bg-white rounded-2xl shadow p-4 space-y-3">
    <label class="block text-sm font-medium">家长口令</label>
    <div class="flex gap-2">
      <input id="token" type="password" placeholder="输入后才能读写配置"
             class="flex-1 rounded-lg border px-3 py-2 text-sm focus:outline-none focus:ring-2 focus:ring-indigo-400">
      <button onclick="saveToken()" class="rounded-lg bg-indigo-600 text-white px-4 py-2 text-sm hover:bg-indigo-500">保存</button>
    </div>
    <p class="text-xs text-slate-400">口令在 199 的 <code>/etc/tvguard.env</code>（或本机 <code>~/.config/tvguard/cloud.env</code>）里，
    是 <code>TVGUARD_ADMIN_TOKEN=</code> 那一个（手机端用的家长口令，不是电视的）。输入一次后本机会记住。</p>
  </section>
  <section class="bg-white rounded-2xl shadow p-4 space-y-4">
    <div class="flex items-center justify-between">
      <h2 class="font-semibold">今日的字</h2>
      <span id="todayMeta" class="text-xs text-slate-500"></span>
    </div>
    <div class="flex items-center gap-4">
      <button onclick="shift(-1)" class="rounded-lg bg-slate-200 px-4 py-3 text-lg hover:bg-slate-300">←</button>
      <div class="flex-1 text-center">
        <div id="todayWord" class="text-8xl font-bold leading-none py-4">—</div>
        <div id="todaySource" class="text-xs text-slate-400"></div>
      </div>
      <button onclick="shift(1)" class="rounded-lg bg-slate-200 px-4 py-3 text-lg hover:bg-slate-300">→</button>
    </div>
    <div class="flex flex-wrap gap-2">
      <input id="overrideWord" maxlength="2" placeholder="手动指定今天的字"
             class="w-40 rounded-lg border px-3 py-2 text-sm focus:outline-none focus:ring-2 focus:ring-indigo-400">
      <button onclick="setOverride()" class="rounded-lg bg-indigo-600 text-white px-4 py-2 text-sm hover:bg-indigo-500">指定</button>
      <button onclick="clearOverride()" class="rounded-lg bg-slate-200 px-4 py-2 text-sm hover:bg-slate-300">恢复字库轮换</button>
    </div>
    <p class="text-xs text-slate-400">手动指定只保留当天，第二天自动回到轮换（防止卡住）。</p>
  </section>

  <!-- 字库 -->
  <section class="bg-white rounded-2xl shadow p-4 space-y-3">
    <div class="flex items-center justify-between">
      <h2 class="font-semibold">字库</h2>
      <span id="wordsMeta" class="text-xs text-slate-500"></span>
    </div>
    <textarea id="wordsBox" rows="8" placeholder="贴入字库，任意分隔（换行/逗号/空格都行），顺序就是从简单到复杂的学习顺序"
              class="w-full rounded-lg border px-3 py-2 text-base leading-7 focus:outline-none focus:ring-2 focus:ring-indigo-400"></textarea>
    <div class="flex flex-wrap gap-2">
      <button onclick="saveWords()" class="rounded-lg bg-indigo-600 text-white px-4 py-2 text-sm hover:bg-indigo-500">保存字库（从头开始轮换）</button>
      <button onclick="resetWords()" class="rounded-lg bg-slate-200 px-4 py-2 text-sm hover:bg-slate-300">恢复内置默认字库</button>
    </div>
  </section>

  <!-- 观看额度 -->
  <section class="bg-white rounded-2xl shadow p-4 space-y-3">
    <h2 class="font-semibold">观看额度</h2>
    <div class="grid grid-cols-2 gap-3 text-sm">
      <label class="block">单次上限（分钟）
        <input id="cfgSession" type="number" min="1" max="600" class="mt-1 w-full rounded-lg border px-3 py-2"></label>
      <label class="block">每日上限（分钟，0=不限）
        <input id="cfgDaily" type="number" min="0" max="1440" class="mt-1 w-full rounded-lg border px-3 py-2"></label>
      <label class="block">休息间隔（分钟，0=不限制）
        <input id="cfgCooldown" type="number" min="0" max="1440" class="mt-1 w-full rounded-lg border px-3 py-2"></label>
      <label class="block">认字按钮等待（秒）
        <input id="cfgStudyWait" type="number" min="0" max="600" class="mt-1 w-full rounded-lg border px-3 py-2"></label>
      <label class="block col-span-2">孩子名字
        <input id="cfgName" maxlength="8" class="mt-1 w-full rounded-lg border px-3 py-2"></label>
    </div>
    <button onclick="saveConfig()" class="rounded-lg bg-indigo-600 text-white px-4 py-2 text-sm hover:bg-indigo-500">保存额度</button>
  </section>

  <!-- 电视状态 -->
  <section class="bg-white rounded-2xl shadow p-4 space-y-3">
    <h2 class="font-semibold">电视状态</h2>
    <div id="stateBox" class="text-sm text-slate-600">尚未读取</div>
  </section>

  <footer class="text-center text-xs text-slate-400 pb-6">电视每分钟来拉一次配置 · 字变了会自动要求孩子重新认</footer>
</div>

<script>
var TOKEN_KEY = 'tvguard-token';
function token() { return localStorage.getItem(TOKEN_KEY) || ''; }

function showMsg(text, ok) {
  var el = document.getElementById('msg');
  el.textContent = text;
  el.className = 'rounded-lg px-4 py-2 text-sm ' + (ok === false ? 'bg-red-100 text-red-700' : 'bg-emerald-100 text-emerald-700');
}

async function api(path, options) {
  options = options || {};
  options.headers = options.headers || {};
  options.headers['X-TvGuard-Token'] = token();
  var resp = await fetch(path, options);
  var body = await resp.json().catch(function () { return {}; });
  if (resp.status === 403) { showMsg('口令不对或没填', false); throw new Error('token'); }
  if (!body.ok) { showMsg('操作失败: ' + (body.error || resp.status), false); throw new Error(body.error || 'http'); }
  return body;
}

function saveToken() {
  localStorage.setItem(TOKEN_KEY, document.getElementById('token').value.trim());
  loadAll();
}

function safeDecode(v) {
  try { return decodeURIComponent(v); } catch (e) { return v; }
}

async function loadAll() {
  if (!token()) { showMsg('先填家长口令', false); return; }
  var words = await api('/api/words');
  var cfg = await api('/api/config');
  var st = await api('/api/state');

  document.getElementById('todayWord').textContent = words.today_word || '—';
  var srcText = { manual: '手动指定', library: '字库轮换', none: '未设置' };
  document.getElementById('todaySource').textContent = srcText[words.today_source] || '';
  document.getElementById('todayMeta').textContent = '第 ' + (words.today_index + 1) + ' / 共 ' + words.count + ' 字';
  document.getElementById('wordsMeta').textContent = '共 ' + words.count + ' 字 · 从 ' + (words.word_start || '—') + ' 起每天一个';
  document.getElementById('wordsBox').value = (words.words || []).join('\n');

  var c = cfg.config || {};
  document.getElementById('cfgSession').value = c.session;
  document.getElementById('cfgDaily').value = c.daily;
  document.getElementById('cfgCooldown').value = c.cooldown;
  document.getElementById('cfgStudyWait').value = c.study_wait;
  document.getElementById('cfgName').value = c.name || '';

  var lines = [];
  var d = new Date((st.state_updated || 0) * 1000);
  lines.push('<div class="text-xs text-slate-400 mb-2">更新于 ' + d.toLocaleString() + '</div>');
  lines.push('<dl class="grid grid-cols-1 gap-1">');
  var keys = Object.keys(st.state || {});
  keys.forEach(function (k) {
    lines.push('<div class="flex gap-2"><dt class="w-32 shrink-0 text-slate-400">' + k +
      '</dt><dd class="flex-1">' + safeDecode(st.state[k]) + '</dd></div>');
  });
  lines.push('</dl>');
  document.getElementById('stateBox').innerHTML = lines.join('');
  showMsg('已加载');
}

async function shift(delta) {
  await api('/api/word_shift?delta=' + delta, { method: 'POST' });
  await loadAll();
}

async function setOverride() {
  var w = document.getElementById('overrideWord').value.trim();
  if (!w) { showMsg('先输入要指定的字', false); return; }
  await api('/api/config', { method: 'POST', body: 'word=' + encodeURIComponent(w.slice(0, 2)) });
  await loadAll();
}

async function clearOverride() {
  await api('/api/config', { method: 'POST', body: 'word=' });
  await loadAll();
}

async function saveWords() {
  var body = document.getElementById('wordsBox').value;
  if (!body.trim()) { showMsg('字库不能为空', false); return; }
  var r = await api('/api/words', { method: 'POST', body: body });
  showMsg('字库已保存，共 ' + r.count + ' 字，今天的字：' + r.today_word);
  await loadAll();
}

async function resetWords() {
  if (!confirm('恢复内置默认字库？当前导入的字会被覆盖。')) return;
  var r = await api('/api/words?default=1', { method: 'POST', body: ' ' });
  showMsg('已恢复默认字库（' + r.count + ' 字）');
  await loadAll();
}

async function saveConfig() {
  var body = 'session=' + document.getElementById('cfgSession').value
    + '&daily=' + document.getElementById('cfgDaily').value
    + '&cooldown=' + document.getElementById('cfgCooldown').value
    + '&study_wait=' + document.getElementById('cfgStudyWait').value
    + '&name=' + encodeURIComponent(document.getElementById('cfgName').value.trim());
  await api('/api/config', { method: 'POST', body: body });
  showMsg('额度已保存');
}

document.getElementById('token').value = token();
if (token()) { loadAll(); }
</script>
</body>
</html>`
